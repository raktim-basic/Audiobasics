package com.rkd.audiobasics.wallpaper

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Lock screen album art live wallpaper.
 *
 * - Collects [NowPlayingStore.state] (and the fallback revision) only; never touches the player.
 * - While a player session is alive: the cover, in color when playing and monochrome when paused,
 *   dimmed 25% in color and 30% in monochrome (the dim eases with the saturation).
 * - When there is no session: the user's fallback wallpaper (or black), drawn as is, no dim.
 * - A new image crossfades over the old one; at most two bitmaps are alive (current, previous).
 * - Images are center-cropped to the screen once at load time.
 * - Draws on the GPU (hardware canvas), only while visible and only when something animates or changes.
 */
class AlbumArtWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = ArtEngine()

    /** One image on screen. Fallback layers are never desaturated or dimmed. */
    private class Layer(val bitmap: Bitmap, val fallback: Boolean)

    private inner class ArtEngine : Engine() {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val handler = Handler(Looper.getMainLooper())
        private var loadJob: Job? = null

        private var width = 0
        private var height = 0
        private var visible = false

        private var latest = NowPlaying()
        private var latestRevision = 0
        private var shownKey: String? = null
        private var loadingKey: String? = null
        private var current: Layer? = null
        private var previous: Layer? = null

        // Bitmaps leave the screen but are recycled a moment later: the GPU may still be reading
        // them for the last frame it was given.
        private val retired = ArrayList<Bitmap>()

        private var sat = 0f
        private var satTarget = 0f
        private var fade = 1f
        private var satAnim: ValueAnimator? = null
        private var fadeAnim: ValueAnimator? = null

        private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val matrix = ColorMatrix()
        private val scaleMatrix = ColorMatrix()
        private val dest = Rect()

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            scope.launch {
                combine(NowPlayingStore.state, FallbackWallpaper.revision) { s, r -> s to r }
                    .collect { (state, revision) ->
                        latest = state
                        latestRevision = revision
                        // Hidden: just remember it; the screen-on sync picks it up.
                        if (visible) apply(animate = true)
                    }
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            super.onSurfaceChanged(holder, format, w, h)
            if (w != width || h != height) {
                width = w
                height = h
                dest.set(0, 0, w, h)
                // Bitmaps are cropped for the old size: drop them and reload for this one.
                resetBitmaps()
            }
            if (visible) apply(animate = false)
            draw()
        }

        override fun onVisibilityChanged(isVisible: Boolean) {
            visible = isVisible
            if (isVisible) {
                // Screen on: compare what is shown with what should be, and reload if they differ.
                apply(animate = false)
                draw()
            } else {
                finishAnimations()
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            visible = false
            finishAnimations()
            super.onSurfaceDestroyed(holder)
        }

        override fun onDestroy() {
            visible = false
            loadJob?.cancel()
            satAnim?.cancel()
            fadeAnim?.cancel()
            scope.cancel()
            handler.removeCallbacksAndMessages(null)
            current?.bitmap?.recycle()
            previous?.bitmap?.recycle()
            retired.forEach { it.recycle() }
            retired.clear()
            current = null
            previous = null
            super.onDestroy()
        }

        // ── State → visuals ────────────────────────────────────────────────────────────

        private fun keyFor(state: NowPlaying, revision: Int): String = when {
            state.trackId.isNotEmpty() -> "t:${state.trackId}"
            FallbackWallpaper.exists(applicationContext) -> "f:$revision"
            else -> KEY_BLACK
        }

        private fun apply(animate: Boolean) {
            setSaturation(if (latest.wantsToPlay) 1f else 0f, animate)
            val key = keyFor(latest, latestRevision)
            if (key == shownKey || key == loadingKey) return
            if (key == KEY_BLACK) {
                loadJob?.cancel()
                loadingKey = null
                swapIn(key, null, animate && visible)
                return
            }
            if (width == 0 || height == 0) return // onSurfaceChanged will call apply again
            val isFallback = latest.trackId.isEmpty()
            val path = if (isFallback) FallbackWallpaper.path(applicationContext) else latest.artPath
            loadImage(key, path, isFallback, animate)
        }

        private fun setSaturation(target: Float, animate: Boolean) {
            satTarget = target
            satAnim?.cancel()
            if (!animate || !visible || sat == target) {
                sat = target
                draw()
                return
            }
            satAnim = ValueAnimator.ofFloat(sat, target).apply {
                duration = SAT_MS
                addUpdateListener {
                    sat = it.animatedValue as Float
                    draw()
                }
                start()
            }
        }

        private fun loadImage(key: String, path: String, isFallback: Boolean, animate: Boolean) {
            loadJob?.cancel()
            loadingKey = key
            val w = width
            val h = height
            loadJob = scope.launch {
                val bmp = withContext(Dispatchers.IO) { decodeCover(path, w, h) }
                if (!isActive) {
                    bmp?.recycle()
                    return@launch
                }
                loadingKey = null
                // Drop stale results: what should be shown moved on, or the surface was resized.
                if (keyFor(latest, latestRevision) != key || w != width || h != height) {
                    bmp?.recycle()
                    if (visible) apply(animate = true)
                    return@launch
                }
                if (bmp == null) {
                    Timber.w("Wallpaper: could not decode image for $key")
                    return@launch
                }
                swapIn(key, Layer(bmp, isFallback), animate && visible)
            }
        }

        private fun swapIn(key: String, layer: Layer?, animate: Boolean) {
            if (layer == null && current == null) {
                shownKey = key
                return
            }
            fadeAnim?.cancel()
            retire(previous?.bitmap)
            previous = current
            current = layer
            shownKey = key
            if (!animate) {
                retire(previous?.bitmap)
                previous = null
                fade = 1f
                draw()
                return
            }
            fade = 0f
            fadeAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = FADE_MS
                addUpdateListener {
                    fade = it.animatedValue as Float
                    draw()
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        if (cancelled) return
                        retire(previous?.bitmap)
                        previous = null
                        fade = 1f
                        draw()
                    }
                })
                start()
            }
        }

        private fun finishAnimations() {
            satAnim?.cancel()
            fadeAnim?.cancel()
            sat = satTarget
            fade = 1f
            if (previous != null) {
                retire(previous?.bitmap)
                previous = null
            }
        }

        private fun resetBitmaps() {
            loadJob?.cancel()
            loadingKey = null
            fadeAnim?.cancel()
            retire(current?.bitmap)
            retire(previous?.bitmap)
            current = null
            previous = null
            shownKey = null
            fade = 1f
        }

        private fun retire(bitmap: Bitmap?) {
            if (bitmap == null) return
            retired.add(bitmap)
            handler.postDelayed({ if (retired.remove(bitmap)) bitmap.recycle() }, RECYCLE_DELAY_MS)
        }

        // ── Drawing ────────────────────────────────────────────────────────────────────

        private fun lock(): Canvas? {
            val holder = surfaceHolder
            return try {
                holder.lockHardwareCanvas()
            } catch (_: Throwable) {
                try {
                    holder.lockCanvas()
                } catch (_: Throwable) {
                    null
                }
            }
        }

        private fun draw() {
            if (!visible || width == 0 || height == 0) return
            val canvas = lock() ?: return
            try {
                canvas.drawColor(Color.BLACK)
                val prev = previous
                val cur = current
                // Fading to black (no new layer): the old one fades out instead.
                if (prev != null) drawLayer(canvas, prev, if (cur == null) 1f - fade else 1f)
                if (cur != null) drawLayer(canvas, cur, fade)
            } finally {
                surfaceHolder.unlockCanvasAndPost(canvas)
            }
        }

        private fun drawLayer(canvas: Canvas, layer: Layer, alpha: Float) {
            if (layer.bitmap.isRecycled) return
            bitmapPaint.colorFilter = if (layer.fallback) null else coverFilter()
            bitmapPaint.alpha = (alpha.coerceIn(0f, 1f) * 255f).toInt()
            canvas.drawBitmap(layer.bitmap, null, dest, bitmapPaint)
        }

        /** Saturation and dim in one filter: 25% dim in color, 30% in grayscale, easing between. */
        private fun coverFilter(): ColorMatrixColorFilter {
            val dim = DIM_GRAY + (DIM_COLOR - DIM_GRAY) * sat
            val k = 1f - dim
            matrix.setSaturation(sat)
            scaleMatrix.setScale(k, k, k, 1f)
            matrix.postConcat(scaleMatrix)
            return ColorMatrixColorFilter(matrix)
        }

        // ── Bitmap loading (runs on IO) ────────────────────────────────────────────────

        /** Center-crops the image to the screen's aspect ratio and downscales it to at most w×h. */
        private fun decodeCover(path: String, w: Int, h: Int): Bitmap? = try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val sw = bounds.outWidth
            val sh = bounds.outHeight
            if (sw <= 0 || sh <= 0) null else {
                val screenAspect = w.toFloat() / h
                val cropW: Int
                val cropH: Int
                if (sw.toFloat() / sh > screenAspect) {
                    cropH = sh
                    cropW = (sh * screenAspect).toInt().coerceIn(1, sw)
                } else {
                    cropW = sw
                    cropH = (sw / screenAspect).toInt().coerceIn(1, sh)
                }
                val left = (sw - cropW) / 2
                val top = (sh - cropH) / 2
                var sample = 1
                while (cropW / (sample * 2) >= w && cropH / (sample * 2) >= h) sample *= 2
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val region = Rect(left, top, left + cropW, top + cropH)
                val cropped = decodeRegion(path, region, opts)
                    ?: decodeFullThenCrop(path, region, sample)
                if (cropped != null && (cropped.width > w || cropped.height > h)) {
                    val scaled = Bitmap.createScaledBitmap(cropped, w, h, true)
                    if (scaled !== cropped) cropped.recycle()
                    scaled
                } else cropped
            }
        } catch (e: Throwable) {
            Timber.w("Wallpaper: decode failed: ${e.message}")
            null
        }

        private fun decodeRegion(path: String, region: Rect, opts: BitmapFactory.Options): Bitmap? = try {
            val decoder = BitmapRegionDecoder.newInstance(path, false)
            try {
                decoder?.decodeRegion(region, opts)
            } finally {
                decoder?.recycle()
            }
        } catch (_: Throwable) {
            null
        }

        private fun decodeFullThenCrop(path: String, region: Rect, sample: Int): Bitmap? {
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val full = BitmapFactory.decodeFile(path, opts) ?: return null
            val l = region.left / sample
            val t = region.top / sample
            val cw = (region.width() / sample).coerceIn(1, full.width - l)
            val ch = (region.height() / sample).coerceIn(1, full.height - t)
            val out = Bitmap.createBitmap(full, l, t, cw, ch)
            if (out !== full) full.recycle()
            return out
        }
    }

    private companion object {
        const val SAT_MS = 350L
        const val FADE_MS = 450L
        const val RECYCLE_DELAY_MS = 1500L
        const val DIM_COLOR = 0.25f
        const val DIM_GRAY = 0.30f
        const val KEY_BLACK = "black"
    }
}

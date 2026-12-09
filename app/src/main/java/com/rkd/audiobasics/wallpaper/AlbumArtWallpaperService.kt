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
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Lock screen album art live wallpaper.
 *
 * - Collects [NowPlayingStore.state] only; never touches the player.
 * - Playing = full color, paused/stopped = monochrome (saturation animated).
 * - New cover crossfades over the old one; at most two bitmaps are alive (current, previous).
 * - Cover is center-cropped to the screen once at load time, then a flat 20% black dim is drawn on top.
 * - Draws only while visible and only when something changes or animates.
 */
class AlbumArtWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = ArtEngine()

    private inner class ArtEngine : Engine() {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var loadJob: Job? = null

        private var width = 0
        private var height = 0
        private var visible = false

        private var latest = NowPlaying()
        private var shownTrackId: String? = null
        private var loadingTrackId: String? = null
        private var current: Bitmap? = null
        private var previous: Bitmap? = null

        private var sat = 0f
        private var satTarget = 0f
        private var fade = 1f
        private var satAnim: ValueAnimator? = null
        private var fadeAnim: ValueAnimator? = null

        private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val dimPaint = Paint().apply { color = Color.argb(51, 0, 0, 0) } // flat 20% black
        private val matrix = ColorMatrix()
        private val dest = Rect()

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            NowPlayingStore.restore(applicationContext)
            scope.launch {
                NowPlayingStore.state.collect { state ->
                    latest = state
                    // Hidden: just remember it; the screen-on sync picks it up.
                    if (visible) apply(state, animate = true)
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
            if (visible) apply(latest, animate = false)
            draw()
        }

        override fun onVisibilityChanged(isVisible: Boolean) {
            visible = isVisible
            if (isVisible) {
                // Screen on: compare saved vs current track and reload if they differ.
                apply(latest, animate = false)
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
            current?.recycle()
            previous?.recycle()
            current = null
            previous = null
            super.onDestroy()
        }

        // ── State → visuals ────────────────────────────────────────────────────────────

        private fun apply(state: NowPlaying, animate: Boolean) {
            setSaturation(if (state.wantsToPlay) 1f else 0f, animate)
            val id = state.trackId
            if (id.isNotEmpty() && id != shownTrackId && id != loadingTrackId) {
                loadCover(id, state.artPath, animate)
            }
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

        private fun loadCover(trackId: String, path: String, animate: Boolean) {
            if (width == 0 || height == 0) return // onSurfaceChanged will call apply again
            loadJob?.cancel()
            loadingTrackId = trackId
            val w = width
            val h = height
            loadJob = scope.launch {
                val bmp = withContext(Dispatchers.IO) { decodeCover(path, w, h) }
                if (!isActive) {
                    bmp?.recycle()
                    return@launch
                }
                loadingTrackId = null
                // Drop stale results: the track moved on, or the surface was resized meanwhile.
                if (latest.trackId != trackId || w != width || h != height) {
                    bmp?.recycle()
                    if (latest.trackId != trackId && latest.trackId.isNotEmpty() && visible) {
                        apply(latest, animate = true)
                    }
                    return@launch
                }
                if (bmp == null) {
                    Timber.w("Wallpaper: could not decode cover for $trackId")
                    return@launch
                }
                swapIn(trackId, bmp, animate && visible)
            }
        }

        private fun swapIn(trackId: String, bmp: Bitmap, animate: Boolean) {
            fadeAnim?.cancel()
            previous?.recycle()
            previous = current
            current = bmp
            shownTrackId = trackId
            if (!animate) {
                previous?.recycle()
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
                        previous?.recycle()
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
                previous?.recycle()
                previous = null
            }
        }

        private fun resetBitmaps() {
            loadJob?.cancel()
            loadingTrackId = null
            fadeAnim?.cancel()
            current?.recycle()
            previous?.recycle()
            current = null
            previous = null
            shownTrackId = null
            fade = 1f
        }

        // ── Drawing ────────────────────────────────────────────────────────────────────

        private fun draw() {
            if (!visible || width == 0 || height == 0) return
            val holder = surfaceHolder
            val locked: Canvas? = try {
                holder.lockCanvas()
            } catch (_: Exception) {
                null
            }
            val canvas = locked ?: return
            try {
                canvas.drawColor(Color.BLACK)
                bitmapPaint.colorFilter = if (sat >= 0.999f) null else {
                    matrix.setSaturation(sat)
                    ColorMatrixColorFilter(matrix)
                }
                previous?.takeIf { !it.isRecycled }?.let {
                    bitmapPaint.alpha = 255
                    canvas.drawBitmap(it, null, dest, bitmapPaint)
                }
                current?.takeIf { !it.isRecycled }?.let {
                    bitmapPaint.alpha = (fade.coerceIn(0f, 1f) * 255f).toInt()
                    canvas.drawBitmap(it, null, dest, bitmapPaint)
                }
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            } finally {
                holder.unlockCanvasAndPost(canvas)
            }
        }

        // ── Bitmap loading (runs on IO) ────────────────────────────────────────────────

        /** Center-crops the cover to the screen's aspect ratio and downscales it to at most w×h. */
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
    }
}

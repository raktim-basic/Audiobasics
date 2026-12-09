package com.rkd.audiobasics.wallpaper

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.rkd.audiobasics.cache.CacheManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Feeds [NowPlayingStore] from the local ExoPlayer. This is the only wallpaper class that
 * touches the player; the engine never does. Listener callbacks arrive on the main thread,
 * cover loading runs on [scope] (IO).
 */
class NowPlayingPublisher(
    context: Context,
    private val player: Player,
    private val scope: CoroutineScope
) {
    private val app = context.applicationContext
    private var artJob: Job? = null

    @Volatile private var requestedTrackId: String? = null
    @Volatile private var publishedTrackId: String? = null
    @Volatile private var previousTrackId: String? = null

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            onItem(mediaItem)
            updatePlaying()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = updatePlaying()

        override fun onPlaybackStateChanged(playbackState: Int) = updatePlaying()
    }

    fun start() {
        // A new session: no cover from an earlier one may linger on disk.
        ArtCache.clearAll(app)
        player.addListener(listener)
        onItem(player.currentMediaItem)
        updatePlaying()
    }

    fun stop() {
        player.removeListener(listener)
        artJob?.cancel()
        // The session is over: the engine switches to the fallback wallpaper and no cover stays on disk.
        NowPlayingStore.clear()
        ArtCache.clearAll(app)
    }

    // Buffering and loading count as playing: playWhenReady stays true through them.
    private fun updatePlaying() {
        val state = player.playbackState
        val wants = player.playWhenReady &&
            (state == Player.STATE_BUFFERING || state == Player.STATE_READY)
        NowPlayingStore.setWantsToPlay(wants)
    }

    private fun onItem(item: MediaItem?) {
        val id = item?.mediaId?.takeIf { it.isNotBlank() } ?: return
        if (id == requestedTrackId) return // repeat-one or a duplicate callback
        requestedTrackId = id
        artJob?.cancel()
        artJob = scope.launch {
            val file = resolveArt(id, item.mediaMetadata.artworkUri)
            ensureActive()
            if (requestedTrackId != id) return@launch // a newer track took over
            if (file == null) {
                // Missing art: the last cover stays. Allow a retry on the next callback.
                Timber.w("Wallpaper: no art for $id, keeping the last cover")
                requestedTrackId = null
                return@launch
            }
            val old = publishedTrackId
            if (old != null && old != id) previousTrackId = old
            publishedTrackId = id
            NowPlayingStore.publishArt(id, file.absolutePath)
            ArtCache.prune(app, setOfNotNull(id, previousTrackId))
        }
    }

    /** Wallpaper cache first, then the app's cached thumbnail, then the item's artwork URI. */
    private fun resolveArt(id: String, artworkUri: Uri?): File? {
        val cached = ArtCache.fileFor(app, id)
        if (cached.length() > 0) return cached
        val bytes = readLocalThumb(id)
            ?: readFromUri(artworkUri)
            ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        return ArtCache.store(app, id, bytes)
    }

    private fun readLocalThumb(id: String): ByteArray? =
        CacheManager.getCachedThumbPath(app, id)?.let { runCatching { File(it).readBytes() }.getOrNull() }

    private fun readFromUri(uri: Uri?): ByteArray? {
        if (uri == null) return null
        return try {
            when (uri.scheme) {
                "file" -> uri.path?.let { File(it).readBytes() }
                "http", "https" -> {
                    val response = http.newCall(Request.Builder().url(uri.toString()).build()).execute()
                    response.use { r ->
                        if (!r.isSuccessful) null
                        else r.body?.bytes()?.takeIf { it.size in 1..MAX_BYTES }
                    }
                }
                else -> null
            }
        } catch (e: Exception) {
            Timber.w("Wallpaper: art load failed: ${e.message}")
            null
        }
    }

    private companion object {
        const val MAX_BYTES = 8 * 1024 * 1024
        val http: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}

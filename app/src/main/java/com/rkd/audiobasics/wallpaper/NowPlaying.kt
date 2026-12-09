package com.rkd.audiobasics.wallpaper

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * The only thing the wallpaper engine knows about playback.
 *
 * An empty [trackId] means there is no live player session (the service is not running), and the
 * engine shows the fallback wallpaper. Otherwise [artPath] is a file in [ArtCache].
 * [wantsToPlay] is true while playing, buffering or loading (playWhenReady stays true),
 * false when paused, stopped or ended.
 *
 * Sources (the local player now; Desk Connect and Listen Together later) feed this through
 * [NowPlayingStore]; the engine only collects [NowPlayingStore.state].
 */
data class NowPlaying(
    val trackId: String = "",
    val artPath: String = "",
    val wantsToPlay: Boolean = false
)

object NowPlayingStore {
    private val _state = MutableStateFlow(NowPlaying())
    val state: StateFlow<NowPlaying> = _state.asStateFlow()

    private var wants = false

    /** A new cover is ready on disk for [trackId]. */
    @Synchronized
    fun publishArt(trackId: String, artPath: String) {
        _state.value = NowPlaying(trackId, artPath, wants)
    }

    @Synchronized
    fun setWantsToPlay(value: Boolean) {
        wants = value
        val s = _state.value
        if (s.wantsToPlay != value) _state.value = s.copy(wantsToPlay = value)
    }

    /** The player session ended: back to "nothing playing", which shows the fallback wallpaper. */
    @Synchronized
    fun clear() {
        wants = false
        _state.value = NowPlaying()
    }
}

/**
 * Versioned on-disk cover cache, keyed by track id. Keeps only the current and previous cover
 * while a session is alive and is wiped when the session starts or ends, so no cover outlives
 * the player. Bumping [VERSION] makes the next start delete the old folder.
 */
object ArtCache {
    private const val VERSION = 1
    private const val DIR_PREFIX = "lockscreen_art_v"

    private fun dir(context: Context): File {
        val root = context.applicationContext.filesDir
        val d = File(root, "$DIR_PREFIX$VERSION")
        if (!d.exists()) {
            d.mkdirs()
            root.listFiles()?.forEach {
                if (it.isDirectory && it.name.startsWith(DIR_PREFIX) && it.name != d.name) it.deleteRecursively()
            }
        }
        return d
    }

    private fun safe(trackId: String) = trackId.replace(Regex("[^A-Za-z0-9_-]"), "_")

    fun fileFor(context: Context, trackId: String): File = File(dir(context), "${safe(trackId)}.img")

    /** Writes the cover atomically; returns its file, or null if the write failed. */
    fun store(context: Context, trackId: String, bytes: ByteArray): File? = try {
        val target = fileFor(context, trackId)
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeBytes(bytes)
        if (target.exists()) target.delete()
        if (tmp.renameTo(target)) target else null
    } catch (_: Exception) {
        null
    }

    /** Deletes every cover except those of [keep] (track ids). */
    fun prune(context: Context, keep: Set<String>) {
        val keepNames = keep.map { "${safe(it)}.img" }.toSet()
        dir(context).listFiles()?.forEach { if (it.name !in keepNames) it.delete() }
    }

    fun clearAll(context: Context) {
        dir(context).listFiles()?.forEach { it.delete() }
    }
}

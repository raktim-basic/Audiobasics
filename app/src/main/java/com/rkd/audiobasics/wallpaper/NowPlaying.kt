package com.rkd.audiobasics.wallpaper

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File

/**
 * The only thing the wallpaper engine knows about playback.
 * [trackId] is "" until a cover has been published. [artPath] is a file in [ArtCache].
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

    /** After a reboot or process kill: bring back the last saved cover, paused (monochrome). */
    @Synchronized
    fun restore(context: Context) {
        if (_state.value.trackId.isNotEmpty()) return
        val (id, path) = ArtCache.loadLast(context) ?: return
        _state.value = NowPlaying(id, path, wants)
    }

    /** A new cover is ready on disk for [trackId]. */
    @Synchronized
    fun publishArt(context: Context, trackId: String, artPath: String) {
        _state.value = NowPlaying(trackId, artPath, wants)
        ArtCache.saveLast(context, trackId)
    }

    @Synchronized
    fun setWantsToPlay(value: Boolean) {
        wants = value
        val s = _state.value
        if (s.wantsToPlay != value) _state.value = s.copy(wantsToPlay = value)
    }
}

/**
 * Versioned on-disk cover cache, keyed by track id. Keeps only the current and previous cover.
 * Bumping [VERSION] makes the next start delete the old folder.
 */
object ArtCache {
    private const val VERSION = 1
    private const val DIR_PREFIX = "lockscreen_art_v"
    private const val LAST_FILE = "last.json"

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
        val keepNames = keep.map { "${safe(it)}.img" }.toSet() + LAST_FILE
        dir(context).listFiles()?.forEach { if (it.name !in keepNames) it.delete() }
    }

    fun saveLast(context: Context, trackId: String) {
        try {
            File(dir(context), LAST_FILE).writeText(
                JSONObject().put("v", VERSION).put("trackId", trackId).toString()
            )
        } catch (_: Exception) {
        }
    }

    /** The last published track and its cover file, if both still exist. */
    fun loadLast(context: Context): Pair<String, String>? = try {
        val f = File(dir(context), LAST_FILE)
        if (!f.exists()) null else {
            val o = JSONObject(f.readText())
            val id = o.optString("trackId")
            val art = fileFor(context, id)
            if (o.optInt("v") == VERSION && id.isNotEmpty() && art.length() > 0) id to art.absolutePath else null
        }
    } catch (_: Exception) {
        null
    }
}

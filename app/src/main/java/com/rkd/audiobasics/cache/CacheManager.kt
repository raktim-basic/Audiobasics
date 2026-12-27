package com.rkd.audiobasics.cache

import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.ensureActive
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import android.os.StatFs
import android.util.Log
import com.rkd.audiobasics.api.Innertube
import com.rkd.audiobasics.data.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

object CacheManager {

    private const val CACHE_DIR = "audiobasics_cache"
    private const val THUMB_DIR = "audiobasics_thumbs"
    private const val LYRICS_DIR = "audiobasics_lyrics"
    private const val MIN_STORAGE_BYTES = 512L * 1024 * 1024

    // IOS UA matches MusicService — needed so CDN accepts our download requests
    private const val IOS_USER_AGENT =
        "com.google.ios.youtube/21.03.1 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X)"

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val thumbClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    fun getCacheDir(context: Context): File {
        val dir = File(context.filesDir, CACHE_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getThumbDir(context: Context): File {
        val dir = File(context.filesDir, THUMB_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getLyricsDir(context: Context): File {
        val dir = File(context.filesDir, LYRICS_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getCacheFile(context: Context, songId: String): File =
        File(getCacheDir(context), "$songId.m4a")

    fun getThumbFile(context: Context, songId: String): File =
        File(getThumbDir(context), "$songId.jpg")

    fun getLyricsFile(context: Context, songId: String): File =
        File(getLyricsDir(context), "$songId.json")

    fun isCached(context: Context, songId: String): Boolean {
        val f = getCacheFile(context, songId)
        return f.exists() && f.length() > 0
    }

    fun isThumbCached(context: Context, songId: String): Boolean {
        val f = getThumbFile(context, songId)
        return f.exists() && f.length() > 0
    }

    fun isLyricsCached(context: Context, songId: String): Boolean {
        val f = getLyricsFile(context, songId)
        return f.exists() && f.length() > 0
    }

    fun getCachedThumbPath(context: Context, songId: String): String? {
        val f = getThumbFile(context, songId)
        return if (f.exists() && f.length() > 0) f.absolutePath else null
    }

    fun getCachedFilePath(context: Context, songId: String): String? {
        val f = getCacheFile(context, songId)
        return if (f.exists() && f.length() > 0) f.absolutePath else null
    }

    fun saveLyrics(context: Context, songId: String, lyricsJson: String) {
        try {
            getLyricsFile(context, songId).writeText(lyricsJson)
        } catch (e: Exception) {
            Log.e("CacheManager", "Failed to save lyrics for $songId: ${e.message}")
        }
    }

    fun loadLyrics(context: Context, songId: String): String? {
        return try {
            val f = getLyricsFile(context, songId)
            if (f.exists() && f.length() > 0) f.readText() else null
        } catch (e: Exception) {
            Log.e("CacheManager", "Failed to load lyrics for $songId: ${e.message}")
            null
        }
    }

    fun hasEnoughStorage(context: Context): Boolean {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            stat.availableBlocksLong * stat.blockSizeLong > MIN_STORAGE_BYTES
        } catch (e: Exception) { true }
    }

    fun getCacheSizeBytes(context: Context): Long {
        val audio = getCacheDir(context).listFiles()?.sumOf { it.length() } ?: 0L
        val thumb = getThumbDir(context).listFiles()?.sumOf { it.length() } ?: 0L
        val lyrics = getLyricsDir(context).listFiles()?.sumOf { it.length() } ?: 0L
        return audio + thumb + lyrics
    }

    fun getCacheSizeString(context: Context): String {
        val bytes = getCacheSizeBytes(context)
        return when {
            bytes <= 0 -> ""
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            bytes < 1024L * 1024 * 1024 -> "${"%.1f".format(bytes / (1024.0 * 1024.0))} MB"
            else -> "${"%.2f".format(bytes / (1024.0 * 1024.0 * 1024.0))} GB"
        }
    }

    suspend fun cacheThumbnail(context: Context, songId: String, url: String): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val thumbFile = getThumbFile(context, songId)
                if (thumbFile.exists() && thumbFile.length() > 0) return@withContext true
                if (url.isBlank()) return@withContext false
                val request = Request.Builder().url(url).build()
                val response = thumbClient.newCall(request).execute()
                if (!response.isSuccessful) return@withContext false
                val bytes = response.body?.bytes() ?: return@withContext false
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    ?: return@withContext false
                FileOutputStream(thumbFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                }
                true
            } catch (e: Exception) {
                Log.e("CacheManager", "Thumb cache failed $songId: ${e.message}")
                false
            }
        }

    /** Running downloads by song ID, as title to percent (-1 until the size is known). */
    val progress = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Pair<String, Int>>>(emptyMap())

    private const val CHUNK = 1024 * 1024L
    private const val MAX_FAILURES = 5
    private val locks = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()

    // A piece that stalls, or crawls below about 17 KB/s, is dropped and asked for again.
    private val chunkClient by lazy {
        downloadClient.newBuilder()
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Downloads a song. [force] fetches a fresh copy even if one exists; the old file stays
     * untouched until the new one is complete.
     */
    suspend fun cacheSong(context: Context, song: Song, force: Boolean = false): CacheResult =
        withContext(Dispatchers.IO) {
            if (!hasEnoughStorage(context)) return@withContext CacheResult.StorageLow
            val cacheFile = getCacheFile(context, song.id)
            // A refresh has its own lock and temp file, so a hanging download can't block it.
            val name = if (force) "${song.id}.refresh" else song.id
            locks.getOrPut(name) { kotlinx.coroutines.sync.Mutex() }.withLock {
                var error: String? = null
                if (force || !cacheFile.exists() || cacheFile.length() == 0L) {
                    val tempFile = File(getCacheDir(context), "$name.tmp")
                    try {
                        progress.update { it + (song.id to (song.title to -1)) }
                        error = download(context, song, tempFile)
                        if (error == null && !tempFile.renameTo(cacheFile)) error = "Failed to save file"
                    } finally {
                        tempFile.delete()
                        progress.update { it - song.id }
                    }
                }
                val failed = error
                if (failed == null) {
                    if (!isThumbCached(context, song.id) && song.thumbnail.isNotBlank()) {
                        cacheThumbnail(context, song.id, song.thumbnail)
                    }
                    CacheResult.Success
                } else {
                    Log.e("CacheManager", "Download failed for ${song.title}: $failed")
                    // Why the stream lookup itself failed (login required, client errors), if it did.
                    val failure = Innertube.getLastFailure(song.id)
                    val log = (failure?.log ?: "videoId=${song.id}") + "\nDownload: $failed"
                    CacheResult.Failed(failed, loginRequired = failure?.loginRequired == true, log = log)
                }
            }
        }

    /**
     * Fetches the song in 1 MB pieces. Returns null only when every byte the server
     * announced has arrived, otherwise the reason it gave up.
     */
    private suspend fun download(context: Context, song: Song, tempFile: File): String? {
        var url: String? = null
        var total = -1L
        var done = 0L
        var failures = 0
        var lastError = "Unknown error"
        tempFile.delete()

        while (failures < MAX_FAILURES) {
            kotlin.coroutines.coroutineContext.ensureActive()
            try {
                val streamUrl = url
                    ?: Innertube.getStreamUrl(context, song.id, forDownload = true)?.first
                    ?: throw java.io.IOException("Could not get stream URL")
                url = streamUrl
                val end = if (total > 0) minOf(done + CHUNK, total) - 1 else done + CHUNK - 1
                val request = Request.Builder()
                    .url(streamUrl)
                    .addHeader("User-Agent", Innertube.userAgentForStreamUrl(streamUrl) ?: IOS_USER_AGENT)
                    .addHeader("Accept", "*/*")
                    .addHeader("Accept-Encoding", "identity")
                    .addHeader("Range", "bytes=$done-$end")
                    .build()

                chunkClient.newCall(request).execute().use { response ->
                    if (response.code != 200 && response.code != 206) {
                        throw java.io.IOException("HTTP ${response.code}")
                    }
                    val body = response.body ?: throw java.io.IOException("Empty response body")
                    // 206 is one piece; 200 means the server ignored the range and sent it all.
                    val whole = response.code == 200
                    val size = if (whole) body.contentLength()
                    else response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: -1L
                    if (size <= 0) throw java.io.IOException("Server didn't say how big the song is")
                    if (total > 0 && size != total) {
                        // The new link points at a different encoding: start over.
                        total = -1L
                        done = 0L
                        throw java.io.IOException("Song size changed")
                    }
                    total = size
                    if (whole) done = 0L
                    java.io.RandomAccessFile(tempFile, "rw").use { out ->
                        out.setLength(done)
                        out.seek(done)
                        val buffer = ByteArray(64 * 1024)
                        body.byteStream().use { input ->
                            while (true) {
                                val n = input.read(buffer)
                                if (n == -1) break
                                out.write(buffer, 0, n)
                                // Kept even if the piece breaks off: the retry resumes here.
                                done += n
                            }
                        }
                    }
                }
                failures = 0
                progress.update { it + (song.id to (song.title to (done * 100 / total).toInt())) }
                if (done == total) return if (total < 10_000) "Downloaded file too small" else null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
                lastError = e.message ?: "Unknown error"
                Log.w("CacheManager", "Piece failed for ${song.id} at $done: $lastError")
                url = null // links expire or get refused; fetch a new one
                kotlinx.coroutines.delay(1000L * failures)
            }
        }
        return lastError
    }

    /**
     * Every song ID that has anything on disk: audio, thumbnail, lyrics or a half-finished
     * download. Used to find files whose song is no longer in the library.
     */
    fun listCachedSongIds(context: Context): Set<String> {
        val ids = HashSet<String>()
        for (dir in listOf(getCacheDir(context), getThumbDir(context), getLyricsDir(context))) {
            dir.listFiles()?.forEach { f ->
                if (f.isFile) ids += f.name.substringBefore('.') // video IDs have no dots
            }
        }
        return ids
    }

    /**
     * Deletes every downloaded file (audio, thumbnails, lyrics, half-finished downloads) except
     * those of [keepSongIds] — used for "Clear downloads", where the song that is playing right
     * now is left alone so its file isn't pulled out from under the player.
     */
    fun clearAllDownloads(context: Context, keepSongIds: Set<String> = emptySet()) {
        for (dir in listOf(getCacheDir(context), getThumbDir(context), getLyricsDir(context))) {
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.substringBeforeLast('.') !in keepSongIds) f.delete()
            }
        }
    }

    fun removeCachedSong(context: Context, songId: String) {
        getCacheFile(context, songId).let { if (it.exists()) it.delete() }
        getThumbFile(context, songId).let { if (it.exists()) it.delete() }
        getLyricsFile(context, songId).let { if (it.exists()) it.delete() }
        File(getCacheDir(context), "$songId.tmp").let { if (it.exists()) it.delete() }
        File(getCacheDir(context), "$songId.refresh.tmp").delete()
    }
}

sealed class CacheResult {
    object Success : CacheResult()
    object StorageLow : CacheResult()
    data class Failed(
        val reason: String,
        val loginRequired: Boolean = false,
        val log: String = reason
    ) : CacheResult()
}

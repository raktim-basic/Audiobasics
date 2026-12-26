package com.rkd.audiobasics.utils

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * The picture at the top of the Updater screen: update.png in raktim-basic/ab-configs.
 * The last good copy is kept in the app's own files (not the cache), so it survives "Clear cache"
 * and shows offline.
 */
object UpdateHeaderImage {

    private const val URL =
        "https://raw.githubusercontent.com/raktim-basic/ab-configs/main/update.png"
    private const val FILE_NAME = "update_header.png"
    private const val MAX_BYTES = 10 * 1024 * 1024
    private const val MAX_WIDTH = 2160

    private val client by lazy { OkHttpClient() }

    @Volatile
    private var memory: ImageBitmap? = null

    /** The saved picture, or null if none has ever been downloaded. */
    fun saved(context: Context): ImageBitmap? {
        memory?.let { return it }
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return null
        return runCatching { decode(file.readBytes()) }.getOrNull()?.also { memory = it }
    }

    /**
     * Downloads the current picture. Returns it only if it differs from the saved one; returns
     * null when it is unchanged or anything fails, leaving the saved copy alone.
     */
    suspend fun refresh(context: Context): ImageBitmap? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(URL)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .build()
            val bytes = client.newCall(request).execute().use { response ->
                val body = response.body
                if (!response.isSuccessful || body == null || body.contentLength() > MAX_BYTES) null
                else body.bytes()
            } ?: return@withContext null
            if (bytes.size > MAX_BYTES) return@withContext null

            val file = File(context.filesDir, FILE_NAME)
            if (file.exists() && file.readBytes().contentEquals(bytes)) return@withContext null

            // Decode before saving, so a broken upload never replaces a good picture.
            val image = decode(bytes) ?: return@withContext null
            val temp = File.createTempFile("update_header", ".tmp", context.filesDir)
            temp.writeBytes(bytes)
            if (!temp.renameTo(file)) temp.delete()
            memory = image
            image
        } catch (_: Exception) {
            null
        }
    }

    private fun decode(bytes: ByteArray): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > MAX_WIDTH) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    }
}

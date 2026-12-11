package com.rkd.audiobasics.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * The wallpaper shown on the lock screen whenever Audiobasics is not running (no player session).
 * The chosen image is copied into app storage, so it keeps working if the original is deleted.
 * With nothing chosen the fallback is plain black. It is drawn as is: no dim, no grayscale.
 */
object FallbackWallpaper {
    private const val FILE_NAME = "lockscreen_fallback.jpg"
    private const val MAX_SIDE = 2560

    private val _revision = MutableStateFlow(0)

    /** Bumps whenever the fallback is set or cleared, so a running engine reloads it. */
    val revision: StateFlow<Int> = _revision.asStateFlow()

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)

    fun exists(context: Context): Boolean = file(context).length() > 0

    fun path(context: Context): String = file(context).absolutePath

    /** Copies, downscales and EXIF-rotates the picked image. Runs on the calling (IO) thread. */
    fun setFromUri(context: Context, uri: Uri): Boolean = try {
        val resolver = context.applicationContext.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        }
        if (decoded == null) false else {
            val rotation = resolver.openInputStream(uri)?.use { exifRotation(it) } ?: 0
            val bmp = if (rotation == 0) decoded else {
                val m = Matrix().apply { postRotate(rotation.toFloat()) }
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
                    .also { if (it !== decoded) decoded.recycle() }
            }
            val target = file(context)
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            bmp.recycle()
            if (target.exists()) target.delete()
            val ok = tmp.renameTo(target)
            if (ok) _revision.value = _revision.value + 1
            ok
        }
    } catch (_: Throwable) {
        false
    }

    fun clear(context: Context) {
        file(context).delete()
        _revision.value = _revision.value + 1
    }

    private fun exifRotation(stream: java.io.InputStream): Int = try {
        when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    } catch (_: Exception) {
        0
    }
}

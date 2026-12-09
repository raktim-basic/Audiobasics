package com.rkd.audiobasics.wallpaper

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.os.Build

/**
 * Whether Audiobasics is the current lock screen wallpaper, and the bookkeeping behind the
 * "your wallpaper was reset" announcement. No code can run at the moment of a force stop, so
 * the reset is noticed the next time the app opens: it was active before, and it isn't now.
 */
object WallpaperStatus {
    private const val PREFS = "lockscreen_wallpaper_prefs"
    private const val KEY_WAS_ACTIVE = "was_active"
    private const val KEY_DONT_REMIND = "dont_remind"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Live check only. */
    fun isActive(context: Context): Boolean = try {
        val wm = WallpaperManager.getInstance(context.applicationContext)
        val info = if (Build.VERSION.SDK_INT >= 34) wm.getWallpaperInfo(WallpaperManager.FLAG_LOCK) else wm.wallpaperInfo
        info?.component == ComponentName(context.applicationContext, AlbumArtWallpaperService::class.java)
    } catch (_: Exception) {
        false
    }

    /** Live check that also remembers "it was active", for the reset announcement. */
    fun refresh(context: Context): Boolean {
        val active = isActive(context)
        if (active) prefs(context).edit().putBoolean(KEY_WAS_ACTIVE, true).putBoolean(KEY_DONT_REMIND, false).apply()
        return active
    }

    /** True when it was active before and is not any more (force stop, crash, or changed by hand). */
    fun wasReset(context: Context): Boolean {
        if (isActive(context)) return false
        val p = prefs(context)
        return p.getBoolean(KEY_WAS_ACTIVE, false) && !p.getBoolean(KEY_DONT_REMIND, false)
    }

    fun dontRemindAgain(context: Context) {
        prefs(context).edit().putBoolean(KEY_DONT_REMIND, true).putBoolean(KEY_WAS_ACTIVE, false).apply()
    }
}

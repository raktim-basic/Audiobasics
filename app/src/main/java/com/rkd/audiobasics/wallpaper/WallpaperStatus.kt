package com.rkd.audiobasics.wallpaper

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.os.Build

/**
 * Where Audiobasics is the current wallpaper (home screen, lock screen or both), and the bookkeeping behind the
 * "your wallpaper was reset" announcement. No code can run at the moment of a force stop, so
 * the reset is noticed the next time the app opens: it was active before, and it isn't now.
 */
object WallpaperStatus {
    private const val PREFS = "lockscreen_wallpaper_prefs"
    private const val KEY_WAS_ACTIVE = "was_active"
    private const val KEY_DONT_REMIND = "dont_remind"
    private const val KEY_ASK_FALLBACK = "ask_fallback"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Where the music wallpaper is applied. */
    enum class Location { NONE, HOME, LOCK, BOTH }

    /**
     * Only Android 14+ can tell which screen holds which live wallpaper (getWallpaperInfo(flag)).
     * Below that the lock screen can't be inspected, so the UI is a plain "Set" button instead of
     * an on/off switch, and the reset announcement and fallback prompt are skipped.
     */
    val detectionSupported: Boolean get() = Build.VERSION.SDK_INT >= 34

    /** Live check of where Audiobasics is the wallpaper (home, lock, both, or neither). */
    fun location(context: Context): Location {
        if (!detectionSupported) return Location.NONE
        return try {
            val wm = WallpaperManager.getInstance(context.applicationContext)
            val ours = ComponentName(context.applicationContext, AlbumArtWallpaperService::class.java)
            val home = wm.getWallpaperInfo(WallpaperManager.FLAG_SYSTEM)?.component == ours
            // No separate lock wallpaper means the lock screen mirrors the home screen.
            val separateLock = wm.getWallpaperId(WallpaperManager.FLAG_LOCK) >= 0
            val lock = if (separateLock) {
                wm.getWallpaperInfo(WallpaperManager.FLAG_LOCK)?.component == ours
            } else {
                home
            }
            when {
                home && lock -> Location.BOTH
                home -> Location.HOME
                lock -> Location.LOCK
                else -> Location.NONE
            }
        } catch (_: Exception) {
            Location.NONE
        }
    }

    /** Live check only: applied on the home screen, the lock screen, or both. */
    fun isActive(context: Context): Boolean = location(context) != Location.NONE

    /** Puts back the system wallpaper on whichever screens currently show ours. */
    fun turnOff(context: Context): Boolean = try {
        val wm = WallpaperManager.getInstance(context.applicationContext)
        when (location(context)) {
            Location.NONE -> {}
            Location.HOME -> wm.clear(WallpaperManager.FLAG_SYSTEM)
            Location.LOCK -> wm.clear(WallpaperManager.FLAG_LOCK)
            Location.BOTH -> wm.clear(WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK)
        }
        true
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

    /**
     * Whether turning the Music wallpaper switch on should ask for a fallback wallpaper. True the
     * very first time, and again after the person has switched it off by hand. A crash or force
     * stop never re-arms it (nobody touched the switch), so re-applying after one doesn't ask.
     */
    fun shouldAskFallback(context: Context): Boolean = prefs(context).getBoolean(KEY_ASK_FALLBACK, true)

    fun setAskFallback(context: Context, ask: Boolean) {
        prefs(context).edit().putBoolean(KEY_ASK_FALLBACK, ask).apply()
    }

    fun dontRemindAgain(context: Context) {
        prefs(context).edit().putBoolean(KEY_DONT_REMIND, true).putBoolean(KEY_WAS_ACTIVE, false).apply()
    }
}

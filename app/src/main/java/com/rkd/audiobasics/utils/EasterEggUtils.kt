package com.rkd.audiobasics.utils

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import java.time.LocalDate

/**
 * Date-based easter eggs, checked against the device's local clock (minSdk 26 has native
 * java.time support, no desugaring needed for this). No anti-clock-tamper handling — these
 * are just for fun, not anything worth guarding against a changed system date.
 *
 * Every check reads the clock when it is called. Nothing may cache the result in a value that lives as
 * long as the process: the live wallpaper keeps the process alive for weeks, so a value captured at
 * process start would never see the date change.
 */
object EasterEggUtils {

    private const val ANNIVERSARY_MONTH = 2
    private const val ANNIVERSARY_DAY = 22

    private const val APRIL_FOOLS_MONTH = 4
    private const val APRIL_FOOLS_DAY = 1

    /** Feb 22 — the day Audiobasics v1.0 launched. */
    fun isAnniversaryDay(): Boolean {
        val today = LocalDate.now()
        return today.monthValue == ANNIVERSARY_MONTH && today.dayOfMonth == ANNIVERSARY_DAY
    }

    /** April 1st. */
    fun isAprilFoolsDay(): Boolean {
        val today = LocalDate.now()
        return today.monthValue == APRIL_FOOLS_MONTH && today.dayOfMonth == APRIL_FOOLS_DAY
    }

    /**
     * A small number that changes whenever either egg turns on or off. MainActivity compares it between
     * onCreate and onStart, so an activity that stayed alive across midnight gets recreated and picks the
     * new fonts and player style up.
     */
    fun stateKey(): Int =
        (if (isAprilFoolsDay()) 1 else 0) or (if (isAnniversaryDay()) 2 else 0)

    private const val DEFAULT_ALIAS = "com.rkd.audiobasics.MainActivityDefault"
    private const val ANNIVERSARY_ALIAS = "com.rkd.audiobasics.MainActivityAnniversary"

    /**
     * Makes exactly one of the two launcher aliases in the manifest enabled: the anniversary one on
     * Feb 22, the normal one on every other day. Safe to call as often as you like: an alias that is
     * already in the wanted state is left alone, so nothing is written and the launcher is not poked.
     * The default alias is enabled and the anniversary alias disabled in the manifest, so
     * COMPONENT_ENABLED_STATE_DEFAULT means that for each.
     */
    fun applyAnniversaryIcon(context: Context) {
        val pm = context.packageManager
        val anniversary = isAnniversaryDay()

        fun setIfNeeded(className: String, manifestEnabled: Boolean, wantEnabled: Boolean) {
            val component = ComponentName(context, className)
            val enabledNow = when (pm.getComponentEnabledSetting(component)) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> manifestEnabled
                else -> false
            }
            if (enabledNow == wantEnabled) return
            pm.setComponentEnabledSetting(
                component,
                if (wantEnabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        }

        // Enable the one that should show before disabling the other, so the app never has a moment
        // with no launcher entry at all.
        if (anniversary) {
            setIfNeeded(ANNIVERSARY_ALIAS, manifestEnabled = false, wantEnabled = true)
            setIfNeeded(DEFAULT_ALIAS, manifestEnabled = true, wantEnabled = false)
        } else {
            setIfNeeded(DEFAULT_ALIAS, manifestEnabled = true, wantEnabled = true)
            setIfNeeded(ANNIVERSARY_ALIAS, manifestEnabled = false, wantEnabled = false)
        }
    }
}

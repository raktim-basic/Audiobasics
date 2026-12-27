package com.rkd.audiobasics.ui

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Playlists hidden from the Library screen. Kept on this device only; never synced. */
object HiddenPlaylists {
    private const val PREFS = "hidden_playlists"
    private const val KEY = "ids"
    private val state = MutableStateFlow<Set<String>>(emptySet())
    private var loaded = false

    fun ids(context: Context): StateFlow<Set<String>> {
        if (!loaded) {
            state.value = prefs(context).getStringSet(KEY, emptySet()).orEmpty().toSet()
            loaded = true
        }
        return state
    }

    fun setHidden(context: Context, id: String, hidden: Boolean) {
        val current = ids(context).value
        val next = if (hidden) current + id else current - id
        state.value = next
        prefs(context).edit().putStringSet(KEY, next).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

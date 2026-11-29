package com.mojrucek.app.ui.theme

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** How the app picks its colours: like the phone (the default), or always light, or always dark. */
enum class ThemeMode {
    SYSTEM, LIGHT, DARK;

    /** Dark or light, given whether the phone itself is in dark mode right now. */
    fun isDark(systemIsDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemIsDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        /** The stored name back to a mode; anything missing or unknown means [SYSTEM]. */
        fun fromStorage(name: String?): ThemeMode = entries.firstOrNull { it.name == name } ?: SYSTEM
    }
}

/**
 * The user's choice of [ThemeMode], kept on this phone (not per account, not synced). [mode] is Compose state, so the whole app
 * recolours the moment it changes.
 */
class ThemePreference(private val prefs: SharedPreferences) {
    var mode: ThemeMode by mutableStateOf(ThemeMode.fromStorage(prefs.getString(KEY, null)))
        private set

    fun set(newMode: ThemeMode) {
        mode = newMode
        prefs.edit().putString(KEY, newMode.name).apply()
    }

    private companion object {
        const val KEY = "theme_mode"
    }
}

package com.mojrucek.app.ui.theme

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** How the app picks its colours: always light (the default) or always dark. The phone's own setting is not followed. */
enum class ThemeMode {
    LIGHT, DARK;

    /** Dark or light colours for this mode. */
    val isDark: Boolean get() = this == DARK

    companion object {
        /** The stored name back to a mode; anything missing or unknown (an older "SYSTEM" included) means [LIGHT]. */
        fun fromStorage(name: String?): ThemeMode = entries.firstOrNull { it.name == name } ?: LIGHT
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

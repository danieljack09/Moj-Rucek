package com.mojrucek.app.ui.theme

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThemePreferenceInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    // a separate file from the app's real one, so a test never changes what the user chose
    private val prefs get() = context.getSharedPreferences("ui-test", Context.MODE_PRIVATE)

    @Before fun clean() { prefs.edit().clear().commit() }
    @After fun cleanAfter() { prefs.edit().clear().commit() }

    @Test fun startsLight() {
        assertEquals(ThemeMode.LIGHT, ThemePreference(prefs).mode)
    }

    @Test fun aChoiceIsRememberedNextTime() {
        ThemePreference(prefs).set(ThemeMode.DARK)
        assertEquals(ThemeMode.DARK, ThemePreference(prefs).mode)
        ThemePreference(prefs).set(ThemeMode.LIGHT)
        assertEquals(ThemeMode.LIGHT, ThemePreference(prefs).mode)
    }

    @Test fun theModeChangesAtOnce() {
        val pref = ThemePreference(prefs)
        pref.set(ThemeMode.DARK)
        assertEquals(ThemeMode.DARK, pref.mode)
    }

    @Test fun anUnreadableValueFallsBackToLight() {
        prefs.edit().putString("theme_mode", "garbage").commit()
        assertEquals(ThemeMode.LIGHT, ThemePreference(prefs).mode)
    }

    @Test fun anOlderSystemChoiceFallsBackToLight() {
        prefs.edit().putString("theme_mode", "SYSTEM").commit()
        assertEquals(ThemeMode.LIGHT, ThemePreference(prefs).mode)
    }
}

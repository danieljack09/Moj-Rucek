package com.mojrucek.app.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeModeTest {

    @Test fun `light is light and dark is dark`() {
        assertFalse(ThemeMode.LIGHT.isDark)
        assertTrue(ThemeMode.DARK.isDark)
    }

    @Test fun `a stored name comes back as the same mode`() {
        ThemeMode.entries.forEach { assertEquals(it, ThemeMode.fromStorage(it.name)) }
    }

    @Test fun `nothing stored, or something unknown, means light`() {
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromStorage(null))
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromStorage(""))
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromStorage("PURPLE"))
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromStorage("dark"))   // names are exact, case included
    }

    @Test fun `an older SYSTEM choice falls back to light`() {
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromStorage("SYSTEM"))
    }

    @Test fun `there are exactly two choices, light first`() {
        assertEquals(listOf(ThemeMode.LIGHT, ThemeMode.DARK), ThemeMode.entries)
    }
}

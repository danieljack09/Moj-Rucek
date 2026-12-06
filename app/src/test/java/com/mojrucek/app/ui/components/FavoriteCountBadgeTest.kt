package com.mojrucek.app.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/** The number shown next to the heart: short enough never to push the buttons off the screen. */
class FavoriteCountBadgeTest {

    @Test fun `up to 999 the number is shown as it is`() {
        assertEquals("1", shortCount(1))
        assertEquals("42", shortCount(42))
        assertEquals("999", shortCount(999))
    }

    @Test fun `a thousand and up is shortened with one decimal`() {
        assertEquals("1к", shortCount(1_000))
        assertEquals("1,2к", shortCount(1_234))
        assertEquals("9,9к", shortCount(9_999))
    }

    @Test fun `from ten thousand the decimal is dropped`() {
        assertEquals("10к", shortCount(10_000))
        assertEquals("12к", shortCount(12_345))
        assertEquals("999к", shortCount(999_999))
    }

    @Test fun `a million and up uses m`() {
        assertEquals("1м", shortCount(1_000_000))
        assertEquals("1,5м", shortCount(1_500_000))
    }

    @Test fun `the short form never claims more than there is`() {
        // Always rounded down, so "1,9к" can never mean 2000.
        assertEquals("1,9к", shortCount(1_999))
        assertEquals("1к", shortCount(1_099))
    }
}

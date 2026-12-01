package com.mojrucek.app.domain.suggest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoMathTest {
    @Test fun sampleSize_keepsTheLongSideAtLeast1200() {
        assertEquals(1, PhotoMath.sampleSize(1000, 800))
        assertEquals(1, PhotoMath.sampleSize(2399, 100))
        assertEquals(2, PhotoMath.sampleSize(2400, 100))
        assertEquals(2, PhotoMath.sampleSize(4000, 3000))
        assertEquals(8, PhotoMath.sampleSize(9600, 100))
        assertEquals(1, PhotoMath.sampleSize(0, 0))
    }

    @Test fun scaledSize_shrinksKeepingProportions() {
        assertEquals(1200 to 900, PhotoMath.scaledSize(2400, 1800))
        assertEquals(900 to 1200, PhotoMath.scaledSize(1500, 2000))
        assertEquals(800 to 600, PhotoMath.scaledSize(800, 600))
        assertEquals(1200 to 1, PhotoMath.scaledSize(12000, 1))
    }

    @Test fun exifOrientation() {
        assertEquals(0, PhotoMath.rotationDegrees(1))
        assertEquals(90, PhotoMath.rotationDegrees(6))
        assertEquals(180, PhotoMath.rotationDegrees(3))
        assertEquals(270, PhotoMath.rotationDegrees(8))
        assertEquals(0, PhotoMath.rotationDegrees(0))
        assertEquals(setOf(2, 4, 5, 7), (0..9).filter { PhotoMath.isMirrored(it) }.toSet())
    }

    @Test fun limitsLeaveRoomUnderTheServersTwoMegabytes() {
        assertTrue(PhotoMath.MAX_BYTES < 2 * 1024 * 1024)
        assertEquals(PhotoMath.QUALITIES.sortedDescending(), PhotoMath.QUALITIES)
    }
}

class IngredientNameSuggestionsTest {
    private val names = listOf("Брашно", "Брашно за пица", "Бразилски орев", "Масло", "Маслинки", "Кашкавал")

    @Test fun nothingBeforeTwoLetters() = assertEquals(emptyList<String>(), IngredientNameSuggestions.suggest("Б", names))

    @Test fun startsWithComeFirst_shortestFirst() =
        assertEquals(listOf("Брашно", "Бразилски орев", "Брашно за пица"), IngredientNameSuggestions.suggest("бра", names))

    @Test fun containsAlsoMatches() = assertEquals(listOf("Кашкавал"), IngredientNameSuggestions.suggest("кав", names))

    @Test fun anExactNameNeedsNoHelp() = assertEquals(emptyList<String>(), IngredientNameSuggestions.suggest(" масло ", names))

    @Test fun limited() = assertEquals(2, IngredientNameSuggestions.suggest("ма", names, limit = 2).size)

    @Test fun duplicatesCollapse() =
        assertEquals(listOf("Маслинки"), IngredientNameSuggestions.suggest("мас", listOf("Маслинки", "Маслинки", "Маслинки")))
}

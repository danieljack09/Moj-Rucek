package com.mojrucek.app.domain

import com.mojrucek.app.domain.model.IngredientLine
import com.mojrucek.app.domain.model.MatchStatus
import com.mojrucek.app.domain.model.Readiness
import com.mojrucek.app.domain.unit.MeasurementUnit
import com.mojrucek.app.domain.usecase.RecipeMatchingUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeMatchingUseCaseTest {

    private fun line(name: String, qty: Double, unit: MeasurementUnit) =
        IngredientLine(name, name.lowercase(), qty, unit)

    @Test
    fun `recipe with everything available can be cooked now`() {
        val required = listOf(
            line("пилешко месо", 500.0, MeasurementUnit.GRAM),
            line("ориз", 200.0, MeasurementUnit.GRAM)
        )
        val available = listOf(
            line("пилешко месо", 1.0, MeasurementUnit.KILOGRAM),
            line("ориз", 300.0, MeasurementUnit.GRAM)
        )
        val result = RecipeMatchingUseCase.match(1, "Пилешко со ориз", required, available)

        assertTrue(result.canCookNow)
        assertEquals(2, result.coveredIngredients)
        assertEquals(Readiness.CAN_COOK_NOW, result.readiness)
    }

    @Test
    fun `matches the spec example - missing kromid and morkov`() {
        val required = listOf(
            line("пилешко месо", 1.0, MeasurementUnit.PIECE),
            line("ориз", 1.0, MeasurementUnit.PACKAGE),
            line("кромид", 1.0, MeasurementUnit.PIECE),
            line("морков", 1.0, MeasurementUnit.PIECE),
            line("масло", 1.0, MeasurementUnit.PIECE)
        )
        val available = listOf(
            line("пилешко месо", 1.0, MeasurementUnit.PIECE),
            line("ориз", 1.0, MeasurementUnit.PACKAGE),
            line("масло", 1.0, MeasurementUnit.PIECE)
        )
        val result = RecipeMatchingUseCase.match(1, "Пилешко со ориз", required, available)

        assertEquals(3, result.coveredIngredients)
        assertEquals(5, result.totalIngredients)
        assertEquals(2, result.missing.size)
        assertFalse(result.canCookNow)
    }

    @Test
    fun `insufficient quantity is reported, not treated as missing`() {
        val required = listOf(line("брашно", 500.0, MeasurementUnit.GRAM))
        val available = listOf(line("брашно", 200.0, MeasurementUnit.GRAM))
        val result = RecipeMatchingUseCase.match(1, "Леб", required, available)

        assertEquals(MatchStatus.INSUFFICIENT, result.matches.single().status)
        assertEquals(200.0, result.matches.single().availableQuantity, 0.0001)
    }

    @Test
    fun `unit mismatch is never silently treated as available`() {
        val required = listOf(line("кромид", 300.0, MeasurementUnit.GRAM))
        val available = listOf(line("кромид", 2.0, MeasurementUnit.PIECE))
        val result = RecipeMatchingUseCase.match(1, "Нешто", required, available)

        assertEquals(MatchStatus.UNIT_MISMATCH, result.matches.single().status)
        assertFalse(result.canCookNow)
    }

    @Test
    fun `missing ingredient is reported as missing with zero available`() {
        val required = listOf(line("лук", 2.0, MeasurementUnit.PIECE))
        val result = RecipeMatchingUseCase.match(1, "Нешто", required, emptyList())

        assertEquals(MatchStatus.MISSING, result.matches.single().status)
        assertEquals(0.0, result.matches.single().availableQuantity, 0.0001)
    }

    @Test
    fun `a line without an amount (to taste) never blocks a recipe, even when it is not at home`() {
        val required = listOf(line("ориз", 200.0, MeasurementUnit.GRAM), line("сол", 0.0, MeasurementUnit.GRAM))
        val available = listOf(line("ориз", 300.0, MeasurementUnit.GRAM))
        val result = RecipeMatchingUseCase.match(1, "Ориз", required, available)

        assertTrue(result.canCookNow)
        assertEquals(MatchStatus.AVAILABLE, result.matches.single { it.name == "сол" }.status)
    }

    @Test
    fun `a spoonful is covered by having the ingredient at home in any unit`() {
        val required = listOf(line("црвен пипер", 2.0, MeasurementUnit.TEASPOON), line("масло", 3.0, MeasurementUnit.TABLESPOON))
        val available = listOf(
            line("црвен пипер", 100.0, MeasurementUnit.GRAM),
            line("масло", 1.0, MeasurementUnit.LITER)
        )
        val result = RecipeMatchingUseCase.match(1, "Јадење", required, available)

        assertTrue(result.canCookNow)
        assertEquals(listOf(MatchStatus.AVAILABLE, MatchStatus.AVAILABLE), result.matches.map { it.status })
    }

    @Test
    fun `a spoonful of something not at home, or used up, is still missing`() {
        val required = listOf(line("црвен пипер", 1.0, MeasurementUnit.TEASPOON), line("нане", 1.0, MeasurementUnit.TEASPOON))
        val available = listOf(line("нане", 0.0, MeasurementUnit.GRAM))
        val result = RecipeMatchingUseCase.match(1, "Јадење", required, available)

        assertFalse(result.canCookNow)
        assertEquals(MatchStatus.MISSING, result.matches[0].status)
        assertEquals("a pantry entry with nothing left does not count", MatchStatus.UNIT_MISMATCH, result.matches[1].status)
    }

    @Test
    fun `garlic cloves are covered by garlic at home in any unit, and are missing without it`() {
        val have = RecipeMatchingUseCase.match(1, "Х", listOf(line("лук", 3.0, MeasurementUnit.CLOVE)), listOf(line("лук", 2.0, MeasurementUnit.PIECE)))
        assertEquals(MatchStatus.AVAILABLE, have.matches.single().status)
        val none = RecipeMatchingUseCase.match(1, "Х", listOf(line("лук", 3.0, MeasurementUnit.CLOVE)), emptyList())
        assertEquals(MatchStatus.MISSING, none.matches.single().status)
    }

    @Test
    fun `onion heads are matched against onions counted in pieces`() {
        val ok = RecipeMatchingUseCase.match(1, "Х", listOf(line("кромид", 2.0, MeasurementUnit.HEAD)), listOf(line("кромид", 3.0, MeasurementUnit.PIECE)))
        assertEquals(MatchStatus.AVAILABLE, ok.matches.single().status)
        val short = RecipeMatchingUseCase.match(1, "Х", listOf(line("кромид", 4.0, MeasurementUnit.HEAD)), listOf(line("кромид", 3.0, MeasurementUnit.PIECE)))
        assertEquals(MatchStatus.INSUFFICIENT, short.matches.single().status)
    }

    @Test
    fun `big and small spoons never convert into each other or into other units`() {
        val required = listOf(line("шеќер", 1.0, MeasurementUnit.TABLESPOON))
        val available = listOf(line("шеќер", 0.0, MeasurementUnit.TEASPOON))
        // nothing left of it, so the spoon rule does not apply and the units stay incompatible
        assertEquals(MatchStatus.UNIT_MISMATCH, RecipeMatchingUseCase.match(1, "Х", required, available).matches.single().status)
    }

    @Test
    fun `to taste lines are not counted as covered with an empty pantry`() {
        val required = listOf(
            line("брашно", 500.0, MeasurementUnit.GRAM),
            line("јајца", 2.0, MeasurementUnit.PIECE),
            line("сол", 0.0, MeasurementUnit.PIECE),
            line("бибер", 0.0, MeasurementUnit.PIECE)
        )
        val result = RecipeMatchingUseCase.match(1, "Х", required, emptyList())

        assertEquals(0, result.coveredIngredients)
        assertEquals(2, result.totalIngredients)
        assertEquals(0.0, result.coveragePercent, 0.0)
        assertFalse(result.canCookNow)
    }
}

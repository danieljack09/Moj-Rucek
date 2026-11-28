package com.mojrucek.app.domain.assistant

import com.mojrucek.app.data.entity.Ingredient
import com.mojrucek.app.data.entity.IngredientCategory
import com.mojrucek.app.domain.model.IngredientLine
import com.mojrucek.app.domain.unit.MeasurementUnit
import com.mojrucek.app.domain.usecase.RecipeMatchingUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CookNowAndExpiringTest {

    private val today = LocalDate.of(2026, 11, 28)

    private fun line(name: String, qty: Double, unit: MeasurementUnit = MeasurementUnit.GRAM) =
        IngredientLine(name, name.lowercase(), qty, unit)

    private fun pantryLines(vararg l: IngredientLine) = l.toList()

    private fun recipe(
        id: Long, name: String, required: List<IngredientLine>, pantry: List<IngredientLine>,
        minutes: Int = 30, favorite: Boolean = false
    ) = AssistantRecipe(RecipeMatchingUseCase.match(id, name, required, pantry, favorite), minutes)

    private fun item(name: String, qty: Double, daysFromToday: Long?) = Ingredient(
        name = name, normalizedName = Ingredient.normalize(name), category = IngredientCategory.DRUGO, quantity = qty,
        unit = MeasurementUnit.GRAM, expirationDateEpochDay = daysFromToday?.let { today.toEpochDay() + it }
    )

    // ---------- what can I cook now ----------

    @Test fun `a recipe that can be cooked now comes before one that is missing something`() {
        val pantry = pantryLines(line("ориз", 500.0), line("пилешко", 500.0))
        val ready = recipe(1, "Пилешко со ориз", listOf(line("ориз", 200.0), line("пилешко", 300.0)), pantry)
        val almost = recipe(2, "Ориз со зеленчук", listOf(line("ориз", 200.0), line("морков", 100.0)), pantry)
        assertEquals(listOf(1L, 2L), CookNowRanker.rank(listOf(almost, ready)).map { it.recipeId })
    }

    @Test fun `among recipes that are not ready, the one missing fewer ingredients wins`() {
        val pantry = pantryLines(line("ориз", 500.0))
        val missingOne = recipe(1, "А", listOf(line("ориз", 100.0), line("лук", 1.0)), pantry)
        val missingTwo = recipe(2, "Б", listOf(line("ориз", 100.0), line("лук", 1.0), line("морков", 1.0)), pantry)
        assertEquals(listOf(1L, 2L), CookNowRanker.rank(listOf(missingTwo, missingOne)).map { it.recipeId })
    }

    @Test fun `ties go to favourites, then the shorter time, then the name`() {
        val pantry = pantryLines(line("ориз", 500.0))
        val req = listOf(line("ориз", 100.0))
        val fav = recipe(1, "Ѕ", req, pantry, minutes = 90, favorite = true)
        val quick = recipe(2, "Я", req, pantry, minutes = 20)
        val slow = recipe(3, "А", req, pantry, minutes = 60)
        val noTime = recipe(4, "Б", req, pantry, minutes = 0)
        val sameQuickLater = recipe(5, "Ж", req, pantry, minutes = 20)
        val order = CookNowRanker.rank(listOf(noTime, slow, sameQuickLater, quick, fav)).map { it.recipeId }
        assertEquals(listOf(1L, 5L, 2L, 3L, 4L), order)
        assertEquals("favourite first", 1L, order.first())
        assertEquals("a recipe with no time given is last among equals", 4L, order.last())
        assertTrue("same time: by name (Ж before Я)", order.indexOf(5L) < order.indexOf(2L))
    }

    @Test fun `a recipe with nothing at all in common with the pantry is left out`() {
        val pantry = pantryLines(line("ориз", 500.0))
        val none = recipe(1, "Без ништо", listOf(line("морков", 100.0), line("сол", 0.0)), pantry)
        assertTrue("salt 'to taste' alone is not a reason to suggest it", CookNowRanker.rank(listOf(none)).isEmpty())
    }

    @Test fun `a recipe with no ingredients and an empty pantry give nothing`() {
        assertTrue(CookNowRanker.rank(emptyList()).isEmpty())
        val empty = recipe(1, "Празно", emptyList(), emptyList())
        assertTrue(CookNowRanker.rank(listOf(empty)).isEmpty())
    }

    @Test fun `only the best ten are returned`() {
        val pantry = pantryLines(line("ориз", 500.0))
        val many = (1..15).map { recipe(it.toLong(), "Р$it", listOf(line("ориз", 100.0)), pantry) }
        assertEquals(10, CookNowRanker.rank(many).size)
        assertEquals(3, CookNowRanker.rank(many, limit = 3).size)
    }

    // ---------- what expires soon ----------

    @Test fun `expiring items are the ones with something left that expire within three days or are already past`() {
        val pantry = listOf(
            item("Пилешко", 500.0, 2), item("Млеко", 1000.0, 0), item("Јогурт", 300.0, -2), item("Ориз", 500.0, 10),
            item("Сол", 500.0, null), item("Празно", 0.0, 1), item("Јајца", 6.0, 3), item("Сирење", 200.0, 4)
        )
        val result = ExpiringAdvice.expiring(pantry, today)
        assertEquals(listOf("Јогурт", "Млеко", "Пилешко", "Јајца"), result.map { it.name })
        assertEquals(listOf(-2L, 0L, 2L, 3L), result.map { it.daysLeft })
    }

    @Test fun `the number of days is measured from the given day, also across a month end`() {
        val meat = item("Месо", 1.0, null).copy(expirationDateEpochDay = LocalDate.of(2026, 12, 1).toEpochDay())
        val result = ExpiringAdvice.expiring(listOf(meat), LocalDate.of(2026, 11, 30), 3)
        assertEquals(1L, result.single().daysLeft)
    }

    @Test fun `recipes using more expiring items come first, even when another expires sooner, then the soonest expiring`() {
        val pantry = pantryLines(line("пилешко", 500.0), line("млеко", 1.0), line("јајца", 6.0))
        val twoItemsLater = recipe(1, "Две подоцна", listOf(line("пилешко", 100.0), line("јајца", 2.0)), pantry)
        val oneSoon = recipe(2, "Една рано", listOf(line("млеко", 100.0)), pantry)
        val oneLater = recipe(3, "Една доцна", listOf(line("јајца", 2.0)), pantry)
        val noUse = recipe(4, "Нема", listOf(line("ориз", 100.0)), pantry)
        val expiring = listOf(
            ExpiringIngredient("Млеко", "млеко", 0), ExpiringIngredient("Пилешко", "пилешко", 2), ExpiringIngredient("Јајца", "јајца", 3)
        )
        val result = ExpiringAdvice.suggest(listOf(noUse, oneLater, oneSoon, twoItemsLater), expiring)
        assertEquals(listOf(1L, 2L, 3L), result.map { it.recipe.recipeId })
        assertEquals(setOf("Пилешко", "Јајца"), result.first().uses.map { it.name }.toSet())
    }

    @Test fun `at most the requested number of expiring suggestions is returned`() {
        val pantry = pantryLines(line("млеко", 1.0))
        val many = (1..12).map { recipe(it.toLong(), "Р$it", listOf(line("млеко", 100.0)), pantry) }
        val expiring = listOf(ExpiringIngredient("Млеко", "млеко", 0))
        assertEquals(10, ExpiringAdvice.suggest(many, expiring).size)
        assertEquals(4, ExpiringAdvice.suggest(many, expiring, limit = 4).size)
    }

    @Test fun `nothing expiring means no suggestions`() {
        val pantry = pantryLines(line("ориз", 500.0))
        assertTrue(ExpiringAdvice.suggest(listOf(recipe(1, "А", listOf(line("ориз", 1.0)), pantry)), emptyList()).isEmpty())
    }

    // ---------- the words ----------

    @Test fun `the four menu options have exactly the agreed titles and descriptions`() {
        val items = listOf(AssistantTexts.MENU_COOK_NOW, AssistantTexts.MENU_EXPIRING, AssistantTexts.MENU_WEEK_PLAN, AssistantTexts.MENU_SUBSTITUTE)
        assertEquals(
            listOf(
                "Што да готвам денес?" to "Пронајди рецепти според намирниците што ги имаш дома.",
                "Искористи ги намирниците" to "Пронајди намирници на кои наскоро им истекува рокот и искористи ги навреме.",
                "Неделен план" to "Испланирај ги ручеците за целата недела на едно место.",
                "Замена за намирница" to "Немаш некоја намирница? Пронајди соодветна замена за рецептот."
            ),
            items.map { it.title to it.description }
        )
        assertEquals(4, items.map { it.title }.toSet().size)
        items.forEach { i -> assertTrue(i.title, !Regex("[A-Za-z]").containsMatchIn(i.title + i.description)) }
    }

    @Test fun `expiry wording`() {
        assertEquals("истекува денес", AssistantTexts.expiryLabel(0))
        assertEquals("истекува утре", AssistantTexts.expiryLabel(1))
        assertEquals("истекува за 3 дена", AssistantTexts.expiryLabel(3))
        assertEquals("истече вчера", AssistantTexts.expiryLabel(-1))
        assertEquals("истече пред 4 дена", AssistantTexts.expiryLabel(-4))
    }

    @Test fun `coverage and missing wording`() {
        val pantry = pantryLines(line("ориз", 500.0))
        val r = recipe(1, "А", listOf(line("ориз", 1.0), line("лук", 1.0), line("морков", 1.0), line("праз", 1.0), line("кромид", 1.0)), pantry)
        assertEquals("Покриени 1/5", AssistantTexts.coverageLabel(r.match))
        assertEquals("Недостига: лук, морков, праз и уште 1", AssistantTexts.missingLabel(r.match))
        val ready = recipe(2, "Б", listOf(line("ориз", 1.0)), pantry)
        assertNull(AssistantTexts.missingLabel(ready.match))
    }
}

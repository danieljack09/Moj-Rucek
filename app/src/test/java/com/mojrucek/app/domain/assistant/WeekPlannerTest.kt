package com.mojrucek.app.domain.assistant

import com.mojrucek.app.data.entity.RecipeCategory
import com.mojrucek.app.domain.model.IngredientLine
import com.mojrucek.app.domain.unit.MeasurementUnit
import com.mojrucek.app.domain.usecase.RecipeMatchingUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeekPlannerTest {

    private fun line(name: String, qty: Double = 100.0) = IngredientLine(name, name.lowercase(), qty, MeasurementUnit.GRAM)

    /** A recipe whose [needs] are all [atHome] or not: the share at home decides its pantry score. */
    private fun recipe(
        id: Long, name: String, needs: List<String> = listOf("ориз"), atHome: Set<String> = needs.toSet(),
        minutes: Int = 30, favorite: Boolean = false, category: RecipeCategory? = null, server: Boolean = false
    ): AssistantRecipe {
        val pantry = atHome.map { line(it, 1000.0) }
        val match = RecipeMatchingUseCase.match(id, name, needs.map { line(it) }, pantry, favorite)
        return AssistantRecipe(match, minutes, category, isServerRecipe = server)
    }

    private fun ids(p: WeekProposal) = p.meals.map { it.recipe.recipeId }

    // ---------- filling the days ----------

    @Test fun `every empty day gets a different recipe, in day order, whatever order the days were given`() {
        val recipes = (1L..5L).map { recipe(it, "Р$it") }
        val p = WeekPlanner.propose(recipes, WeekPlanRequest(emptyDays = listOf(5, 2, 2, 4)))
        assertEquals(listOf(2, 4, 5), p.meals.map { it.day })
        assertEquals("three different recipes", 3, ids(p).toSet().size)
        assertTrue(p.unfilled.isEmpty())
    }

    @Test fun `with no empty days nothing is proposed`() {
        val p = WeekPlanner.propose(listOf(recipe(1, "А")), WeekPlanRequest(emptyDays = emptyList()))
        assertTrue(p.meals.isEmpty() && p.unfilled.isEmpty())
    }

    @Test fun `more days than recipes leaves the rest unfilled because nothing fits, never repeating a recipe`() {
        val p = WeekPlanner.propose(listOf(recipe(1, "А"), recipe(2, "Б")), WeekPlanRequest(emptyDays = listOf(1, 2, 3, 4)))
        assertEquals(2, p.meals.size)
        assertEquals(listOf(UnfilledDay(3, UnfilledReason.NOTHING_FITS), UnfilledDay(4, UnfilledReason.NOTHING_FITS)), p.unfilled)
    }

    @Test fun `no recipes at all leaves every day unfilled`() {
        val p = WeekPlanner.propose(emptyList(), WeekPlanRequest(emptyDays = listOf(1, 2)))
        assertTrue(p.meals.isEmpty())
        assertEquals(listOf(1, 2), p.unfilled.map { it.day })
    }

    @Test fun `recipes without ingredients are never proposed`() {
        val empty = recipe(1, "Празно", needs = emptyList(), atHome = emptySet())
        val p = WeekPlanner.propose(listOf(empty), WeekPlanRequest(emptyDays = listOf(1)))
        assertTrue(p.meals.isEmpty())
    }

    @Test fun `meals already in the plan are not picked again`() {
        val planned = recipe(1, "Веќе во планот")
        val p = WeekPlanner.propose(listOf(planned, recipe(2, "Друго")), WeekPlanRequest(emptyDays = listOf(3), alreadyPlanned = listOf(planned)))
        assertEquals(listOf(2L), ids(p))
    }

    // ---------- what it prefers ----------

    @Test fun `a recipe the pantry covers better is chosen first`() {
        val covered = recipe(1, "Покриено", needs = listOf("а", "б"), atHome = setOf("а", "б"))
        val half = recipe(2, "Половина", needs = listOf("а", "в"), atHome = setOf("а"))
        val p = WeekPlanner.propose(listOf(half, covered), WeekPlanRequest(emptyDays = listOf(1)))
        assertEquals(listOf(1L), ids(p))
    }

    @Test fun `a favourite wins over a plain recipe with the same coverage`() {
        val plain = recipe(1, "А")
        val fav = recipe(2, "Я", favorite = true)
        assertEquals(listOf(2L), ids(WeekPlanner.propose(listOf(plain, fav), WeekPlanRequest(emptyDays = listOf(1)))))
    }

    @Test fun `a recipe that uses up something about to expire is preferred`() {
        val plain = recipe(1, "А", needs = listOf("ориз"))
        val uses = recipe(2, "Я", needs = listOf("ориз", "млеко"))
        val p = WeekPlanner.propose(listOf(plain, uses), WeekPlanRequest(emptyDays = listOf(1), expiringNames = setOf("млеко")))
        assertEquals(listOf(2L), ids(p))
    }

    @Test fun `variety - the same kind of dish is spread over the week when something else is nearly as good`() {
        val chicken1 = recipe(1, "А пилешко", category = RecipeCategory.PILESKO)
        val chicken2 = recipe(2, "Б пилешко", category = RecipeCategory.PILESKO)
        val pasta = recipe(3, "В паста", category = RecipeCategory.PASTA)
        val p = WeekPlanner.propose(listOf(chicken1, chicken2, pasta), WeekPlanRequest(emptyDays = listOf(1, 2)))
        assertEquals("first the alphabetical winner, then the other category instead of a second chicken", listOf(1L, 3L), ids(p))
    }

    @Test fun `a category already in the plan counts against more of it`() {
        val planned = recipe(10, "Планирано", category = RecipeCategory.RIBA)
        val fish = recipe(1, "А риба", category = RecipeCategory.RIBA)
        val rice = recipe(2, "Б ориз", category = RecipeCategory.ORIZ)
        val p = WeekPlanner.propose(listOf(fish, rice), WeekPlanRequest(emptyDays = listOf(5), alreadyPlanned = listOf(planned)))
        assertEquals(listOf(2L), ids(p))
    }

    @Test fun `what was cooked last week is less welcome, but still possible when it is clearly the best`() {
        val old = recipe(1, "А")
        val fresh = recipe(2, "Я")
        val p = WeekPlanner.propose(listOf(old, fresh), WeekPlanRequest(emptyDays = listOf(1), lastWeekRecipeIds = setOf(1L)))
        assertEquals(listOf(2L), ids(p))
        val better = recipe(3, "Покриено подобро", needs = listOf("а", "б"))
        val worse = recipe(4, "Слабо", needs = listOf("а", "б"), atHome = setOf("а"))
        val p2 = WeekPlanner.propose(listOf(better, worse), WeekPlanRequest(emptyDays = listOf(1), lastWeekRecipeIds = setOf(3L)))
        assertEquals("a 5-point lead outweighs the 2-point last-week penalty", listOf(3L), ids(p2))
    }

    // ---------- the time limit ----------

    @Test fun `the time limit rules out slow recipes but not recipes with no time given`() {
        val slow = recipe(1, "Бавно", minutes = 90)
        val quick = recipe(2, "Брзо", minutes = 25)
        val unknown = recipe(3, "Непознато", minutes = 0)
        val p = WeekPlanner.propose(listOf(slow, quick, unknown), WeekPlanRequest(emptyDays = listOf(1, 2, 3), maxMinutes = 30))
        assertEquals(setOf(2L, 3L), ids(p).toSet())
        assertEquals(listOf(UnfilledDay(3, UnfilledReason.NOTHING_FITS)), p.unfilled)
    }

    @Test fun `a recipe exactly at the time limit is allowed`() {
        val p = WeekPlanner.propose(listOf(recipe(1, "А", minutes = 30)), WeekPlanRequest(emptyDays = listOf(1), maxMinutes = 30))
        assertEquals(listOf(1L), ids(p))
    }

    // ---------- the Free and Guest limit ----------

    @Test fun `with a limit of three server recipes, the rest of the week goes to your own recipes`() {
        val server = (1L..5L).map { recipe(it, "Сервер$it", server = true) }
        val own = listOf(recipe(11, "Мое1"), recipe(12, "Мое2"))
        val p = WeekPlanner.propose(server + own, WeekPlanRequest(emptyDays = (1..5).toList(), maxServerRecipes = 3))
        assertEquals(5, p.meals.size)
        assertEquals("never more than three from the server", 3, p.meals.count { it.recipe.isServerRecipe })
        assertTrue(p.unfilled.isEmpty())
    }

    @Test fun `when the limit is reached and nothing of your own is left, the day is unfilled because of the limit`() {
        val server = (1L..5L).map { recipe(it, "Сервер$it", server = true) }
        val p = WeekPlanner.propose(server, WeekPlanRequest(emptyDays = (1..5).toList(), maxServerRecipes = 3))
        assertEquals(3, p.meals.size)
        assertEquals(listOf(UnfilledDay(4, UnfilledReason.LIMIT_REACHED), UnfilledDay(5, UnfilledReason.LIMIT_REACHED)), p.unfilled)
    }

    @Test fun `server recipes already in the plan count towards the limit`() {
        val planned = listOf(recipe(1, "П1", server = true), recipe(2, "П2", server = true))
        val more = (3L..6L).map { recipe(it, "Сервер$it", server = true) }
        val p = WeekPlanner.propose(more, WeekPlanRequest(emptyDays = listOf(3, 4, 5), maxServerRecipes = 3, alreadyPlanned = planned))
        assertEquals("only one more fits", 1, p.meals.size)
        assertEquals(listOf(4, 5), p.unfilled.map { it.day })
    }

    @Test fun `no limit means any number of server recipes`() {
        val server = (1L..6L).map { recipe(it, "Сервер$it", server = true) }
        val p = WeekPlanner.propose(server, WeekPlanRequest(emptyDays = (1..6).toList(), maxServerRecipes = null))
        assertEquals(6, p.meals.size)
    }

    // ---------- swapping a day ----------

    @Test fun `replace gives the next best recipe for that day, not one used on another day`() {
        val a = recipe(1, "А"); val b = recipe(2, "Б"); val c = recipe(3, "В"); val d = recipe(4, "Г")
        val candidates = listOf(a, b, c, d)
        val req = WeekPlanRequest(emptyDays = listOf(1, 2))
        val proposal = WeekPlanner.propose(candidates, req)
        assertEquals(listOf(1L, 2L), ids(proposal))
        val swap = WeekPlanner.replace(candidates, req, proposal, day = 1, skip = setOf(1L))
        assertEquals("not А (skipped) and not Б (used on day 2)", 3L, swap!!.recipe.recipeId)
        assertEquals(1, swap.day)
    }

    @Test fun `replace remembers what was already swapped away from, so repeated swaps walk down the list`() {
        val candidates = (1L..4L).map { recipe(it, "Р$it") }
        val req = WeekPlanRequest(emptyDays = listOf(1))
        val proposal = WeekPlanner.propose(candidates, req)
        var skip = setOf(proposal.meals.single().recipe.recipeId)
        val seen = mutableListOf(skip.single())
        repeat(3) {
            val next = WeekPlanner.replace(candidates, req, proposal, 1, skip)!!
            seen += next.recipe.recipeId
            skip = skip + next.recipe.recipeId
        }
        assertEquals("four different recipes in turn", 4, seen.toSet().size)
        assertNull("then nothing is left", WeekPlanner.replace(candidates, req, proposal, 1, skip))
    }

    @Test fun `replace respects the server limit, but swapping a server recipe frees its place`() {
        val s1 = recipe(1, "С1", server = true); val s2 = recipe(2, "С2", server = true)
        val s3 = recipe(3, "С3", server = true); val s4 = recipe(4, "С4", server = true)
        val req = WeekPlanRequest(emptyDays = listOf(1, 2, 3), maxServerRecipes = 3)
        val proposal = WeekPlanner.propose(listOf(s1, s2, s3, s4), req)
        assertEquals(listOf(1L, 2L, 3L), ids(proposal))
        val swap = WeekPlanner.replace(listOf(s1, s2, s3, s4), req, proposal, day = 2, skip = setOf(2L))
        assertEquals("the freed place can go to a fourth recipe", 4L, swap!!.recipe.recipeId)
        // but with day 2's place still counted for another recipe it could not
        val tight = WeekProposal(proposal.meals, emptyList())
        assertNotNull(WeekPlanner.replace(listOf(s1, s2, s3, s4), req, tight, 1, setOf(1L)))
    }

    @Test fun `replace returns nothing when no other recipe exists`() {
        val only = recipe(1, "А")
        val req = WeekPlanRequest(emptyDays = listOf(1))
        val proposal = WeekPlanner.propose(listOf(only), req)
        assertNull(WeekPlanner.replace(listOf(only), req, proposal, 1, setOf(1L)))
    }

    // ---------- same input, same answer ----------

    @Test fun `the same input always gives the same proposal`() {
        val recipes = (1L..8L).map { recipe(it, "Р$it", category = RecipeCategory.entries[(it % 3).toInt()]) }
        val req = WeekPlanRequest(emptyDays = (1..7).toList())
        val first = WeekPlanner.propose(recipes, req)
        val second = WeekPlanner.propose(recipes.reversed(), req)
        assertEquals(ids(first), ids(second))
        assertFalse(ids(first).isEmpty())
        assertNotEquals(0, first.meals.size)
    }
}

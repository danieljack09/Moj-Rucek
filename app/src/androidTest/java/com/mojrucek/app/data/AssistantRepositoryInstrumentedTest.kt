package com.mojrucek.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mojrucek.app.data.entity.IngredientCategory
import com.mojrucek.app.data.entity.Recipe
import com.mojrucek.app.data.entity.RecipeIngredient
import com.mojrucek.app.domain.assistant.AssistantRecipe
import com.mojrucek.app.domain.assistant.ProposedMeal
import com.mojrucek.app.domain.unit.MeasurementUnit
import com.mojrucek.app.repository.AssistantRepository
import com.mojrucek.app.repository.CurrentOwner
import com.mojrucek.app.repository.IngredientRepository
import com.mojrucek.app.repository.PlannerRepository
import com.mojrucek.app.repository.RecipeRepository
import com.mojrucek.app.repository.SettingsRepository
import com.mojrucek.app.repository.ShoppingListRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class AssistantRepositoryInstrumentedTest {

    private lateinit var db: AppDatabase
    private val ownerFlow = MutableStateFlow("uid-A")
    private val owner = CurrentOwner.following(ownerFlow)
    private lateinit var recipes: RecipeRepository
    private lateinit var ingredients: IngredientRepository
    private lateinit var planner: PlannerRepository
    private var today: LocalDate = LocalDate.of(2026, 12, 2)   // a Wednesday
    private lateinit var assistant: AssistantRepository

    @Before fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        recipes = RecipeRepository(db.recipeDao(), db.favoriteDao(), owner)
        ingredients = IngredientRepository(db.ingredientDao(), owner)
        val shopping = ShoppingListRepository(db.shoppingListDao(), ingredients, owner)
        planner = PlannerRepository(db.plannerDao(), recipes, ingredients, shopping, owner)
        assistant = AssistantRepository(recipes, ingredients, planner, SettingsRepository(db.appSettingsDao())) { today }
    }

    @After fun tearDown() { db.close() }

    private suspend fun ownRecipe(name: String, vararg lines: Pair<String, Double>, serverId: Long? = null): Long {
        val id = recipes.upsert(
            Recipe(name = name, prepTimeMinutes = 10, cookTimeMinutes = 20, serverId = serverId, isUserCreated = serverId == null),
            lines.mapIndexed { i, (n, q) ->
                RecipeIngredient(recipeId = 0, name = n, normalizedName = n.lowercase(), quantity = q, unit = MeasurementUnit.GRAM, sortOrder = i)
            }
        )
        return id
    }

    private suspend fun stock(name: String, qty: Double, expiresInDays: Long? = null) {
        ingredients.insert(name, IngredientCategory.DRUGO, qty, MeasurementUnit.GRAM, expiresInDays?.let { today.toEpochDay() + it }, null, null)
    }

    private fun meal(snapshotRecipes: List<AssistantRecipe>, id: Long, day: Int) =
        ProposedMeal(day, snapshotRecipes.first { it.recipeId == id })

    // ---------- reading ----------

    @Test fun midweek_theEmptyDaysAreTodayAndTheRest_notThePast() = runBlocking {
        val snap = assistant.snapshot()
        assertEquals(LocalDate.of(2026, 11, 30), snap.weekStart)
        assertEquals("Wednesday to Sunday", listOf(3, 4, 5, 6, 7), snap.emptyDays)
    }

    @Test fun onASunday_theComingWeekIsPlanned() = runBlocking {
        today = LocalDate.of(2026, 12, 6)   // Sunday
        val snap = assistant.snapshot()
        assertEquals(LocalDate.of(2026, 12, 7), snap.weekStart)
        assertEquals((1..7).toList(), snap.emptyDays)
    }

    @Test fun recipesAreMatchedAgainstThePantry_andServerOnesAreMarked() = runBlocking {
        stock("Ориз", 500.0)
        val mine = ownRecipe("Мое", "Ориз" to 200.0)
        val fromServer = ownRecipe("Од сервер", "Ориз" to 100.0, "Лук" to 10.0, serverId = 77)
        val snap = assistant.snapshot()
        val byId = snap.recipes.associateBy { it.recipeId }
        assertTrue(byId.getValue(mine).match.canCookNow)
        assertFalse(byId.getValue(mine).isServerRecipe)
        assertTrue(byId.getValue(fromServer).isServerRecipe)
        assertFalse(byId.getValue(fromServer).match.canCookNow)
        assertEquals(1, snap.pantry.size)
    }

    @Test fun plannedDaysAreNotEmpty_andLastWeeksRecipesAreRemembered() = runBlocking {
        val a = ownRecipe("А", "Ориз" to 1.0)
        val b = ownRecipe("Б", "Ориз" to 1.0)
        val thisWeek = planner.getOrCreatePlan(LocalDate.of(2026, 11, 30), 3)
        planner.setMeal(thisWeek.weeklyPlan.id, 4, a)
        val lastWeek = planner.getOrCreatePlan(LocalDate.of(2026, 11, 23), 3)
        planner.setMeal(lastWeek.weeklyPlan.id, 2, b)

        val snap = assistant.snapshot()
        assertEquals(listOf(3, 5, 6, 7), snap.emptyDays)
        assertEquals(listOf(a), snap.alreadyPlanned.map { it.recipeId })
        assertEquals(setOf(b), snap.lastWeekRecipeIds)
    }

    // ---------- writing ----------

    @Test fun acceptingWritesTheMealsIntoThePlan() = runBlocking {
        val a = ownRecipe("А", "Ориз" to 1.0)
        val b = ownRecipe("Б", "Ориз" to 1.0)
        val snap = assistant.snapshot()
        val saved = assistant.saveMeals(snap.weekStart, listOf(meal(snap.recipes, a, 3), meal(snap.recipes, b, 5)))
        assertEquals(2, saved)

        val plan = planner.getPlanForWeek(snap.weekStart)!!
        assertEquals(mapOf(3 to a, 5 to b), plan.meals.filter { it.recipeId != null }.associate { it.dayOfWeek to it.recipeId!! })
        assertEquals("the next snapshot sees them as taken", listOf(4, 6, 7), assistant.snapshot().emptyDays)
    }

    @Test fun aDayThatGotAMealInTheMeantimeIsNotOverwritten() = runBlocking {
        val a = ownRecipe("А", "Ориз" to 1.0)
        val b = ownRecipe("Б", "Ориз" to 1.0)
        val snap = assistant.snapshot()
        val plan = planner.getOrCreatePlan(snap.weekStart, 3)
        planner.setMeal(plan.weeklyPlan.id, 3, b)          // the user planned Wednesday while the proposal was open

        val saved = assistant.saveMeals(snap.weekStart, listOf(meal(snap.recipes, a, 3), meal(snap.recipes, a, 4)))
        assertEquals("only Thursday was free", 1, saved)
        val meals = planner.getPlanForWeek(snap.weekStart)!!.meals.associate { it.dayOfWeek to it.recipeId }
        assertEquals(b, meals[3])
        assertEquals(a, meals[4])
    }

    @Test fun savingNothingTouchesNothing() = runBlocking {
        val snap = assistant.snapshot()
        assertEquals(0, assistant.saveMeals(snap.weekStart, emptyList()))
        assertEquals(null, planner.getPlanForWeek(snap.weekStart))
    }

    // ---------- accounts stay apart ----------

    @Test fun anotherAccountSeesNeitherThePantryNorThePlanOfThisOne() = runBlocking {
        stock("Ориз", 500.0)
        val mine = ownRecipe("Мое", "Ориз" to 200.0)
        val snapA = assistant.snapshot()
        assistant.saveMeals(snapA.weekStart, listOf(meal(snapA.recipes, mine, 3)))

        ownerFlow.value = "uid-B"
        val snapB = assistant.snapshot()
        assertTrue("no pantry", snapB.pantry.isEmpty())
        assertTrue("none of A's own recipes", snapB.recipes.none { it.recipeId == mine })
        assertEquals("every day is free for B", listOf(3, 4, 5, 6, 7), snapB.emptyDays)
        assertTrue(snapB.alreadyPlanned.isEmpty())
    }
}

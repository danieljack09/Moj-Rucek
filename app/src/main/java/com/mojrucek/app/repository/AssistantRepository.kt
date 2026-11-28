package com.mojrucek.app.repository

import com.mojrucek.app.data.entity.Ingredient
import com.mojrucek.app.data.relation.RecipeWithIngredients
import com.mojrucek.app.domain.assistant.AssistantRecipe
import com.mojrucek.app.domain.assistant.ProposedMeal
import com.mojrucek.app.domain.model.IngredientLine
import com.mojrucek.app.domain.usecase.RecipeMatchingUseCase
import com.mojrucek.app.domain.usecase.WeekCalculator
import kotlinx.coroutines.flow.first
import java.time.LocalDate

/** Everything the assistant needs to answer, read once from the signed-in account's own data. */
data class AssistantSnapshot(
    val today: LocalDate,
    /** The Monday of the week the assistant plans: this week, or the coming one on a Sunday (like the Planner). */
    val weekStart: LocalDate,
    val recipes: List<AssistantRecipe>,
    val recipesById: Map<Long, RecipeWithIngredients>,
    val pantry: List<Ingredient>,
    /** Days (1 = Monday ... 7 = Sunday) of [weekStart] that have no meal and are not in the past. */
    val emptyDays: List<Int>,
    val alreadyPlanned: List<AssistantRecipe>,
    val lastWeekRecipeIds: Set<Long>
)

/** Reads the data the assistant works from, and writes the plan the user accepts. Holds no rules of its own. */
class AssistantRepository(
    private val recipeRepository: RecipeRepository,
    private val ingredientRepository: IngredientRepository,
    private val plannerRepository: PlannerRepository,
    private val settingsRepository: SettingsRepository,
    private val clock: () -> LocalDate = { WeekCalculator.today() }
) {

    suspend fun snapshot(): AssistantSnapshot {
        val today = clock()
        val servings = settingsRepository.getOnce().defaultHouseholdServings
        val recipes = recipeRepository.getAllWithIngredientsOnce()
        val pantry = ingredientRepository.observeAll().first()
        val pantryLines = pantry.map { IngredientLine(it.name, it.normalizedName, it.quantity, it.unit) }

        val assistantRecipes = recipes.map { r ->
            AssistantRecipe(
                match = RecipeMatchingUseCase.match(
                    r.recipe.id, r.recipe.name, recipeRepository.scaledIngredients(r, servings), pantryLines, r.recipe.isFavorite
                ),
                totalTimeMinutes = r.recipe.totalTimeMinutes,
                category = r.recipe.category,
                isServerRecipe = r.recipe.serverId != null
            )
        }
        val byRecipeId = assistantRecipes.associateBy { it.recipeId }

        val weekStart = if (WeekCalculator.isSunday(today)) WeekCalculator.nextWeekMonday(today) else WeekCalculator.mondayOf(today)
        val plannedByDay = plannerRepository.getPlanForWeek(weekStart)?.meals
            ?.filter { it.recipeId != null }?.associate { it.dayOfWeek to it.recipeId!! } ?: emptyMap()
        val dates = WeekCalculator.datesOfWeek(weekStart)
        val emptyDays = (1..7).filter { day -> day !in plannedByDay && !dates[day - 1].isBefore(today) }
        val lastWeek = plannerRepository.getPlanForWeek(weekStart.minusWeeks(1))?.meals?.mapNotNull { it.recipeId }?.toSet() ?: emptySet()

        return AssistantSnapshot(
            today = today,
            weekStart = weekStart,
            recipes = assistantRecipes,
            recipesById = recipes.associateBy { it.recipe.id },
            pantry = pantry,
            emptyDays = emptyDays,
            alreadyPlanned = plannedByDay.values.mapNotNull { byRecipeId[it] },
            lastWeekRecipeIds = lastWeek
        )
    }

    /**
     * Writes the accepted meals into the plan of [weekStart]. A day that got a meal in the meantime is left alone.
     * Returns how many days were filled.
     */
    suspend fun saveMeals(weekStart: LocalDate, meals: List<ProposedMeal>): Int {
        if (meals.isEmpty()) return 0
        val servings = settingsRepository.getOnce().defaultHouseholdServings
        val plan = plannerRepository.getOrCreatePlan(weekStart, servings)
        val taken = plan.meals.filter { it.recipeId != null }.map { it.dayOfWeek }.toSet()
        var saved = 0
        for (meal in meals) {
            if (meal.day in taken) continue
            plannerRepository.setMeal(plan.weeklyPlan.id, meal.day, meal.recipe.recipeId)
            saved++
        }
        return saved
    }
}

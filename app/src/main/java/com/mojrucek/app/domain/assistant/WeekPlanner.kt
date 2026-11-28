package com.mojrucek.app.domain.assistant

/**
 * What the week planner is asked to do. Days are numbered like the planner: 1 = Monday ... 7 = Sunday.
 *
 * @property emptyDays the days to fill (any order, duplicates ignored); days that already have a meal are not listed.
 * @property maxMinutes only recipes taking at most this long; a recipe with no time given is not ruled out. Null = no limit.
 * @property maxServerRecipes the most different recipes from the server the week may use (Free and Guest: 3). Null = no limit.
 * @property alreadyPlanned the meals already in the plan: they count for variety and for the server limit and are not picked again.
 * @property lastWeekRecipeIds recipes cooked last week, which are slightly less welcome again.
 * @property expiringNames normalised names of pantry items that expire soon, which recipes like to use up.
 */
data class WeekPlanRequest(
    val emptyDays: List<Int>,
    val maxMinutes: Int? = null,
    val maxServerRecipes: Int? = null,
    val alreadyPlanned: List<AssistantRecipe> = emptyList(),
    val lastWeekRecipeIds: Set<Long> = emptySet(),
    val expiringNames: Set<String> = emptySet()
)

enum class UnfilledReason {
    /** No recipe suits this day (nothing left, or the time limit rules everything out). */
    NOTHING_FITS,

    /** There are suitable recipes, but they would go over the number of server recipes the plan allows. */
    LIMIT_REACHED
}

data class ProposedMeal(val day: Int, val recipe: AssistantRecipe)
data class UnfilledDay(val day: Int, val reason: UnfilledReason)
data class WeekProposal(val meals: List<ProposedMeal>, val unfilled: List<UnfilledDay>)

/**
 * "Plan my week": fills the empty days one by one with the best recipe left. Nothing here saves anything; the screen shows the
 * proposal and only writes it to the planner when the user accepts. The same input always gives the same answer.
 */
object WeekPlanner {

    // Points: pantry coverage is worth up to 10; the rest tilts the choice.
    private const val FAVORITE_BONUS = 2.0
    private const val EXPIRING_BONUS_EACH = 2.0
    private const val SAME_CATEGORY_PENALTY_EACH = 3.0
    private const val LAST_WEEK_PENALTY = 2.0

    fun propose(candidates: List<AssistantRecipe>, request: WeekPlanRequest): WeekProposal {
        val meals = mutableListOf<ProposedMeal>()
        val unfilled = mutableListOf<UnfilledDay>()
        for (day in request.emptyDays.distinct().sorted()) {
            when (val pick = best(candidates, request, request.alreadyPlanned + meals.map { it.recipe }, emptySet())) {
                is Pick.Found -> meals += ProposedMeal(day, pick.recipe)
                is Pick.None -> unfilled += UnfilledDay(day, pick.reason)
            }
        }
        return WeekProposal(meals, unfilled)
    }

    /**
     * Another recipe for [day]: the best one that is not used elsewhere in the proposal and not in [skip] (the ones the user
     * has already swapped away from, including the one now shown). Null when there is nothing else.
     */
    fun replace(
        candidates: List<AssistantRecipe>,
        request: WeekPlanRequest,
        proposal: WeekProposal,
        day: Int,
        skip: Set<Long>
    ): ProposedMeal? {
        val others = proposal.meals.filter { it.day != day }.map { it.recipe }
        return (best(candidates, request, request.alreadyPlanned + others, skip) as? Pick.Found)?.let { ProposedMeal(day, it.recipe) }
    }

    private sealed interface Pick {
        data class Found(val recipe: AssistantRecipe) : Pick
        data class None(val reason: UnfilledReason) : Pick
    }

    private fun best(candidates: List<AssistantRecipe>, request: WeekPlanRequest, used: List<AssistantRecipe>, skip: Set<Long>): Pick {
        val usedIds = used.map { it.recipeId }.toSet()
        val fitting = candidates.filter { r ->
            r.match.totalIngredients > 0 &&
                r.recipeId !in usedIds && r.recipeId !in skip &&
                (request.maxMinutes == null || r.totalTimeMinutes <= 0 || r.totalTimeMinutes <= request.maxMinutes)
        }
        if (fitting.isEmpty()) return Pick.None(UnfilledReason.NOTHING_FITS)

        val serverIdsUsed = used.filter { it.isServerRecipe }.map { it.recipeId }.toSet()
        val allowed = fitting.filter { r ->
            !r.isServerRecipe || request.maxServerRecipes == null ||
                r.recipeId in serverIdsUsed || serverIdsUsed.size < request.maxServerRecipes
        }
        if (allowed.isEmpty()) return Pick.None(UnfilledReason.LIMIT_REACHED)

        val winner = allowed.sortedWith(
            compareByDescending<AssistantRecipe> { score(it, used, request) }
                .thenBy { it.name.lowercase() }
                .thenBy { it.recipeId }
        ).first()
        return Pick.Found(winner)
    }

    private fun score(recipe: AssistantRecipe, used: List<AssistantRecipe>, request: WeekPlanRequest): Double {
        var points = recipe.match.coveragePercent / 10.0
        if (recipe.match.isFavorite) points += FAVORITE_BONUS
        points += EXPIRING_BONUS_EACH * recipe.match.matches.count { it.normalizedName in request.expiringNames }
        recipe.category?.let { c -> points -= SAME_CATEGORY_PENALTY_EACH * used.count { it.category == c } }
        if (recipe.recipeId in request.lastWeekRecipeIds) points -= LAST_WEEK_PENALTY
        return points
    }
}

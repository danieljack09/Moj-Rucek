package com.mojrucek.app.domain.assistant

import com.mojrucek.app.data.entity.Ingredient
import com.mojrucek.app.data.entity.RecipeCategory
import com.mojrucek.app.domain.model.MatchStatus
import com.mojrucek.app.domain.model.RecipeMatchResult
import java.time.LocalDate

/** A recipe as the assistant sees it: how well the pantry covers it, how long it takes and what kind of dish it is. */
data class AssistantRecipe(
    val match: RecipeMatchResult,
    val totalTimeMinutes: Int,
    val category: RecipeCategory? = null,
    /** From the server catalog (counts towards the Free and Guest limit of server recipes) rather than the user's own. */
    val isServerRecipe: Boolean = false
) {
    val recipeId: Long get() = match.recipeId
    val name: String get() = match.recipeName

    /** Ingredients that really have an amount and are at home ("to taste" lines are always fine and say nothing about the pantry). */
    val realCovered: Int get() = match.matches.count { it.requiredQuantity > 0.0 && it.status == MatchStatus.AVAILABLE }
}

/** "What can I cook now?": recipes the pantry covers, the ones that can be cooked right away first. */
object CookNowRanker {
    const val DEFAULT_LIMIT = 10

    /**
     * Order: can be cooked now, then fewest missing ingredients, then favourites, then the shorter time (a recipe with no
     * time given comes after those with one), then the name. A recipe with nothing at all in common with the pantry is left out.
     */
    fun rank(recipes: List<AssistantRecipe>, limit: Int = DEFAULT_LIMIT): List<AssistantRecipe> =
        recipes
            .filter { it.match.totalIngredients > 0 && (it.match.canCookNow || it.realCovered > 0) }
            .sortedWith(
                compareByDescending<AssistantRecipe> { it.match.canCookNow }
                    .thenBy { it.match.missing.size }
                    .thenByDescending { it.match.isFavorite }
                    .thenBy { if (it.totalTimeMinutes > 0) it.totalTimeMinutes else Int.MAX_VALUE }
                    .thenBy { it.name.lowercase() }
            )
            .take(limit)
}

/** A pantry item that expires soon; [daysLeft] is 0 today, 1 tomorrow, negative when it is already past its date. */
data class ExpiringIngredient(val name: String, val normalizedName: String, val daysLeft: Long)

data class ExpiringSuggestion(val recipe: AssistantRecipe, val uses: List<ExpiringIngredient>)

/** "What should I use before it goes bad?" */
object ExpiringAdvice {
    const val DEFAULT_WITHIN_DAYS = 3L

    /** Items with something left whose date is within [withinDays] days (or already past), soonest first. */
    fun expiring(pantry: List<Ingredient>, today: LocalDate, withinDays: Long = DEFAULT_WITHIN_DAYS): List<ExpiringIngredient> =
        pantry
            .filter { it.quantity > 0.0 && it.expirationDateEpochDay != null }
            .map { ExpiringIngredient(it.name, it.normalizedName, it.expirationDateEpochDay!! - today.toEpochDay()) }
            .filter { it.daysLeft <= withinDays }
            .sortedWith(compareBy<ExpiringIngredient> { it.daysLeft }.thenBy { it.name.lowercase() })

    /**
     * Recipes that use at least one expiring item. Order: the most expiring items used, then the one that expires soonest,
     * then the best pantry coverage, then the name.
     */
    fun suggest(
        recipes: List<AssistantRecipe>,
        expiring: List<ExpiringIngredient>,
        limit: Int = CookNowRanker.DEFAULT_LIMIT
    ): List<ExpiringSuggestion> {
        if (expiring.isEmpty()) return emptyList()
        return recipes
            .mapNotNull { recipe ->
                val names = recipe.match.matches.map { it.normalizedName }.toSet()
                val uses = expiring.filter { it.normalizedName in names }
                if (uses.isEmpty()) null else ExpiringSuggestion(recipe, uses)
            }
            .sortedWith(
                compareByDescending<ExpiringSuggestion> { it.uses.size }
                    .thenBy { s -> s.uses.minOf { it.daysLeft } }
                    .thenByDescending { it.recipe.match.coveredIngredients }
                    .thenBy { it.recipe.name.lowercase() }
            )
            .take(limit)
    }
}

/** One of the four options on the assistant's first screen: a short title and a one-sentence description. */
data class AssistantMenuItem(val title: String, val description: String)

/** The Macedonian wording of the assistant's answers. */
object AssistantTexts {
    val MENU_COOK_NOW = AssistantMenuItem("Што да готвам денес?", "Пронајди рецепти според намирниците што ги имаш дома.")
    val MENU_EXPIRING = AssistantMenuItem(
        "Искористи ги намирниците", "Пронајди намирници на кои наскоро им истекува рокот и искористи ги навреме."
    )
    val MENU_WEEK_PLAN = AssistantMenuItem("Неделен план", "Испланирај ги ручеците за целата недела на едно место.")
    val MENU_SUBSTITUTE = AssistantMenuItem("Замена за намирница", "Немаш некоја намирница? Пронајди соодветна замена за рецептот.")


    fun expiryLabel(daysLeft: Long): String = when {
        daysLeft == 0L -> "истекува денес"
        daysLeft == 1L -> "истекува утре"
        daysLeft > 1L -> "истекува за $daysLeft дена"
        daysLeft == -1L -> "истече вчера"
        else -> "истече пред ${-daysLeft} дена"
    }

    fun coverageLabel(match: RecipeMatchResult): String = "Покриени ${match.coveredIngredients}/${match.totalIngredients}"

    /** "Недостига: кромид, лук и уште 2" (at most three names). */
    fun missingLabel(match: RecipeMatchResult): String? {
        val names = match.missing.map { it.name }
        if (names.isEmpty()) return null
        val shown = names.take(3).joinToString(", ")
        val more = names.size - 3
        return if (more > 0) "Недостига: $shown и уште $more" else "Недостига: $shown"
    }

    const val NOTHING_TO_COOK = "Со тоа што го имаш дома, засега не наоѓам рецепт. Додај состојки во шпајзот."
    const val NOTHING_EXPIRING = "Ништо не истекува наскоро."
    const val EXPIRING_NO_RECIPE = "Имаш состојки што наскоро истекуваат, но немам рецепт што ги користи."
}

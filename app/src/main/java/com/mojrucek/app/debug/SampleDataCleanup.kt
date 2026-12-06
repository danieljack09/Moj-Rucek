package com.mojrucek.app.debug

import com.mojrucek.app.repository.IngredientRepository
import com.mojrucek.app.repository.RecipeRepository

/**
 * Debug builds used to add three sample recipes and some pantry items for testing. They are not added any more; this removes the ones that
 * earlier builds left behind. Only exact names of that old sample set, and only recipes the account made itself, so nothing else is touched.
 */
object SampleDataCleanup {
    val recipeNames = setOf("Тавче гравче", "Мусака", "Пилешко со ориз")
    val pantryNames = setOf(
        "Пилешки гради", "Ориз", "Морков", "Кромид", "Грашок (замрзнат)", "Зејтин", "Сол", "Слатка пиперка (мелена)"
    )

    /** Removes the leftovers for the signed-in account. Returns how many recipes and pantry items were removed. */
    suspend fun run(recipes: RecipeRepository, ingredients: IngredientRepository): Pair<Int, Int> {
        var removedRecipes = 0
        for (item in recipes.getAllWithIngredientsOnce()) {
            if (item.recipe.isUserCreated && item.recipe.name in recipeNames) {
                recipes.delete(item.recipe)
                removedRecipes++
            }
        }
        var removedItems = 0
        for (item in ingredients.getAllOnce()) {
            if (item.name in pantryNames) {
                ingredients.delete(item)
                removedItems++
            }
        }
        return removedRecipes to removedItems
    }
}

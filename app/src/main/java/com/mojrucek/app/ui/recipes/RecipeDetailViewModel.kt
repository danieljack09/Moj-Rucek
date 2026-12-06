package com.mojrucek.app.ui.recipes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mojrucek.app.data.entity.IngredientCategory
import com.mojrucek.app.data.relation.RecipeWithIngredients
import com.mojrucek.app.domain.model.IngredientLine
import com.mojrucek.app.domain.model.RecipeMatchResult
import com.mojrucek.app.domain.unit.UnitConverter
import com.mojrucek.app.repository.FavoriteCountRepository
import com.mojrucek.app.repository.IngredientRepository
import com.mojrucek.app.repository.RecipeRepository
import com.mojrucek.app.repository.ShoppingListRepository
import com.mojrucek.app.repository.UnlockedDetailsRepository
import com.mojrucek.app.domain.limits.RecipeAccess
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class RecipeDetailUiState(
    val isLoading: Boolean = true,
    val recipe: RecipeWithIngredients? = null,
    val desiredServings: Int = 1,
    val match: RecipeMatchResult? = null,
    val lastAddedToShoppingList: Boolean = false,
    val lastCooked: Boolean = false,
    val notFound: Boolean = false,
    /** What may be shown of description, steps and notes: own recipe, unlocked by the server, or locked. */
    val access: RecipeAccess = RecipeAccess.Locked
)

@OptIn(ExperimentalCoroutinesApi::class)
class RecipeDetailViewModel(
    private val recipeId: Long,
    private val recipeRepository: RecipeRepository,
    private val ingredientRepository: IngredientRepository,
    private val shoppingListRepository: ShoppingListRepository,
    private val unlockedDetailsRepository: UnlockedDetailsRepository,
    private val favoriteCountRepository: FavoriteCountRepository
) : ViewModel() {

    private val desiredServings = MutableStateFlow<Int?>(null)
    private val oneShotFlags = MutableStateFlow(false to false)

    val uiState: StateFlow<RecipeDetailUiState> = combine(
        recipeRepository.observeWithIngredients(recipeId),
        ingredientRepository.observeAll(),
        desiredServings,
        oneShotFlags,
        unlockedDetailsRepository.observeUnlocked()
    ) { recipe, inventory, desired, flags, unlocked ->
        if (recipe == null) {
            RecipeDetailUiState(isLoading = false, notFound = true)
        } else {
            val servings = desired ?: recipe.recipe.servings
            val required = recipeRepository.scaledIngredients(recipe, servings)
            val inventoryLines = inventory.map { IngredientLine(it.name, it.normalizedName, it.quantity, it.unit) }
            val match = com.mojrucek.app.domain.usecase.RecipeMatchingUseCase.match(
                recipeId = recipe.recipe.id,
                recipeName = recipe.recipe.name,
                required = required,
                available = inventoryLines,
                isFavorite = recipe.recipe.isFavorite
            )
            RecipeDetailUiState(
                isLoading = false,
                recipe = recipe,
                desiredServings = servings,
                match = match,
                lastAddedToShoppingList = flags.first,
                lastCooked = flags.second,
                access = when {
                    recipe.recipe.isUserCreated || recipe.recipe.serverId == null -> RecipeAccess.Own
                    else -> unlocked[recipe.recipe.serverId] ?: RecipeAccess.Locked
                }
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RecipeDetailUiState())

    /**
     * How many people have this recipe in favourites, as the server last said. Null means no number to show:
     * the user's own recipe (it exists on this phone alone), or the phone has not been told yet.
     */
    val favoriteCount: StateFlow<Int?> = recipeRepository.observeWithIngredients(recipeId)
        .map { it?.recipe?.serverId }
        .distinctUntilChanged()
        .flatMapLatest { serverId -> if (serverId == null) flowOf(null) else favoriteCountRepository.observeCount(serverId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun setDesiredServings(servings: Int) {
        desiredServings.value = servings.coerceAtLeast(1)
    }

    fun toggleFavorite() {
        val current = uiState.value.recipe ?: return
        viewModelScope.launch {
            recipeRepository.setFavorite(current.recipe.id, !current.recipe.isFavorite)
            // The heart fills in at once from the local change; the number next to it would otherwise stay at the
            // old value until the next start, which reads as a bug. Sending the set again is cheap and idempotent.
            if (current.recipe.serverId != null) favoriteCountRepository.refresh()
        }
    }

    fun addMissingToShoppingList() {
        val match = uiState.value.match ?: return
        viewModelScope.launch {
            shoppingListRepository.addMissingFromRecipe(recipeId, match.matches, IngredientCategory.DRUGO)
            oneShotFlags.value = true to oneShotFlags.value.second
        }
    }

    fun clearAddedFlag() { oneShotFlags.value = false to oneShotFlags.value.second }

    /** Deducts the scaled ingredient quantities from inventory for whichever ingredients are tracked there. */
    fun confirmCooked() {
        val state = uiState.value
        val recipe = state.recipe ?: return
        viewModelScope.launch {
            val required = recipeRepository.scaledIngredients(recipe, state.desiredServings)
            val inventory = ingredientRepository.getAllOnce()
            val byName = inventory.associateBy { it.normalizedName }
            required.forEach { line ->
                val ingredient = byName[line.normalizedName] ?: return@forEach
                if (!UnitConverter.areCompatible(ingredient.unit, line.unit)) return@forEach
                val usedInIngredientUnit = UnitConverter.convert(line.quantity, line.unit, ingredient.unit) ?: return@forEach
                ingredientRepository.adjustQuantity(ingredient, -usedInIngredientUnit)
            }
            oneShotFlags.value = oneShotFlags.value.first to true
        }
    }

    fun clearCookedFlag() { oneShotFlags.value = oneShotFlags.value.first to false }

    fun duplicate(onDone: (Long) -> Unit) {
        val recipe = uiState.value.recipe ?: return
        viewModelScope.launch { onDone(recipeRepository.duplicate(recipe)) }
    }

    fun delete(onDone: () -> Unit) {
        val recipe = uiState.value.recipe ?: return
        viewModelScope.launch {
            recipeRepository.delete(recipe.recipe)
            onDone()
        }
    }
}

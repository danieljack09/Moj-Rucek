package com.mojrucek.app.ui.assistant

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mojrucek.app.domain.assistant.AssistantRecipe
import com.mojrucek.app.domain.assistant.AssistantTexts
import com.mojrucek.app.domain.assistant.CookNowRanker
import com.mojrucek.app.domain.assistant.ExpiringAdvice
import com.mojrucek.app.domain.assistant.ExpiringIngredient
import com.mojrucek.app.domain.assistant.ProposedMeal
import com.mojrucek.app.domain.assistant.RankedOption
import com.mojrucek.app.domain.assistant.SubstitutionEntry
import com.mojrucek.app.domain.assistant.Substitutions
import com.mojrucek.app.domain.assistant.UnfilledDay
import com.mojrucek.app.domain.assistant.UnfilledReason
import com.mojrucek.app.domain.assistant.WeekPlanRequest
import com.mojrucek.app.domain.assistant.WeekPlanner
import com.mojrucek.app.domain.assistant.WeekProposal
import com.mojrucek.app.repository.AssistantRepository
import com.mojrucek.app.repository.AssistantSnapshot
import com.mojrucek.app.session.ListPermission
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A recipe in an answer, with the extra line that explains why it was suggested. */
data class AssistantRecipeRow(
    val recipeId: Long,
    val name: String,
    val imageUri: String?,
    val category: com.mojrucek.app.data.entity.RecipeCategory?,
    val subtitle: String,
    val detail: String?
)

data class WeekDayRow(val day: Int, val recipe: AssistantRecipeRow?, val reason: String?)

sealed interface AssistantStage {
    data object Menu : AssistantStage
    data object Loading : AssistantStage
    data class CookNow(val rows: List<AssistantRecipeRow>) : AssistantStage
    data class Expiring(val rows: List<AssistantRecipeRow>, val anyExpiring: Boolean) : AssistantStage

    /** Asks only for the time limit; [daysToFill] is how many days of the week are still empty. */
    data class WeekAsk(val daysToFill: Int) : AssistantStage
    data class Week(val rows: List<WeekDayRow>, val canAccept: Boolean, val limitNote: String?) : AssistantStage
    data class WeekSaved(val saved: Int) : AssistantStage
    data class SubstitutePick(val query: String, val results: List<SubstitutionEntry>) : AssistantStage
    data class SubstituteAnswer(val entry: SubstitutionEntry, val options: List<RankedOption>) : AssistantStage
}

data class AssistantUiState(val stage: AssistantStage = AssistantStage.Menu, val message: String? = null)

class AssistantViewModel(
    private val repository: AssistantRepository,
    private val listPermission: ListPermission,
    private val currentUid: () -> String?
) : ViewModel() {

    private val _state = MutableStateFlow(AssistantUiState())
    val state: StateFlow<AssistantUiState> = _state.asStateFlow()

    // The week proposal being worked on.
    private var snapshot: AssistantSnapshot? = null
    private var request: WeekPlanRequest? = null
    private var proposal: WeekProposal? = null
    private val swappedAway = mutableMapOf<Int, MutableSet<Long>>()

    private fun show(stage: AssistantStage, message: String? = null) { _state.value = AssistantUiState(stage, message) }

    fun toMenu() { show(AssistantStage.Menu) }
    fun dismissMessage() { _state.update { it.copy(message = null) } }

    /** Back: from an answer to the menu, from the second step of a flow to its first. True when it was handled here. */
    fun back(): Boolean = when (_state.value.stage) {
        AssistantStage.Menu -> false
        is AssistantStage.SubstituteAnswer -> { showSubstitutePick(""); true }
        else -> { toMenu(); true }
    }

    // ---------- 1. what can I cook now ----------

    fun askCookNow() = load { snap ->
        val ranked = CookNowRanker.rank(snap.recipes)
        AssistantStage.CookNow(ranked.map { row(snap, it, AssistantTexts.coverageLabel(it.match), AssistantTexts.missingLabel(it.match)) })
    }

    // ---------- 2. what to use before it goes bad ----------

    fun askExpiring() = load { snap ->
        val expiring = ExpiringAdvice.expiring(snap.pantry, snap.today)
        val suggestions = ExpiringAdvice.suggest(snap.recipes, expiring)
        AssistantStage.Expiring(
            rows = suggestions.map { s ->
                row(snap, s.recipe, s.uses.joinToString(", ") { "${it.name} (${AssistantTexts.expiryLabel(it.daysLeft)})" }, AssistantTexts.coverageLabel(s.recipe.match))
            },
            anyExpiring = expiring.isNotEmpty()
        )
    }

    // ---------- 3. plan my week ----------

    fun askWeek() = load { snap ->
        snapshot = snap
        AssistantStage.WeekAsk(snap.emptyDays.size)
    }

    /** [maxMinutes] null = no time limit. */
    fun planWeek(maxMinutes: Int?) {
        val snap = snapshot ?: return
        val maxServer = maxServerRecipes()
        val req = WeekPlanRequest(
            emptyDays = snap.emptyDays,
            maxMinutes = maxMinutes,
            maxServerRecipes = maxServer,
            alreadyPlanned = snap.alreadyPlanned,
            lastWeekRecipeIds = snap.lastWeekRecipeIds,
            expiringNames = ExpiringAdvice.expiring(snap.pantry, snap.today).map(ExpiringIngredient::normalizedName).toSet()
        )
        request = req
        swappedAway.clear()
        proposal = WeekPlanner.propose(snap.recipes, req)
        publishWeek(maxServer)
    }

    fun swapDay(day: Int) {
        val snap = snapshot ?: return
        val req = request ?: return
        val current = proposal ?: return
        val shown = current.meals.firstOrNull { it.day == day } ?: return
        val skip = swappedAway.getOrPut(day) { mutableSetOf() }.also { it += shown.recipe.recipeId }
        val next = WeekPlanner.replace(snap.recipes, req, current, day, skip)
        if (next == null) {
            _state.update { it.copy(message = "Нема друг рецепт за овој ден.") }
            return
        }
        proposal = current.copy(meals = current.meals.map { if (it.day == day) next else it })
        publishWeek(req.maxServerRecipes)
    }

    fun acceptWeek() {
        val snap = snapshot ?: return
        val meals = proposal?.meals ?: return
        viewModelScope.launch {
            val saved = repository.saveMeals(snap.weekStart, meals)
            show(AssistantStage.WeekSaved(saved))
        }
    }

    private fun publishWeek(maxServer: Int?) {
        val snap = snapshot ?: return
        val p = proposal ?: return
        val rows = (p.meals.map { it.day to row(snap, it.recipe, timeText(it.recipe), null) } +
            p.unfilled.map { it.day to null }).sortedBy { it.first }
        val unfilledByDay = p.unfilled.associateBy { it.day }
        val limitNote = if (p.unfilled.any { it.reason == UnfilledReason.LIMIT_REACHED } && maxServer != null) {
            "Со бесплатниот план можеш да планираш најмногу $maxServer рецепти од серверот. Останатите денови ги пополни со свои рецепти."
        } else null
        show(
            AssistantStage.Week(
                rows = rows.map { (day, recipeRow) -> WeekDayRow(day, recipeRow, unfilledByDay[day]?.let(::reasonText)) },
                canAccept = p.meals.isNotEmpty(),
                limitNote = limitNote
            )
        )
    }

    private fun reasonText(u: UnfilledDay) = when (u.reason) {
        UnfilledReason.NOTHING_FITS -> "Нема рецепт што одговара."
        UnfilledReason.LIMIT_REACHED -> "Достигнат е лимитот на рецепти од серверот."
    }

    /** Free and Guest: three different recipes from the server. A paid account has no limit. */
    private fun maxServerRecipes(): Int? {
        val plan = currentUid()?.let { listPermission.remembered(it)?.plan }
        return if (plan.equals("PAID", ignoreCase = true)) null else FREE_SERVER_RECIPES
    }

    // ---------- 4. what can replace ... ----------

    fun askSubstitute() = showSubstitutePick("")

    fun showSubstitutePick(query: String) {
        show(AssistantStage.SubstitutePick(query, Substitutions.search(query)))
    }

    fun pickSubstitute(entry: SubstitutionEntry) {
        viewModelScope.launch {
            val pantry = repository.snapshot().pantry.map { it.name }
            show(AssistantStage.SubstituteAnswer(entry, Substitutions.rank(entry, pantry)))
        }
    }

    // ---------- helpers ----------

    private fun load(build: (AssistantSnapshot) -> AssistantStage) {
        show(AssistantStage.Loading)
        viewModelScope.launch { show(build(repository.snapshot())) }
    }

    private fun row(snap: AssistantSnapshot, r: AssistantRecipe, subtitle: String, detail: String?): AssistantRecipeRow {
        val full = snap.recipesById[r.recipeId]?.recipe
        return AssistantRecipeRow(r.recipeId, r.name, full?.imageUri, r.category, subtitle, detail)
    }

    private fun timeText(r: AssistantRecipe): String =
        if (r.totalTimeMinutes > 0) "${r.totalTimeMinutes} мин · ${AssistantTexts.coverageLabel(r.match)}" else AssistantTexts.coverageLabel(r.match)

    companion object {
        const val FREE_SERVER_RECIPES = 3
    }
}

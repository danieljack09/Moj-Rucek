package com.mojrucek.app.ui.recipes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mojrucek.app.data.entity.RecipeCategory
import com.mojrucek.app.domain.suggest.IngredientNameSuggestions
import com.mojrucek.app.domain.suggest.SuggestionDraft
import com.mojrucek.app.domain.suggest.SuggestionLine
import com.mojrucek.app.domain.suggest.SuggestionTexts
import com.mojrucek.app.session.SuggestionOutcome
import com.mojrucek.app.session.SuggestionSender
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** [photo] is the already shrunk JPEG, or null. */
class SuggestUiState(
    val draft: SuggestionDraft = SuggestionDraft(),
    val photo: ByteArray? = null,
    val sending: Boolean = false,
    val showProblems: Boolean = false,
    val message: String? = null,
    val sent: Boolean = false
) {
    fun copy(
        draft: SuggestionDraft = this.draft, photo: ByteArray? = this.photo, sending: Boolean = this.sending,
        showProblems: Boolean = this.showProblems, message: String? = this.message, sent: Boolean = this.sent
    ) = SuggestUiState(draft, photo, sending, showProblems, message, sent)
}

class SuggestRecipeViewModel(
    private val sender: SuggestionSender,
    private val knownNames: suspend () -> List<String>
) : ViewModel() {
    private val _ui = MutableStateFlow(SuggestUiState())
    val ui: StateFlow<SuggestUiState> = _ui.asStateFlow()
    private var names: List<String> = emptyList()

    init { viewModelScope.launch { names = try { knownNames() } catch (e: Exception) { emptyList() } } }

    private fun edit(f: (SuggestionDraft) -> SuggestionDraft) { _ui.value = _ui.value.copy(draft = f(_ui.value.draft), message = null) }

    fun setName(v: String) = edit { it.copy(name = v) }
    fun setDescription(v: String) = edit { it.copy(description = v) }
    fun setServings(v: String) = edit { it.copy(servingsText = v) }
    fun setPrep(v: String) = edit { it.copy(prepTimeText = v) }
    fun setCook(v: String) = edit { it.copy(cookTimeText = v) }
    fun setCategory(c: RecipeCategory?) = edit { it.copy(category = c) }
    fun setTags(v: String) = edit { it.copy(tagsText = v) }
    fun setNotes(v: String) = edit { it.copy(notes = v) }
    fun setSender(v: String) = edit { it.copy(senderName = v) }
    fun setConsent(v: Boolean) = edit { it.copy(consent = v) }

    fun setStep(i: Int, v: String) = edit { d -> d.copy(steps = d.steps.toMutableList().also { it[i] = v }) }
    fun addStep() = edit { it.copy(steps = it.steps + "") }
    fun removeStep(i: Int) = edit { d -> d.copy(steps = d.steps.toMutableList().apply { removeAt(i) }.ifEmpty { listOf("") }) }

    fun updateLine(i: Int, f: (SuggestionLine) -> SuggestionLine) =
        edit { d -> d.copy(ingredients = d.ingredients.mapIndexed { k, l -> if (k == i) f(l) else l }) }
    fun addLine() = edit { it.copy(ingredients = it.ingredients + SuggestionLine()) }
    fun removeLine(i: Int) =
        edit { d -> d.copy(ingredients = d.ingredients.toMutableList().apply { removeAt(i) }.ifEmpty { listOf(SuggestionLine()) }) }

    fun namesFor(typed: String): List<String> = IngredientNameSuggestions.suggest(typed, names)

    /** A picked photo already shrunk, or null when it could not be read. */
    fun setPhoto(bytes: ByteArray?) {
        _ui.value = _ui.value.copy(photo = bytes ?: _ui.value.photo, message = if (bytes == null) SuggestionTexts.PHOTO_UNREADABLE else null)
    }

    fun clearPhoto() { _ui.value = _ui.value.copy(photo = null) }

    fun send() {
        val s = _ui.value
        if (s.sending || s.sent) return
        val first = s.draft.problems().firstOrNull()
        if (first != null) { _ui.value = s.copy(showProblems = true, message = SuggestionTexts.problem(first)); return }
        _ui.value = s.copy(sending = true, message = null)
        viewModelScope.launch {
            val outcome = sender.send(s.draft, s.photo?.let { PhotoShrinker.base64(it) })
            _ui.value = _ui.value.copy(
                sending = false,
                sent = outcome is SuggestionOutcome.Sent,
                message = when (outcome) {
                    SuggestionOutcome.Sent -> SuggestionTexts.SENT
                    SuggestionOutcome.NeedsSignIn -> SuggestionTexts.NEEDS_SIGN_IN
                    SuggestionOutcome.NeedsInternet -> SuggestionTexts.NEEDS_INTERNET
                    is SuggestionOutcome.Refused -> outcome.message
                    is SuggestionOutcome.TryLater -> outcome.message
                }
            )
        }
    }
}

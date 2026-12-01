package com.mojrucek.app.domain.suggest

import com.mojrucek.app.data.entity.RecipeCategory
import com.mojrucek.app.domain.unit.MeasurementUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One ingredient line the way the person typed it. */
data class SuggestionLine(
    val name: String = "",
    val quantityText: String = "",
    val unit: MeasurementUnit = MeasurementUnit.GRAM,
    val notes: String = ""
)

enum class SuggestionProblem { NO_NAME, BAD_SERVINGS, BAD_TIME, NO_INGREDIENT, BAD_QUANTITY, TOO_MANY_INGREDIENTS, NO_CONSENT }

/**
 * A recipe the person wants to suggest, with the same fields as the admin panel's recipe form. Pure data and rules, so they can be tested
 * without a screen. The server checks everything again; these checks only spare the person a round trip.
 */
data class SuggestionDraft(
    val name: String = "",
    val description: String = "",
    val servingsText: String = "4",
    val prepTimeText: String = "",
    val cookTimeText: String = "",
    val category: RecipeCategory? = null,
    val tagsText: String = "",
    val notes: String = "",
    val steps: List<String> = listOf(""),
    val ingredients: List<SuggestionLine> = listOf(SuggestionLine()),
    val senderName: String = "",
    val consent: Boolean = false
) {
    /** The ingredient lines that count: a line with no name at all is just an empty row and is ignored. */
    private val usedLines: List<SuggestionLine> get() = ingredients.filter { it.name.isNotBlank() }

    fun problems(): List<SuggestionProblem> = buildList {
        if (name.isBlank()) add(SuggestionProblem.NO_NAME)
        if (servingsText.trim().toIntOrNull()?.let { it in 1..100 } != true) add(SuggestionProblem.BAD_SERVINGS)
        if (!isMinutes(prepTimeText) || !isMinutes(cookTimeText)) add(SuggestionProblem.BAD_TIME)
        if (usedLines.isEmpty()) add(SuggestionProblem.NO_INGREDIENT)
        if (usedLines.size > MAX_INGREDIENTS) add(SuggestionProblem.TOO_MANY_INGREDIENTS)
        if (usedLines.any { parseQuantity(it.quantityText) == null }) add(SuggestionProblem.BAD_QUANTITY)
        if (!consent) add(SuggestionProblem.NO_CONSENT)
    }

    val isReadyToSend: Boolean get() = problems().isEmpty()

    /** The text sent to the server (POST /api/suggestions). [imageBase64] is the already shrunk picture, or null. */
    fun toRequestJson(imageBase64: String? = null): String {
        val steps = steps.map { it.trim() }.filter { it.isNotEmpty() }
        val tags = tagsText.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val body: JsonObject = buildJsonObject {
            put("name", name.trim())
            put("description", description.trim().ifEmpty { null })
            put("servings", servingsText.trim().toInt())
            put("prepTimeMinutes", prepTimeText.trim().ifEmpty { "0" }.toInt())
            put("cookTimeMinutes", cookTimeText.trim().ifEmpty { "0" }.toInt())
            put("category", category?.name)
            put("tags", JsonArray(tags.map { JsonPrimitive(it) }))
            put("instructionSteps", JsonArray(steps.map { JsonPrimitive(it) }))
            put("notes", notes.trim().ifEmpty { null })
            put("ingredients", JsonArray(usedLines.map { line ->
                buildJsonObject {
                    put("name", line.name.trim())
                    put("quantity", parseQuantity(line.quantityText) ?: 0.0)
                    put("unit", line.unit.name)
                    put("notes", line.notes.trim().ifEmpty { null })
                }
            }))
            put("senderName", senderName.trim().ifEmpty { null })
            put("consent", consent)
            if (imageBase64 != null) put("imageBase64", imageBase64) else put("imageBase64", JsonNull)
        }
        return Json.encodeToString(JsonObject.serializer(), body)
    }

    private fun isMinutes(text: String): Boolean = text.isBlank() || text.trim().toIntOrNull()?.let { it in 0..10_000 } == true

    companion object {
        const val MAX_INGREDIENTS = 100

        /** A quantity as people write it: "250", "0.5" or "0,5". Zero is allowed ("to taste"); a negative or odd text is not. */
        fun parseQuantity(text: String): Double? {
            val n = text.trim().replace(',', '.').toDoubleOrNull() ?: return null
            return n.takeIf { it.isFinite() && it >= 0.0 && it <= 1_000_000.0 }
        }
    }
}

/** The Macedonian wording shown to the person. */
object SuggestionTexts {
    fun problem(p: SuggestionProblem): String = when (p) {
        SuggestionProblem.NO_NAME -> "Напиши го името на рецептот."
        SuggestionProblem.BAD_SERVINGS -> "Порциите треба да бидат цел број од 1 до 100."
        SuggestionProblem.BAD_TIME -> "Времето е во минути (цел број) или остави празно."
        SuggestionProblem.NO_INGREDIENT -> "Додади барем една намирница."
        SuggestionProblem.BAD_QUANTITY -> "Секоја намирница има количина (број; 0 за „по вкус“)."
        SuggestionProblem.TOO_MANY_INGREDIENTS -> "Премногу намирници (најмногу ${SuggestionDraft.MAX_INGREDIENTS})."
        SuggestionProblem.NO_CONSENT -> "Потврди дека се согласуваш рецептот и сликата да се користат во апликацијата."
    }

    const val CONSENT = "Се согласувам рецептот и сликата да може да се користат во апликацијата Мој Ручек."
    const val SENT = "Благодарам! Предлогот е испратен. Ќе го прегледам и можеби ќе го додадам во апликацијата."
    const val NEEDS_INTERNET = "Нема интернет врска. Провери ја врската и обиди се повторно. Она што го внесе останува."
    const val NEEDS_SIGN_IN = "Најави се за да можеш да испратиш предлог."
    const val TRY_LATER = "Серверот не е достапен во моментов. Обиди се повторно подоцна."
    const val GENERIC_REFUSED = "Предлогот не беше прифатен. Провери ги податоците и обиди се повторно."
    const val PHOTO_UNREADABLE = "Сликата не може да се прочита. Избери друга."
}

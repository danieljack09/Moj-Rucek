package com.mojrucek.app.domain.suggest

import com.mojrucek.app.data.entity.RecipeCategory
import com.mojrucek.app.domain.unit.MeasurementUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestionDraftTest {
    private val good = SuggestionDraft(
        name = " Пита ", servingsText = "4", consent = true,
        ingredients = listOf(SuggestionLine("Брашно", "500", MeasurementUnit.GRAM))
    )
    private fun json(d: SuggestionDraft, image: String? = null): JsonObject = Json.parseToJsonElement(d.toRequestJson(image)).jsonObject

    @Test fun aMinimalGoodDraftIsReady() = assertTrue(good.isReadyToSend)

    @Test fun nameIsRequired() = assertEquals(listOf(SuggestionProblem.NO_NAME), good.copy(name = "  ").problems())

    @Test fun servingsMustBeAWholeNumberFrom1To100() {
        for (bad in listOf("", "0", "-1", "101", "2.5", "abc")) assertTrue(bad, SuggestionProblem.BAD_SERVINGS in good.copy(servingsText = bad).problems())
        for (ok in listOf("1", " 100 ")) assertFalse(ok, SuggestionProblem.BAD_SERVINGS in good.copy(servingsText = ok).problems())
    }

    @Test fun timesAreOptionalWholeMinutes() {
        assertTrue(good.copy(prepTimeText = "", cookTimeText = "").isReadyToSend)
        assertTrue(good.copy(prepTimeText = "10000").isReadyToSend)
        for (bad in listOf("-5", "x", "1.5", "10001")) assertTrue(bad, SuggestionProblem.BAD_TIME in good.copy(cookTimeText = bad).problems())
    }

    @Test fun anIngredientIsRequired_emptyRowsAreIgnored() {
        assertTrue(SuggestionProblem.NO_INGREDIENT in good.copy(ingredients = listOf(SuggestionLine())).problems())
        assertTrue(good.copy(ingredients = good.ingredients + SuggestionLine()).isReadyToSend)
    }

    @Test fun quantityRules() {
        assertEquals(0.5, SuggestionDraft.parseQuantity("0,5")!!, 0.0)
        assertEquals(0.0, SuggestionDraft.parseQuantity("0")!!, 0.0)
        for (bad in listOf("", "-1", "abc", "1000001", "NaN", "Infinity")) assertNull(bad, SuggestionDraft.parseQuantity(bad))
        assertTrue(SuggestionProblem.BAD_QUANTITY in good.copy(ingredients = listOf(SuggestionLine("Сол", ""))).problems())
    }

    @Test fun moreThan100IngredientsIsTooMany() {
        val many = List(101) { SuggestionLine("и$it", "1") }
        assertTrue(SuggestionProblem.TOO_MANY_INGREDIENTS in good.copy(ingredients = many).problems())
        assertFalse(SuggestionProblem.TOO_MANY_INGREDIENTS in good.copy(ingredients = many.take(100)).problems())
    }

    @Test fun consentIsRequired() = assertEquals(listOf(SuggestionProblem.NO_CONSENT), good.copy(consent = false).problems())

    @Test fun requestJson_hasTheFieldsTheServerReads() {
        val d = good.copy(
            description = " бабина ", prepTimeText = "10", cookTimeText = "", category = RecipeCategory.entries.first(),
            tagsText = "посно, , брзо ", notes = "  ", steps = listOf("замеси", " ", "испеки "),
            ingredients = listOf(
                SuggestionLine("Брашно", "0,5", MeasurementUnit.KILOGRAM, " ситно "),
                SuggestionLine("", "9"),
                SuggestionLine("Сол", "0", MeasurementUnit.PIECE)
            ),
            senderName = " Марија "
        )
        val j = json(d, "QUJD")
        assertEquals("Пита", j["name"]!!.jsonPrimitive.content)
        assertEquals("бабина", j["description"]!!.jsonPrimitive.content)
        assertEquals(4, j["servings"]!!.jsonPrimitive.int)
        assertEquals(10, j["prepTimeMinutes"]!!.jsonPrimitive.int)
        assertEquals(0, j["cookTimeMinutes"]!!.jsonPrimitive.int)
        assertEquals(RecipeCategory.entries.first().name, j["category"]!!.jsonPrimitive.content)
        assertEquals(listOf("посно", "брзо"), j["tags"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("замеси", "испеки"), j["instructionSteps"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(JsonNull, j["notes"])
        assertEquals("Марија", j["senderName"]!!.jsonPrimitive.content)
        assertTrue(j["consent"]!!.jsonPrimitive.boolean)
        assertEquals("QUJD", j["imageBase64"]!!.jsonPrimitive.content)
        val lines = j["ingredients"]!!.jsonArray
        assertEquals(2, lines.size)
        assertEquals(0.5, lines[0].jsonObject["quantity"]!!.jsonPrimitive.double, 0.0)
        assertEquals("KILOGRAM", lines[0].jsonObject["unit"]!!.jsonPrimitive.content)
        assertEquals("ситно", lines[0].jsonObject["notes"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, lines[1].jsonObject["notes"])
    }

    @Test fun requestJson_withoutAPictureOrCategory_sendsNulls() {
        val j = json(good)
        assertEquals(JsonNull, j["imageBase64"])
        assertEquals(JsonNull, j["category"])
        assertTrue(j["tags"] is JsonArray)
    }

    @Test fun everyProblemHasAText() = SuggestionProblem.entries.forEach { assertTrue(SuggestionTexts.problem(it).isNotBlank()) }
}

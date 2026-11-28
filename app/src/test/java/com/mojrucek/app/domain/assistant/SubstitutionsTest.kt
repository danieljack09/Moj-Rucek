package com.mojrucek.app.domain.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubstitutionsTest {

    private val all = Substitutions.entries

    // ---------- the table itself ----------

    @Test fun `the table has a good number of entries`() {
        assertTrue("about forty swaps", all.size >= 35)
    }

    @Test fun `every entry has a name, at least one option and no blank text`() {
        all.forEach { e ->
            assertTrue(e.displayName, e.names.isNotEmpty() && e.names.all { it.isNotBlank() })
            assertTrue(e.displayName, e.options.isNotEmpty())
            e.options.forEach { o ->
                assertTrue("${e.displayName}: ${o.what}", o.what.isNotBlank() && o.amount.isNotBlank() && o.key.isNotBlank())
            }
            e.note?.let { assertTrue(it.isNotBlank()) }
        }
    }

    @Test fun `no name belongs to two entries, so a lookup is never ambiguous`() {
        val seen = mutableMapOf<String, String>()
        all.forEach { e ->
            e.names.forEach { n ->
                val key = n.trim().lowercase()
                val other = seen.put(key, e.displayName)
                assertNull("'$n' is in both '${other}' and '${e.displayName}'", other)
            }
        }
    }

    @Test fun `an ingredient is never offered as its own replacement`() {
        all.forEach { e ->
            val names = e.names.map { it.trim().lowercase() }.toSet()
            e.options.forEach { o -> assertFalse("${e.displayName} -> ${o.what}", o.what.trim().lowercase() in names) }
        }
    }

    @Test fun `an entry does not list the same replacement twice`() {
        all.forEach { e -> assertEquals(e.displayName, e.options.size, e.options.map { it.what.lowercase() }.toSet().size) }
    }

    @Test fun `the wording is Macedonian Cyrillic, with only digits, fractions and the usual punctuation besides`() {
        val latin = Regex("[A-Za-z]")
        all.forEach { e ->
            (e.names + e.options.flatMap { listOf(it.what, it.amount, it.key) } + listOfNotNull(e.note)).forEach {
                // the only Latin letter allowed is the unit "g" in a can size ("400 g")
                assertFalse("$it", latin.containsMatchIn(it.replace("400 g", "")))
            }
        }
    }

    // ---------- finding the entry ----------

    @Test fun `an exact name finds its entry, in any letter case and with extra spaces`() {
        assertEquals("Јајце", Substitutions.lookup("јајце")!!.displayName)
        assertEquals("Јајце", Substitutions.lookup("  ЈАЈЦА ")!!.displayName)
        assertEquals("Млеко", Substitutions.lookup("млеко")!!.displayName)
    }

    @Test fun `an exact name wins over a name found inside it`() {
        assertEquals("Маслиново масло", Substitutions.lookup("маслиново масло")!!.displayName)
        assertEquals("Масло", Substitutions.lookup("масло")!!.displayName)
        assertEquals("Слатка павлака", Substitutions.lookup("слатка павлака")!!.displayName)
        assertEquals("Павлака", Substitutions.lookup("павлака")!!.displayName)
    }

    @Test fun `a longer pantry name finds the entry whose name is inside it as whole words`() {
        assertEquals("Павлака", Substitutions.lookup("свежа кисела павлака")!!.displayName)
        assertEquals("Пилешко", Substitutions.lookup("пилешки гради без коски")!!.displayName)
        assertEquals("Кромид", Substitutions.lookup("црвен кромид")!!.displayName)
    }

    @Test fun `the longest matching name wins`() {
        // "кисела павлака" (14) beats "павлака" (7) and also the word "кисело млеко" is not in the text
        assertEquals("Павлака", Substitutions.lookup("кисела павлака за салата")!!.displayName)
        assertEquals("Маслиново масло", Substitutions.lookup("екстра девичко маслиново масло")!!.displayName)
    }

    @Test fun `part of a word is not a match`() {
        // "лук" must not be found inside "флукс", and "млеко" not inside "млекоѕ"
        assertNull(Substitutions.lookup("флукс"))
        assertNull(Substitutions.lookup("млекоѕ"))
    }

    @Test fun `what was typed so far finds an entry that starts with it`() {
        assertEquals("Пилешко", Substitutions.lookup("пилеш")!!.displayName)
        assertNull("two letters are too few", Substitutions.lookup("пи"))
    }

    @Test fun `nothing or something unknown finds nothing`() {
        assertNull(Substitutions.lookup(""))
        assertNull(Substitutions.lookup("   "))
        assertNull(Substitutions.lookup("кавијар"))
    }

    // ---------- the picker ----------

    @Test fun `with nothing typed the picker lists everything by name`() {
        val result = Substitutions.search("")
        assertEquals(all.size, result.size)
        assertEquals(result.map { it.displayName.lowercase() }.sorted(), result.map { it.displayName.lowercase() })
    }

    @Test fun `typing narrows the picker down by any name`() {
        val result = Substitutions.search("павл").map { it.displayName }
        assertTrue(result.containsAll(listOf("Павлака", "Слатка павлака")))
        assertTrue(result.all { r -> all.first { it.displayName == r }.names.any { it.contains("павл") } })
        assertTrue(Substitutions.search("ЈАЈ").any { it.displayName == "Јајце" })
        assertTrue(Substitutions.search("кавијар").isEmpty())
    }

    @Test fun `the picker also finds a word typed from the middle of a name`() {
        assertTrue(Substitutions.search("ром").any { it.displayName == "Кромид" })
    }

    @Test fun `the picker honours its limit`() {
        assertEquals(5, Substitutions.search("", limit = 5).size)
    }

    // ---------- the ones you already have come first ----------

    @Test fun `replacements already in the pantry are listed first, the rest keep the table order`() {
        val milk = Substitutions.lookup("млеко")!!
        val ranked = Substitutions.rank(milk, listOf("Кефир", "Ориз"))
        assertEquals(listOf("кефир", "јогурт и вода", "млеко во прав"), ranked.map { it.option.what })
        assertTrue(ranked.first().inPantry)
        assertEquals(listOf(false, false), ranked.drop(1).map { it.inPantry })
        assertEquals("the others stay in table order", listOf("јогурт и вода", "млеко во прав"), ranked.drop(1).map { it.option.what })
    }

    @Test fun `a longer pantry name still counts as having the replacement`() {
        val butter = Substitutions.lookup("путер")!!
        val ranked = Substitutions.rank(butter, listOf("Растително масло за готвење"))
        assertEquals("масло", ranked.first().option.key)
        assertTrue(ranked.first().inPantry)
    }

    @Test fun `an empty pantry changes nothing`() {
        val egg = Substitutions.lookup("јајце")!!
        val ranked = Substitutions.rank(egg, emptyList())
        assertEquals(egg.options.map { it.what }, ranked.map { it.option.what })
        assertTrue(ranked.none { it.inPantry })
    }

    @Test fun `the standard messages exist`() {
        assertNotNull(Substitutions.DISCLAIMER)
        assertTrue(Substitutions.NOT_FOUND.isNotBlank())
    }
}

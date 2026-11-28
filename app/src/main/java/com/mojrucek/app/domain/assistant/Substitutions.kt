package com.mojrucek.app.domain.assistant

/**
 * One way to replace an ingredient. [what] is the replacement, [amount] says how much and how ("1 : 1" means the same amount),
 * and [key] is the replacement's name as it would be written in the pantry, used to put the ones you already have first.
 */
data class SubstitutionOption(val what: String, val amount: String, val key: String)

/** Everything the assistant knows about replacing one ingredient. [names] are the words people use for it (the first is shown). */
data class SubstitutionEntry(val names: List<String>, val options: List<SubstitutionOption>, val note: String? = null) {
    val displayName: String get() = names.first().replaceFirstChar { it.uppercase() }
}

/** An option together with whether the pantry already has it. */
data class RankedOption(val option: SubstitutionOption, val inPantry: Boolean)

/**
 * "What can I use instead of ...?" A fixed table of common home-kitchen replacements, written by hand (no AI). It covers the usual
 * cases, not everything; for anything else the answer is "no ready replacement". Edit the table below to add or fix a swap.
 */
object Substitutions {

    const val DISCLAIMER = "Замените се за готвење дома. Ако имаш алергија или посебна исхрана, провери ја секоја замена."
    const val NOT_FOUND = "Немам готова замена за ова."

    private fun names(vararg n: String) = n.toList()
    private fun o(what: String, amount: String, key: String) = SubstitutionOption(what, amount, key)
    private fun e(names: List<String>, vararg options: SubstitutionOption, note: String? = null) =
        SubstitutionEntry(names, options.toList(), note)

    val entries: List<SubstitutionEntry> = listOf(
        e(names("јајце", "јајца"),
            o("зрела банана", "1 мала банана за 1 јајце", "банана"),
            o("јогурт", "¼ чаша за 1 јајце", "јогурт"),
            o("мелено ленено семе", "1 лажица семе + 3 лажици вода за 1 јајце, остави 5 минути", "ленено семе"),
            note = "Само во печива и тесто. Во омлет и јајца на око нема замена."),
        e(names("млеко"),
            o("јогурт и вода", "½ чаша јогурт + ½ чаша вода за 1 чаша млеко", "јогурт"),
            o("млеко во прав", "3 лажици прав + 1 чаша вода за 1 чаша млеко", "млеко во прав"),
            o("кефир", "1 : 1", "кефир")),
        e(names("павлака", "кисела павлака"),
            o("густ јогурт", "1 : 1", "јогурт"),
            o("крем сирење", "1 : 1, разредено со малку млеко", "крем сирење")),
        e(names("слатка павлака", "павлака за готвење"),
            o("млеко и стопен путер", "¾ чаша млеко + ¼ чаша стопен путер за 1 чаша", "млеко"),
            note = "Не се шлага."),
        e(names("путер"),
            o("маргарин", "1 : 1", "маргарин"),
            o("масло", "¾ од количината путер", "масло")),
        e(names("маргарин"),
            o("путер", "1 : 1", "путер"),
            o("масло", "¾ од количината маргарин", "масло")),
        e(names("масло", "сончогледово масло", "јестиво масло"),
            o("маслиново масло", "1 : 1", "маслиново масло"),
            o("стопен путер", "1 : 1, за печива и готвење", "путер")),
        e(names("маслиново масло"),
            o("сончогледово масло", "1 : 1", "масло")),
        e(names("шеќер"),
            o("мед", "¾ од количината шеќер, намали ја течноста малку", "мед")),
        e(names("мед"),
            o("шеќер и вода", "1¼ количина шеќер + ¼ количина вода за 1 количина мед", "шеќер")),
        e(names("брашно"),
            o("пченкарен скроб", "½ од количината брашно", "скроб"),
            note = "Ова важи за згуснување на сос или чорба, не за печива."),
        e(names("скроб", "пченкарен скроб"),
            o("брашно", "двојно повеќе брашно отколку скроб, за згуснување", "брашно")),
        e(names("јогурт", "кисело млеко"),
            o("кефир", "1 : 1", "кефир"),
            o("кисела павлака", "1 : 1", "павлака"),
            o("млеко и лимонов сок", "1 чаша млеко + 1 лажица лимонов сок или оцет, остави 5 минути", "млеко")),
        e(names("кефир"),
            o("јогурт", "1 : 1, разреди со малку вода", "јогурт")),
        e(names("лимонов сок", "лимон"),
            o("оцет", "½ од количината, пробај по вкус", "оцет")),
        e(names("оцет"),
            o("лимонов сок", "1 : 1", "лимонов сок")),
        e(names("лук"),
            o("лук во прав", "¼ лажичка за 1 чешне", "лук во прав"),
            note = "Лук значи лукот (чешне). За кромид види „кромид“."),
        e(names("кромид", "кромид лук"),
            o("праз", "само белиот дел, 1 : 1", "праз"),
            o("кромид во прав", "1 лажица за 1 средна главица, само како зачин", "кромид во прав")),
        e(names("домат", "домати", "свеж домат"),
            o("конзерва ољупени домати", "1 конзерва од 400 g за околу 4 средни домати", "ољупени домати")),
        e(names("ољупени домати", "конзерва домати", "пелати"),
            o("свежи домати", "околу 4 средни за 1 конзерва од 400 g, ољупени и исечкани", "домат")),
        e(names("мелено месо"),
            o("мелено пилешко или мисиркино", "1 : 1", "мелено пилешко"),
            o("сварена леќа", "1 : 1 по зафатнина, за посна верзија", "леќа")),
        e(names("пилешко", "пилешко месо", "пилешко филе", "пилешки гради"),
            o("мисиркино месо", "1 : 1", "мисиркино месо"),
            o("свинско месо", "1 : 1, готви го подолго додека не се сврти", "свинско")),
        e(names("свинско", "свинско месо"),
            o("телешко месо", "1 : 1, готви го подолго", "телешко"),
            o("пилешко месо", "1 : 1, готви го пократко", "пилешко")),
        e(names("телешко", "телешко месо"),
            o("свинско месо", "1 : 1", "свинско"),
            o("пилешко месо", "1 : 1, готви го пократко", "пилешко")),
        e(names("риба", "бела риба"),
            o("друга бела риба", "1 : 1, внимавај на времето на готвење", "риба")),
        e(names("шунка"),
            o("мисиркина шунка", "1 : 1", "мисиркина шунка"),
            o("пилешка шунка", "1 : 1", "пилешка шунка")),
        e(names("ориз"),
            o("булгур", "1 : 1, се готви пократко", "булгур"),
            o("кус-кус", "1 : 1, се полева со врела вода", "кус-кус")),
        e(names("спагети", "тестенини", "макарони", "паста"),
            o("друг вид тестенини", "1 : 1, следи го времето на пакувањето", "тестенини")),
        e(names("компир", "компири"),
            o("батат", "1 : 1", "батат")),
        e(names("грав"),
            o("наут", "1 : 1", "наут"),
            o("леќа", "1 : 1, се вари побрзо", "леќа")),
        e(names("леќа"),
            o("грав", "1 : 1, се вари подолго", "грав"),
            o("наут", "1 : 1, се вари подолго", "наут")),
        e(names("наут"),
            o("грав", "1 : 1", "грав"),
            o("леќа", "1 : 1", "леќа")),
        e(names("сирење", "бело сирење"),
            o("фета", "1 : 1", "фета"),
            o("кашкавал", "1 : 1, вкусот е поинаков и е помалку солено", "кашкавал")),
        e(names("кашкавал"),
            o("моцарела", "1 : 1", "моцарела"),
            o("гауда или едамер", "1 : 1", "гауда")),
        e(names("магдонос"),
            o("копар", "по половина од количината", "копар"),
            o("зелен кромид", "1 : 1", "зелен кромид")),
        e(names("ловоров лист", "лист лавор"),
            o("мајчина душица", "мала прстена за 1 лист", "мајчина душица")),
        e(names("оригано"),
            o("босилек", "1 : 1, сув", "босилек"),
            o("мајчина душица", "1 : 1", "мајчина душица")),
        e(names("босилек"),
            o("оригано", "½ од количината", "оригано")),
        e(names("рузмарин"),
            o("мајчина душица", "1 : 1", "мајчина душица")),
        e(names("бело вино"),
            o("чорба од зеленчук или месо", "1 : 1 и 1 лажица лимонов сок", "чорба")),
        e(names("пилешка чорба", "пилешка супа"),
            o("вода и коцка за чорба", "1 коцка на 1 чаша вода, со помалку сол во јадењето", "коцка за чорба"))
    )

    private fun norm(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ")

    /** Does the whole words of [name] appear in [query] (so "кисела павлака" contains "павлака")? */
    private fun containsWords(query: String, name: String) = " $query ".contains(" $name ")

    /**
     * The entry that fits [query] best: an exact name first, then the longest name found as whole words inside the query
     * ("свежа кисела павлака" finds "кисела павлака"), then a name that starts with what was typed. Null when nothing fits.
     */
    fun lookup(query: String): SubstitutionEntry? {
        val q = norm(query)
        if (q.isEmpty()) return null
        entries.firstOrNull { e -> e.names.any { norm(it) == q } }?.let { return it }
        entries
            .mapNotNull { e -> e.names.map(::norm).filter { containsWords(q, it) }.maxByOrNull { it.length }?.let { e to it.length } }
            .maxByOrNull { it.second }?.let { return it.first }
        if (q.length >= 3) {
            return entries.firstOrNull { e -> e.names.any { norm(it).startsWith(q) } }
        }
        return null
    }

    /** For the picker: entries with a name containing what was typed (all of them when nothing was typed), by name. */
    fun search(query: String, limit: Int = 50): List<SubstitutionEntry> {
        val q = norm(query)
        return entries
            .filter { e -> q.isEmpty() || e.names.any { norm(it).contains(q) } }
            .sortedBy { it.displayName.lowercase() }
            .take(limit)
    }

    /** The options of [entry], the ones whose replacement is already in the pantry first (the table order otherwise). */
    fun rank(entry: SubstitutionEntry, pantryNames: Collection<String>): List<RankedOption> {
        val pantry = pantryNames.map(::norm)
        val ranked = entry.options.map { opt ->
            val key = norm(opt.key)
            RankedOption(opt, pantry.any { it == key || it.contains(key) })
        }
        return ranked.filter { it.inPantry } + ranked.filter { !it.inPantry }
    }
}

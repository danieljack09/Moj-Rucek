package com.mojrucek.app.domain.suggest

/** The arithmetic of shrinking a photo and the names suggested while typing an ingredient. No Android here, so it can be tested directly. */
object PhotoMath {
    /** The longest side of the picture that is sent. Plenty for a recipe, small enough for a phone connection. */
    const val MAX_SIDE_PX = 1200

    /** The most the shrunk picture may weigh (the server accepts up to 2 MB; this leaves room for the text around it). */
    const val MAX_BYTES = 1_500_000

    /** JPEG qualities tried from the best to the smallest until the picture is light enough. */
    val QUALITIES = listOf(85, 75, 65, 55, 45)

    /** How much to divide the size by while decoding (a power of two): as much as possible while the picture stays at least [maxSide] long. */
    fun sampleSize(width: Int, height: Int, maxSide: Int = MAX_SIDE_PX): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= maxSide) sample *= 2
        return sample
    }

    /** The size after shrinking so the longest side is at most [maxSide]; the proportions are kept and a side is never below 1. */
    fun scaledSize(width: Int, height: Int, maxSide: Int = MAX_SIDE_PX): Pair<Int, Int> {
        val longest = maxOf(width, height)
        if (longest <= maxSide || longest <= 0) return width to height
        val factor = maxSide.toDouble() / longest
        return maxOf(1, Math.round(width * factor).toInt()) to maxOf(1, Math.round(height * factor).toInt())
    }

    /** How far a camera photo must be turned to stand upright, from its EXIF orientation number (1 = already upright). */
    fun rotationDegrees(exifOrientation: Int): Int = when (exifOrientation) {
        6, 5 -> 90
        3, 4 -> 180
        8, 7 -> 270
        else -> 0
    }

    /** Orientations 2, 4, 5 and 7 are also mirrored. */
    fun isMirrored(exifOrientation: Int): Boolean = exifOrientation in setOf(2, 4, 5, 7)
}

/** Names from the ingredient list that fit what the person has typed so far, to tap instead of typing it all. */
object IngredientNameSuggestions {
    fun suggest(typed: String, names: Collection<String>, limit: Int = 4): List<String> {
        val q = typed.trim().lowercase()
        if (q.length < 2) return emptyList()
        if (names.any { it.trim().lowercase() == q }) return emptyList()    // already exactly an ingredient from the list
        return names.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.lowercase().contains(q) }
            .sortedWith(compareByDescending<String> { it.lowercase().startsWith(q) }.thenBy { it.length }.thenBy { it.lowercase() })
            .distinct()
            .take(limit)
            .toList()
    }
}

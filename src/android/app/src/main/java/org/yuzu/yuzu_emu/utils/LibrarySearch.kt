// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.utils

import java.text.Normalizer
import java.util.Locale

/**
 * Pure library search: no Android dependencies, so it is unit-testable on the JVM and safe
 * to run on a background dispatcher. Matching is accent-insensitive and case-insensitive
 * (Locale.ROOT everywhere, never the device default), token-based across the title and
 * developer, and falls back to bigram similarity only when nothing matches directly.
 */
object LibrarySearch {
    private val COMBINING_MARKS = Regex("\\p{Mn}+")
    private val WHITESPACE = Regex("\\s+")

    fun normalize(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
        return COMBINING_MARKS.replace(decomposed, "")
            .lowercase(Locale.ROOT)
            .trim()
            .replace(WHITESPACE, " ")
    }

    /**
     * Returns [items] ranked for [query]: exact title, then title prefix, then
     * word-boundary substring, then substring, then all-token matches across
     * title+developer, then fuzzy bigram matches. A blank query keeps the input order.
     */
    fun <T> rank(
        items: List<T>,
        query: String,
        title: (T) -> String,
        developer: (T) -> String = { "" }
    ): List<T> {
        val normalizedQuery = normalize(query)
        if (normalizedQuery.isEmpty()) return items
        val tokens = normalizedQuery.split(' ').filter { it.isNotEmpty() }

        val direct = mutableListOf<Pair<Double, T>>()
        val fuzzyCandidates = mutableListOf<T>()
        for (item in items) {
            val normalizedTitle = normalize(title(item))
            val haystack = "$normalizedTitle ${normalize(developer(item))}"
            val score = when {
                normalizedTitle == normalizedQuery -> 4.0
                normalizedTitle.startsWith(normalizedQuery) -> 3.0
                normalizedTitle.contains(" $normalizedQuery") -> 2.0
                normalizedTitle.contains(normalizedQuery) -> 1.5
                tokens.all { it in haystack } -> 1.0
                else -> null
            }
            if (score != null) {
                direct += score to item
            } else {
                fuzzyCandidates += item
            }
        }
        if (direct.isNotEmpty()) {
            return direct.sortedByDescending { it.first }.map { it.second }
        }
        return fuzzyCandidates
            .mapNotNull { item ->
                val similarity = bigramSimilarity(normalizedQuery, normalize(title(item)))
                if (similarity > FUZZY_THRESHOLD) similarity to item else null
            }
            .sortedByDescending { it.first }
            .map { it.second }
    }

    /** Jaccard similarity over character bigrams; 0 for strings shorter than 2 chars. */
    fun bigramSimilarity(a: String, b: String): Double {
        if (a.length < 2 || b.length < 2) return 0.0
        val bigramsA = bigrams(a)
        val bigramsB = bigrams(b)
        val intersection = bigramsA.intersect(bigramsB).size
        val union = bigramsA.union(bigramsB).size
        return if (union == 0) 0.0 else intersection.toDouble() / union.toDouble()
    }

    private fun bigrams(text: String): Set<String> =
        (0 until text.length - 1).map { text.substring(it, it + 2) }.toSet()

    // Deliberately much stricter than the previous 0.03, which matched unrelated titles.
    private const val FUZZY_THRESHOLD = 0.35
}

// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySearchTest {
    private data class Entry(val title: String, val developer: String = "")

    private val library = listOf(
        Entry("Super Mario Odyssey", "Nintendo"),
        Entry("Mario Kart 8 Deluxe", "Nintendo"),
        Entry("Pokémon Violet", "Game Freak"),
        Entry("The Legend of Zelda: Tears of the Kingdom", "Nintendo"),
        Entry("Zelda-like Indie", "Indie Studio")
    )

    private fun search(query: String): List<String> =
        LibrarySearch.rank(library, query, { it.title }, { it.developer }).map { it.title }

    @Test
    fun blankQueryKeepsOrder() {
        assertEquals(library.map { it.title }, search("  "))
    }

    @Test
    fun prefixBeatsSubstring() {
        val results = search("mario")
        assertEquals("Mario Kart 8 Deluxe", results.first())
        assertTrue(results.contains("Super Mario Odyssey"))
    }

    @Test
    fun exactTitleWins() {
        assertEquals("Mario Kart 8 Deluxe", search("mario kart 8 deluxe").first())
    }

    @Test
    fun accentsAreIgnored() {
        assertEquals(listOf("Pokémon Violet"), search("pokemon"))
        assertEquals(listOf("Pokémon Violet"), search("pokémon"))
    }

    @Test
    fun tokensMatchAcrossTitleAndDeveloper() {
        // Title token + developer token: both Nintendo Mario games match at the same rank.
        assertEquals(
            setOf("Mario Kart 8 Deluxe", "Super Mario Odyssey"),
            search("mario nintendo").toSet()
        )
        assertEquals(listOf("Pokémon Violet"), search("violet game freak"))
    }

    @Test
    fun unrelatedQueryReturnsEmpty() {
        assertTrue(search("xqzwkj nonexistent").isEmpty())
    }

    @Test
    fun bigramSimilarityIsBounded() {
        assertEquals(1.0, LibrarySearch.bigramSimilarity("zelda", "zelda"), 0.001)
        assertEquals(0.0, LibrarySearch.bigramSimilarity("ab", "xy"), 0.001)
        assertEquals(0.0, LibrarySearch.bigramSimilarity("a", "ab"), 0.001)
    }

    @Test
    fun normalizeStripsCaseAndMarks() {
        assertEquals("pokemon violet", LibrarySearch.normalize("  PokÉMON   Violet "))
    }
}

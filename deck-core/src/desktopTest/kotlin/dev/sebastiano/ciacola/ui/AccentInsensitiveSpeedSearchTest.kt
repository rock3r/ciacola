package dev.sebastiano.ciacola.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.jewel.foundation.search.SpeedSearchMatcher.MatchResult

/** The part of a name that the search highlights. */
class AccentInsensitiveSpeedSearchTest {
    @Test
    fun `the match covers the letters of the name with their accents`() {
        for (name in listOf("Città è qui", "Citta\u0300 e\u0300 qui", "Citta e qui")) {
            val match = accentInsensitiveMatcher("città").matches(name) as MatchResult.Match
            assertEquals(name.substringBefore(' '), match.ranges.joinToString("") { name.substring(it) })
        }
    }
}

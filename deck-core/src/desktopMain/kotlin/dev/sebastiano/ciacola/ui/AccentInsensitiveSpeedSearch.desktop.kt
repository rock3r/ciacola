package dev.sebastiano.ciacola.ui

import java.text.Normalizer
import org.jetbrains.jewel.foundation.search.SpeedSearchMatcher
import org.jetbrains.jewel.foundation.search.SpeedSearchMatcher.MatchResult

/** Jewel's speed search matcher for [query], but without accents: `perche` finds `Perché`, as slide search does. */
fun accentInsensitiveMatcher(query: String): SpeedSearchMatcher {
    val matcher = SpeedSearchMatcher.patternMatcher(query.withoutAccents())
    return object : SpeedSearchMatcher {
        override fun matches(text: String?): MatchResult {
            if (text == null) return matcher.matches(text)
            // Dropping accents can change the length, so each char keeps the place it came from.
            val plain = StringBuilder()
            val origins = mutableListOf<Int>()
            text.forEachIndexed { index, char ->
                for (plainChar in char.toString().withoutAccents()) {
                    plain.append(plainChar)
                    origins += index
                }
            }
            val match = matcher.matches(plain.toString()) as? MatchResult.Match ?: return MatchResult.NoMatch
            return MatchResult.Match(
                match.ranges.map { range ->
                    // An accent stored as its own char belongs to the letter before it.
                    origins[range.first]..(origins.getOrNull(range.last + 1) ?: text.length) - 1
                },
            )
        }
    }
}

private fun String.withoutAccents(): String =
    Normalizer.normalize(this, Normalizer.Form.NFD).filterNot { it in '\u0300'..'\u036F' }

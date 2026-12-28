package dev.sebastiano.ciacola.welcome

import java.nio.file.Path
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WelcomeTextTest {
    @Test
    fun theHomeFolderIsATilde() {
        val home = Path.of("home", "ada").toAbsolutePath()
        val talks = home.resolve("talks")
        val separator = home.fileSystem.separator
        assertEquals("~${separator}talks", displayFolder(talks.resolve("a.deck.json").toString(), home.toString()))
        assertEquals("~", displayFolder(home.resolve("a.deck.json").toString(), home.toString()))
        val other = home.resolveSibling("adam")
        assertEquals(other.toString(), displayFolder(other.resolve("a.deck.json").toString(), home.toString()))
    }

    @Test
    fun aLongTextKeepsItsStartAndItsEnd() {
        assertEquals("abcdef", shortenInMiddle("abcdef", 6))
        assertEquals("ab…ef", shortenInMiddle("abcdef", 5))
        assertEquals("…", shortenInMiddle("abcdef") { false })
        val shortened = shortenInMiddle("😀".repeat(20), 10)
        assertTrue(shortened.length <= 10)
        assertFalse(shortened.replace("😀", "").any { it.isSurrogate() }, "no character is cut in two")
    }

    @Test
    fun theTimeIsShortForToday() {
        fun millis(day: Int, hour: Int) = LocalDateTime.of(2026, 5, day, hour, 5).toInstant(ZoneOffset.UTC).toEpochMilli()
        fun text(day: Int, hour: Int) = openedAtText(millis(day, hour), millis(20, 12), ZoneOffset.UTC, Locale.UK)
        assertEquals("Today, 09:05", text(20, 9))
        assertEquals("Yesterday", text(19, 23))
        assertEquals("18 May 2026", text(18, 9))
    }
}

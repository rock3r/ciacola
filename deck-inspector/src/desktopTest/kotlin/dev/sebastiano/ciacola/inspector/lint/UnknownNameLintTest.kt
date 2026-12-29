package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * A deck written by hand can name a colour, a text style, a code language or a theme preset that does
 * not exist. It loads, and the renderer replaces the name without a word: an invisible shape, body text,
 * Kotlin colours, a dark theme. The deck check names each of them.
 */
class UnknownNameLintTest {

    private val codes = setOf(UNKNOWN_COLOR, UNKNOWN_TEXT_STYLE, UNKNOWN_CODE_LANGUAGE, UNKNOWN_THEME_PRESET)

    private fun deck(nodes: String, themes: String = """"dark": { "preset": "stageDark" }""", slide: String = ""): DeckDocument {
        val json = """
            {
              "format": 1,
              "id": "names",
              "title": "Names",
              "defaultTheme": "dark",
              "themes": { $themes },
              "slides": [ { "id": "s1", "title": "One", "beats": [ {}, {} ], $slide "nodes": [ $nodes ] } ]
            }
        """.trimIndent()
        return assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document
    }

    private fun check(document: DeckDocument): List<DocumentLintIssue> = runBlocking {
        DocumentDeckLintEngine().use { it.lintFullDeck(document, includeStructuralInsights = false).issues }
    }

    private fun unknownNames(document: DeckDocument) = check(document).filter { it.code in codes }

    private fun shape(fill: String, more: String = "") =
        """{ "id": "box", "frame": { "x": 100, "y": 100, "w": 400, "h": 300 }, "shape": { "geometry": "rect", "fill": "$fill" } $more }"""

    private fun text(style: String) =
        """{ "id": "words", "frame": { "x": 100, "y": 100, "w": 1200, "h": 200 }, "text": { "value": "Words", "style": "$style" } }"""

    private fun code(language: String) =
        """{ "id": "code", "frame": { "x": 100, "y": 100, "w": 1200, "h": 400 }, "code": { "value": "val a = 1", "language": "$language" } }"""

    @Test
    fun aShapeWithAnUnknownFillIsListedOnItsElement() {
        val issue = unknownNames(deck(shape("red"))).single()
        assertEquals(UNKNOWN_COLOR, issue.code)
        assertEquals(LintSeverity.Warning, issue.severity)
        assertEquals("box", issue.nodeId)
        assertEquals("s1", issue.slideId)
        assertTrue("s1/box/shape/fill" in issue.detail && "'red'" in issue.detail, issue.detail)
    }

    @Test
    fun anUnknownTextStyleIsListed() {
        val issue = unknownNames(deck(text("headingg"))).single()
        assertEquals(UNKNOWN_TEXT_STYLE, issue.code)
        assertEquals("words", issue.nodeId)
        assertTrue("'headingg'" in issue.detail, issue.detail)
    }

    @Test
    fun anUnknownCodeLanguageIsListed() {
        val issue = unknownNames(deck(code("brainfudge"))).single()
        assertEquals(UNKNOWN_CODE_LANGUAGE, issue.code)
        assertEquals("code", issue.nodeId)
        assertTrue("'brainfudge'" in issue.detail, issue.detail)
    }

    @Test
    fun anUnknownThemePresetIsListedOnceForTheDeckAndInTheCheckOfTheSlide() {
        // It is drawn dark, which is what its author wanted, but the name is still wrong.
        val misspelled = deck(text("title"), themes = """"dark": { "preset": "stgaeDark" }""")
        assertEquals(listOf(UNKNOWN_THEME_PRESET), unknownNames(misspelled).map { it.code })

        val document = deck(text("title"), themes = """"dark": { "preset": "keynoteLite" }""")
        assertEquals(listOf(UNKNOWN_THEME_PRESET), unknownNames(document).map { it.code })
        val slideCheck = runBlocking {
            DocumentDeckLintEngine().use { it.lintSingleSlide(document, 0, includeStructuralInsights = false).issues }
        }
        assertEquals(1, slideCheck.count { it.code == UNKNOWN_THEME_PRESET }, slideCheck.toString())
    }

    @Test
    fun anUnknownColorThatAChangeSetsIsListedAtItsBuildStep() {
        val change = """, "builds": [ { "kind": "change", "beat": 1, "set": { "shape": { "fill": "gren" } } } ]"""
        val issue = unknownNames(deck(shape("accent", change))).single()
        assertEquals(UNKNOWN_COLOR, issue.code)
        assertEquals(1, issue.beatIndex)
        assertTrue("'gren'" in issue.detail, issue.detail)
    }

    @Test
    fun anUnknownColorThatStaysThroughAChangeIsListedOnce() {
        val change = """, "builds": [ { "kind": "change", "beat": 1, "set": { "frame": { "x": 300 } } } ]"""
        assertEquals(listOf(0), unknownNames(deck(shape("red", change))).map { it.beatIndex })
    }

    @Test
    fun anUnknownColorOfABuildEffectIsListed() {
        val emphasis = """, "builds": [ { "kind": "emphasis", "beat": 1, "effect": "colorSweep", "args": { "color": "gren" } } ]"""
        val issue = unknownNames(deck(shape("accent", emphasis))).single()
        assertEquals(UNKNOWN_COLOR, issue.code)
        assertTrue("args/color" in issue.detail && "'gren'" in issue.detail, issue.detail)
    }

    @Test
    fun anUnknownSlideBackgroundAndThemeColorAreListed() {
        val document = deck(
            text("title"),
            themes = """"dark": { "preset": "stageDark", "colors": { "brand": "blu" } }""",
            slide = """"background": "navy",""",
        )
        val details = unknownNames(document).map { it.detail }
        assertEquals(2, details.size, details.toString())
        assertTrue(details.any { "'navy'" in it } && details.any { "'blu'" in it }, details.toString())
    }

    /** `brand` draws with the dark theme only, so the message names the light one. */
    @Test
    fun aNameThatOnlyOneThemeHasIsListedWithTheOtherTheme() {
        val document = deck(
            shape("brand"),
            themes = """"dark": { "preset": "stageDark", "colors": { "brand": "#FF8800" } }, "bright": { "preset": "keynoteLight" }""",
        )
        val issue = unknownNames(document).single()
        assertTrue("in the theme “bright”" in issue.detail, issue.detail)
    }

    @Test
    fun aTableColorThatCannotBeANameKeepsItsOneWarning() {
        fun table(color: String) =
            """{ "id": "table", "frame": { "x": 100, "y": 100, "w": 900, "h": 400 },
                 "table": { "rows": [ [ "A", "B" ], [ "1", "2" ] ], "textColor": "$color" } }"""
        val notAName = check(deck(table("#12"))).map { it.code }.filter { it == "TABLE_BAD_COLOR" || it in codes }
        assertEquals(listOf("TABLE_BAD_COLOR"), notAName)
        assertEquals(listOf(UNKNOWN_COLOR), unknownNames(deck(table("gren"))).map { it.code })
    }

    @Test
    fun knownNamesAreNotListed() {
        val themes = """"dark": { "preset": "Dark", "colors": { "brand": "@accent" }, "typography": { "quote": { "size": 60 } } }"""
        val fills = listOf("accent", "@accent", "palette.accent", "brand", "transparent", "#F80", "#80FF8800", "rgba(255, 0, 0, 0.5)")
        for (fill in fills) assertEquals(emptyList(), unknownNames(deck(shape(fill), themes)), fill)
        for (style in listOf("body", "Title", "label", "quote")) assertEquals(emptyList(), unknownNames(deck(text(style), themes)), style)
        for (language in listOf("kotlin", "KT", "")) assertEquals(emptyList(), unknownNames(deck(code(language), themes)), language)
        for (preset in listOf("stageDark", "dark", "stageLight", "keynoteLight", "light")) {
            assertEquals(emptyList(), unknownNames(deck(text("title"), """"dark": { "preset": "$preset" }""")), preset)
        }
    }
}

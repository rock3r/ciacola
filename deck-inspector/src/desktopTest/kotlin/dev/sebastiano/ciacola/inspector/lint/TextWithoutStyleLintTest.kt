package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.TextStyleOverride
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/**
 * The theme's own `body` values draw only a text with the style `body`. A text without a style, or with a
 * name that no theme knows, has the preset's body style: 60 units high, regular, in the foreground color.
 */
class TextWithoutStyleLintTest {

    /** The fonts that come with the app are files here, so the deck loads them as its own. */
    private val fontsDir = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
        .map { it.resolve("deck/src/desktopMain/resources") }
        .first { Files.isDirectory(it) }

    /** Which of the three texts the check [code] flags. They are the same, but for the style. */
    private fun flagged(
        code: String,
        body: TextStyleOverride,
        y: Double = 200.0,
        payload: TextPayload = TextPayload(value = RichTextValue.Plain("One line")),
    ): Set<String?> = runBlocking {
        val styles = mapOf("body" to "body", "none" to null, "unknown" to "quote")
        val nodes = styles.entries.mapIndexed { i, (id, style) ->
            NodeSpec(id = id, frame = FrameSpec(x = 120.0 + i * 560.0, y = y, w = 500.0), text = payload.copy(style = style))
        }
        val document = DeckDocument(
            id = "no-style",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = mapOf("body" to body))),
            fonts = listOf(BundledFontCatalog.Fredoka),
            slides = listOf(SlideSpec(id = "s1", background = Fill.Solid("#111111"), nodes = nodes)),
        )
        DocumentDeckLintEngine().use { engine ->
            engine.lintFullDeck(document, deckDir = fontsDir).issues.filter { it.code == code }.map { it.nodeId }.toSet()
        }
    }

    @Test
    fun `the colour of the theme's body counts for body text only`() {
        val dark = TextStyleOverride(color = "#1A1A1A")
        assertEquals(setOf<String?>("body"), flagged("LOW_CONTRAST", dark))
        val word = TextPayload(value = RichTextValue.Runs(listOf(TextRun("One "), TextRun("bold", weight = 700), TextRun(" word"))))
        assertEquals(setOf<String?>("body"), flagged("LOW_CONTRAST", dark, payload = word), "a formatted word follows its text")
    }

    @Test
    fun `the weight of the theme's body counts for body text only`() {
        // About 3.5:1. At 40 units that is enough for bold text, not for regular text.
        val bold = TextStyleOverride(font = "Fredoka", weight = 400, axes = mapOf("wght" to 700.0))
        val grey = TextPayload(value = RichTextValue.Plain("One line"), size = 40.0, color = "#6B6B6B")
        assertEquals(setOf<String?>("none", "unknown"), flagged("LOW_CONTRAST", bold, payload = grey))
    }

    @Test
    fun `the size of the theme's body counts for body text only`() {
        assertEquals(setOf<String?>("body"), flagged("TINY_STAGE_TEXT", TextStyleOverride(size = 20.0)))
        // A line of the preset is 80 units high, so from 1030 it leaves the stage. A line of 28 units does not.
        assertEquals(setOf<String?>("none", "unknown"), flagged("STAGE_OUT_OF_BOUNDS", TextStyleOverride(size = 28.0), y = 1030.0))
        // From 990 the line of the preset stays inside, and a line of 100 units does not.
        assertEquals(setOf<String?>("body"), flagged("STAGE_OUT_OF_BOUNDS", TextStyleOverride(size = 100.0), y = 990.0))
    }
}

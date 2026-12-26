package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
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
 * Large text needs a contrast of 3:1 and other text 4.5:1. Text is large from 24 sp (48 units), or from
 * 18.66 sp when it is bold. Each word counts at the size and weight that it is drawn at.
 */
class ContrastTextSizeTest {

    /** About 3.5:1 on the backgrounds below: enough for large text only. */
    private val grey = "#6B6B6B"
    private val white = "#FFFFFF"

    /** The first is compared without a picture of the slide, the second with one. */
    private val backgrounds = listOf(
        Fill.Solid("#111111"),
        Fill.Gradient(GradientSpec(stops = listOf(GradientStop(0.0, "#101010"), GradientStop(1.0, "#121212")))),
    )

    /** The fonts that come with the app are files here, so the deck loads them as its own. */
    private val fontsDir = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
        .map { it.resolve("deck/src/desktopMain/resources") }
        .first { Files.isDirectory(it) }

    private fun lowContrastThemes(
        text: TextPayload,
        background: Fill,
        themes: Map<String, DeckThemeSpec> = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
    ): List<String?> = runBlocking {
        val document = DeckDocument(
            id = "contrast-text-size",
            defaultTheme = themes.keys.first(),
            themes = themes,
            fonts = listOf(BundledFontCatalog.Fredoka, BundledFontCatalog.NanumPenScript),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    background = background,
                    nodes = listOf(NodeSpec(id = "label", frame = FrameSpec(x = 200.0, y = 300.0, w = 1200.0, h = 200.0), text = text)),
                ),
            ),
        )
        DocumentDeckLintEngine().use { engine -> engine.lintFullDeck(document, deckDir = fontsDir).issues.filter { it.code == "LOW_CONTRAST" }.map { it.themeName } }
    }

    private fun assertReadable(readable: Boolean, text: TextPayload, message: String) {
        for (background in backgrounds) {
            assertEquals(if (readable) emptyList() else listOf<String?>("dark"), lowContrastThemes(text, background), "$message, on $background")
        }
    }

    private fun runs(vararg runs: TextRun) = RichTextValue.Runs(runs.toList())

    @Test
    fun `a small word inside large text needs the contrast of small text`() {
        val value = runs(TextRun("Large "), TextRun("small", size = 36.0))
        assertReadable(false, TextPayload(value = value, size = 60.0, color = grey), "a small grey word")
    }

    @Test
    fun `a large word inside small text needs only the contrast of large text`() {
        val value = runs(TextRun("Large ", size = 60.0, color = grey), TextRun("small"))
        assertReadable(true, TextPayload(value = value, size = 36.0, color = white), "a large grey word")
    }

    @Test
    fun `text is bold at the weight that it is drawn at`() {
        fun text(weight: Int, axis: Double, value: RichTextValue = RichTextValue.Plain("Label")) =
            TextPayload(value = value, font = "Fredoka", size = 40.0, color = grey, weight = weight, axes = mapOf("wght" to axis))
        assertReadable(true, text(weight = 400, axis = 700.0), "drawn bold")
        assertReadable(false, text(weight = 700, axis = 400.0), "drawn regular")
        assertReadable(true, text(weight = 400, axis = 400.0, value = runs(TextRun("Label", axes = mapOf("wght" to 700.0)))), "a word drawn bold")
    }

    @Test
    fun `a weight axis that the font does not have does not count`() {
        fun text(font: String, weight: Int, axis: Double) =
            TextPayload(value = RichTextValue.Plain("Label"), font = font, size = 40.0, color = grey, weight = weight, axes = mapOf("wght" to axis))
        for (font in listOf("Nanum Pen Script", "Not In This Deck")) {
            assertReadable(false, text(font, weight = 400, axis = 700.0), "regular $font")
        }
        assertReadable(true, text("Not In This Deck", weight = 700, axis = 400.0), "bold in a font that is not known")
        val word = TextRun("Label", font = "Nanum Pen Script", axes = mapOf("wght" to 700.0))
        assertReadable(false, TextPayload(value = runs(word), font = "Fredoka", size = 40.0, color = grey, weight = 400), "a word in another font")
    }

    @Test
    fun `text is not bold in a font that has no bold`() {
        // Nanum Pen Script has only the weight 400, and Fredoka has all of them up to 700.
        fun text(font: String, value: RichTextValue, weight: Int = 700) = TextPayload(value = value, font = font, size = 40.0, color = grey, weight = weight)
        assertReadable(false, text("Nanum Pen Script", RichTextValue.Plain("Label")), "plain text")
        assertReadable(false, text("Fredoka", runs(TextRun("Label", font = "Nanum Pen Script", weight = 700)), weight = 400), "a word with a font and a weight")
        assertReadable(false, text("Nanum Pen Script", runs(TextRun("Label", font = "Fredoka"))), "a word takes the weight that its text is drawn at")
        assertReadable(true, text("Fredoka", RichTextValue.Plain("Label")), "text in a font that has a bold")
    }

    @Test
    fun `each theme is checked at the weight that its style draws`() {
        fun theme(axis: Double) =
            DeckThemeSpec(preset = "stageDark", typography = mapOf("body" to TextStyleOverride(font = "Fredoka", size = 40.0, weight = 400, axes = mapOf("wght" to axis))))
        val text = TextPayload(value = RichTextValue.Plain("Label"), style = "body", color = grey)
        for (background in backgrounds) {
            assertEquals(listOf<String?>("regular"), lowContrastThemes(text, background, mapOf("bold" to theme(700.0), "regular" to theme(400.0))))
        }
    }
}

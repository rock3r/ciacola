package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** The card that Studio stores at the first edit draws the same as the default card of code without a surface. */
class StoredCodeCardTest {

    /** What Studio stores. A change of the default card must change this too, and must not change stored decks. */
    private val stored = SurfaceSpec(
        fill = Fill.Solid("codeBackground"),
        stroke = StrokeSpec(color = "border", width = 2.0),
        cornerRadius = 40.0,
        padding = PaddingSpec(72.0),
    )

    /** Inside the left edge of the card, below its corner. The text starts further to the right. */
    private val inside = 115 to 140

    /** Outside a corner with a radius of 40, and inside one with a radius of 8. */
    private val corner = 105 to 65

    private fun deck(surface: SurfaceSpec?, vararg builds: Build) = DeckDocument(
        id = "stored-code-card",
        stage = compactStage(800, 480),
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark"), "light" to DeckThemeSpec(preset = "keynoteLight")),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#FF00FF"),
                beats = List(1 + builds.size) { BeatSpec() },
                nodes = listOf(
                    NodeSpec(
                        id = "code",
                        frame = FrameSpec(100.0, 60.0, 600.0, 360.0),
                        code = CodePayload(value = "val a = 1", surface = surface),
                        builds = builds.toList(),
                    ),
                ),
            ),
        ),
    )

    private fun config(theme: String) = DocumentRenderConfig(themeName = theme, fontsDir = bundledFontsDirPath())

    private fun <T> stage(surface: SurfaceSpec?, theme: String, vararg builds: Build, block: (DocumentStageHarness) -> T): T =
        DocumentStageHarness(deck(surface, *builds), initialConfig = config(theme)).use(block)

    private fun RenderedFrame.at(point: Pair<Int, Int>): Color = pixelColor(point.first, point.second)

    /** The pixels across the left border of the card. */
    private fun RenderedFrame.border(): List<Color> = (96..110).map { pixelColor(it, 140) }

    @Test
    fun `the stored card draws the default card in both presets`() {
        for (theme in listOf("dark", "light")) {
            val default = stage(null, theme) { it.renderCurrent() }
            val card = stage(stored, theme) { it.renderCurrent() }
            assertNotEquals(Color.Magenta, default.at(inside), "$theme draws a card")
            assertEquals(0, diffFrames(default, card).differingPixels, theme)
        }
    }

    @Test
    fun `a radius edit keeps the background and the border in both presets`() {
        for (theme in listOf("dark", "light")) {
            val default = stage(null, theme) { it.renderCurrent() }
            val edited = stage(stored.copy(cornerRadius = 8.0), theme) { it.renderCurrent() }
            assertEquals(default.at(inside), edited.at(inside), "$theme background")
            assertEquals(default.border(), edited.border(), "$theme border")
            assertTrue(edited.border().any { it != Color.Magenta && it != edited.at(inside) }, "$theme has a border")
            assertEquals(Color.Magenta, default.at(corner), "$theme default corner")
            assertEquals(default.at(inside), edited.at(corner), "$theme edited corner")
        }
    }

    @Test
    fun `the stored card follows a switch from dark to light`() {
        val edited = stored.copy(cornerRadius = 8.0)
        val (dark, light) = stage(edited, "dark") { h ->
            val before = h.renderCurrent()
            h.config = config("light")
            before to h.settle(4)
        }
        val default = stage(null, "light") { it.renderCurrent() }
        assertNotEquals(dark.border(), light.border(), "the two presets differ")
        assertEquals(default.at(inside), light.at(inside), "background")
        assertEquals(default.border(), light.border(), "border")
    }

    @Test
    fun `code keeps a card along a change that stores it`() {
        val set = """{"code":{"surface":{"fill":"codeBackground","stroke":{"color":"border","width":2},"cornerRadius":8,"padding":72}}}"""
        val change = Build.Change(beat = 1, durationMs = 1000, curve = Curve.Linear, set = Json.parseToJsonElement(set).jsonObject)
        stage(null, "dark", change) { h ->
            val from = h.valueStateIndex(0, 0)
            val start = h.seekSegment(from, 0f)
            for (t in listOf(0f, 0.4f, 0.5f, 0.6f, 1f)) {
                val frame = h.seekSegment(from, t)
                assertEquals(start.at(inside), frame.at(inside), "background at $t")
                assertEquals(start.border(), frame.border(), "border at $t")
            }
            assertEquals(Color.Magenta, h.seekSegment(from, 0.4f).at(corner), "the default corner before the middle")
            assertEquals(start.at(inside), h.seekSegment(from, 0.6f).at(corner), "the new corner after the middle")
        }
    }

    @Test
    fun `on a slide whose palette sets the border the drawn colour is stored and stays`() {
        fun withPalette(surface: SurfaceSpec?) = deck(surface).let { deck ->
            deck.copy(
                palettes = mapOf("own" to SlidePaletteSpec(border = "#FF0000")),
                slides = deck.slides.map { it.copy(palette = "own") },
            )
        }
        fun draw(surface: SurfaceSpec?, theme: String) =
            DocumentStageHarness(withPalette(surface), initialConfig = config(theme)).use { it.renderCurrent() }

        val literal = stored.copy(stroke = StrokeSpec(color = "#2B3345", width = 2.0))
        val default = draw(null, "dark")
        assertEquals(0, diffFrames(default, draw(literal, "dark")).differingPixels, "the colour draws the default card")
        assertNotEquals(default.border(), draw(stored, "dark").border(), "the name follows the palette")
        val light = draw(literal, "light")
        assertNotEquals(draw(null, "light").border(), light.border(), "the stored colour does not follow the theme")
        assertEquals(draw(null, "light").at(inside), light.at(inside), "the background is still a name")
    }
}

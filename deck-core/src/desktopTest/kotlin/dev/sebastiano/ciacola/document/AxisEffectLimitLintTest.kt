package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.ClasspathFontResourceLoader
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.core.fonts.SystemFontLookup
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A `weightPulse` on text that is already at the end of the font's axis moves nothing. Fredoka goes from 300 to 700. */
class AxisEffectLimitLintTest {

    private fun pulse(vararg args: Pair<String, JsonPrimitive>, channels: Map<String, MotionChannelSpec> = emptyMap()) =
        Build.Emphasis(beat = 1, effect = EmphasisPresetDeclarations.WEIGHT_PULSE, args = mapOf(*args), channels = channels)

    private fun plain(weight: Int? = null, axes: Map<String, Double> = emptyMap(), style: String? = null) =
        TextPayload(value = RichTextValue.Plain("Hello"), style = style, font = "Fredoka", weight = weight, axes = axes)

    private fun runs(vararg runs: TextRun, weight: Int? = null) =
        TextPayload(value = RichTextValue.Runs(runs.toList()), font = "Fredoka", weight = weight)

    private fun issues(
        text: TextPayload,
        vararg builds: Build = arrayOf(pulse()),
        themes: Map<String, DeckThemeSpec> = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
    ): List<DocumentIssue> {
        val node = NodeSpec(id = "title", frame = FrameSpec(100.0, 100.0, 1200.0, 200.0), text = text, builds = builds.toList())
        val document = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "axis-limit",
            defaultTheme = "dark",
            themes = themes,
            fonts = listOf(BundledFontCatalog.Fredoka) + BundledFontCatalog.Montserrat + BundledFontCatalog.Inter,
            slides = listOf(SlideSpec(id = "s0", nodes = listOf(node))),
        )
        val fontsDir = listOf(File("deck/src/desktopMain/resources/fonts"), File("../deck/src/desktopMain/resources/fonts"))
            .first { it.isDirectory }
        val resolver = DeckFontResolver(
            declarations = document.fonts,
            resourceLoader = ClasspathFontResourceLoader(fallbackDirectories = listOf(fontsDir)),
            systemFontLookup = SystemFontLookup { null },
        )
        return DeckFontAxisLint.validateAxisEffects(document, resolver)
    }

    private fun codes(text: TextPayload, vararg builds: Build = arrayOf(pulse())) = issues(text, *builds).map { it.code }

    private val atLimit = listOf(AxisEffectLimitLint.CODE)

    @Test
    fun `a pulse of text at the maximum weight gets a warning`() {
        val issue = issues(plain(weight = 700)).single()
        assertEquals(AxisEffectLimitLint.CODE, issue.code)
        assertEquals("s0/title", issue.address)
        assertEquals(IssueSeverity.LintWarning, issue.severity)
        assertEquals(
            "Build 1 of 'title' plays 'weightPulse', which drives font axis 'wght', but the text is already at the font's maximum " +
                "for it, so the text does not move. Give the text a lower value, or set a negative 'amount'.",
            issue.message,
        )
        assertEquals(atLimit, codes(plain(weight = 900)), "the font draws 900 as 700")
    }

    @Test
    fun `a pulse with room to move gets no warning`() {
        assertEquals(emptyList(), codes(plain(weight = 400)))
        assertEquals(emptyList(), codes(plain(weight = 650)))
        assertEquals(emptyList(), codes(plain(weight = 700), pulse("amount" to JsonPrimitive(0))), "the author turned it off")
        val wave = Build.Emphasis(beat = 1, effect = MotionPresetDeclarations.AXIS_WAVE)
        assertEquals(emptyList(), codes(plain(weight = 700), wave), "a wave also swings down")
    }

    @Test
    fun `a negative amount stops at the minimum`() {
        val down = pulse("amount" to JsonPrimitive(-200))
        assertEquals(emptyList(), codes(plain(weight = 700), down))
        val message = issues(plain(weight = 300), down).single().message
        assertTrue("already at the font's minimum" in message && "a higher value, or set a positive 'amount'" in message, message)
    }

    @Test
    fun `the weight comes from the runs, the axes and the text style`() {
        val bold = TextRun(text = "bold", weight = 700)
        assertEquals(atLimit, codes(runs(bold, TextRun(text = " "), weight = 400)), "only a space is lighter")
        assertEquals(emptyList(), codes(runs(bold, TextRun(text = "light"), weight = 400)), "a part can move")
        assertEquals(atLimit, codes(plain(weight = 400, axes = mapOf("wght" to 700.0))))
        assertEquals(atLimit, codes(plain(style = "title")), "a title is bold by default")
        assertEquals(emptyList(), codes(plain(style = "body")))
        val boldBody = DeckThemeSpec(preset = "stageDark", typography = mapOf("body" to TextStyleOverride(weight = 700)))
        assertEquals(atLimit, issues(plain(style = "body"), themes = mapOf("dark" to boldBody)).map { it.code })
    }

    @Test
    fun `a run in another font starts at the weight that the font of the text draws`() {
        // Fredoka draws 900 as 700, and Montserrat goes up to 900.
        val montserrat = TextRun(text = "wide", font = "Montserrat")
        assertEquals(emptyList(), codes(runs(montserrat, weight = 900)), "the run starts at 700")
        assertEquals(atLimit, codes(runs(montserrat.copy(weight = 900), weight = 900)))
    }

    @Test
    fun `another axis has its own limits`() {
        val wide = pulse("axis" to JsonPrimitive("wdth"), "amount" to JsonPrimitive(20))
        assertEquals(emptyList(), codes(plain(weight = 700), wide))
        assertEquals(atLimit, codes(plain(weight = 400, axes = mapOf("wdth" to 125.0)), wide))
    }

    @Test
    fun `a change before the pulse counts`() {
        val toBold = Build.Change(beat = 1, set = JsonObject(mapOf("text" to JsonObject(mapOf("weight" to JsonPrimitive(700))))))
        assertEquals(atLimit, codes(plain(weight = 400), toBold, pulse().copy(beat = 2)))
        assertEquals(emptyList(), codes(plain(weight = 400), pulse(), toBold.copy(beat = 2)))
    }

    @Test
    fun `channels of the author decide what still moves`() {
        val rotation = mapOf(MotionChannelNames.ROTATION to MotionChannelSpec(from = -10.0, to = 0.0))
        val message = issues(plain(weight = 700), pulse(channels = rotation)).single().message
        assertTrue("only the rest of the animation plays" in message, message)
        val lighter = mapOf(MotionChannelNames.axis("wght") to MotionChannelSpec(from = -200.0, to = 0.0))
        assertEquals(emptyList(), codes(plain(weight = 700), pulse(channels = lighter)), "the channel replaces the pulse")
    }

    @Test
    fun `a font without the axis keeps its own warning`() {
        val inter = plain(weight = 700).copy(font = "Inter")
        assertEquals(listOf(DeckFontAxisLint.CODE_AXIS_EFFECT_STATIC_FONT), codes(inter))
    }
}

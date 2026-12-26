package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.TextStyleOverride
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Paste leaves out the effects that only move a font axis when the font of the target does not have
 * that axis. They would take a place in the step and show nothing.
 */
class PastedAxisEffectsTest {

    private val wght = VariationAxisRange(tag = "wght", minValue = 100f, defaultValue = 400f, maxValue = 900f)
    private val wdth = VariationAxisRange(tag = "wdth", minValue = 75f, defaultValue = 100f, maxValue = 125f)

    /** Knows a variable font and a static one. The axes of every other font are unknown, as in Studio. */
    private val catalog = object : FontAxisCatalog {
        override fun axesFor(familyName: String?, italic: Boolean) = knownAxesFor(familyName, italic).orEmpty()

        override fun knownAxesFor(familyName: String?, italic: Boolean): List<VariationAxisRange>? = when (familyName) {
            VARIABLE -> listOf(wght)
            WIDTH_ONLY -> listOf(wdth)
            STATIC -> emptyList()
            else -> null
        }
    }

    private val pulse = Build.Emphasis(beat = 1, effect = "weightPulse")
    private val wave = Build.Emphasis(beat = 2, effect = "axisWave")
    private val dissolve = Build.Enter(beat = 1, effect = "dissolve")

    private fun text(font: String?, vararg builds: Build, style: String? = null) = NodeSpec(
        id = "target",
        frame = FrameSpec(0.0, 0.0, 400.0, 100.0),
        text = TextPayload(RichTextValue.Plain("Hello"), font = font, style = style),
        builds = builds.toList(),
    )

    private fun deck(target: NodeSpec, vararg others: NodeSpec) = DeckDocument(
        id = "paste-axis",
        defaultTheme = "light",
        themes = mapOf(
            "light" to DeckThemeSpec(preset = "stageDark", typography = mapOf("title" to TextStyleOverride(font = VARIABLE))),
            "dark" to DeckThemeSpec(preset = "stageDark", typography = mapOf("title" to TextStyleOverride(font = STATIC))),
        ),
        slides = listOf(SlideSpec(id = "s", beats = List(4) { BeatSpec() }, nodes = listOf(target) + others)),
    )

    private fun paste(target: NodeSpec, vararg copied: Build, themeName: String? = null): Pair<List<Build>, BuildPasteResult> {
        val (doc, result) = DocumentTimelineBuildClipboard.paste(
            deck(target), "s", "target", CopiedBuilds("s", "source", copied.toList()), themeName = themeName, catalog = catalog,
        )
        return doc.slides.single().nodes.first().builds to result
    }

    private fun fontChange(beat: Int, font: String) =
        Build.Change(beat = beat, set = buildJsonObject { put("text", buildJsonObject { put("font", font) }) })

    @Test
    fun `a static font leaves both effects out and keeps the target's own animations`() {
        val target = text(STATIC, Build.Enter(beat = 1, effect = "rise"))
        val before = deck(target)
        val (after, result) = DocumentTimelineBuildClipboard.paste(
            before, "s", "target", CopiedBuilds("s", "source", listOf(pulse, wave)), catalog = catalog,
        )
        assertSame(before, after, "nothing was pasted, so nothing was replaced")
        assertEquals(BuildPasteResult(0, listOf(PULSE_REASON, WAVE_REASON)), result)
    }

    @Test
    fun `a variable font keeps both effects`() {
        assertEquals(listOf<Build>(pulse, wave) to BuildPasteResult(2, emptyList()), paste(text(VARIABLE), pulse, wave))
    }

    @Test
    fun `a font with unknown axes keeps both effects`() {
        for (font in listOf("Not Declared", null)) {
            assertEquals(listOf<Build>(pulse, wave) to BuildPasteResult(2, emptyList()), paste(text(font), pulse, wave), "font $font")
        }
    }

    @Test
    fun `one part of the text in a variable font keeps the effect`() {
        val runs = RichTextValue.Runs(listOf(TextRun("Hello "), TextRun("world", font = VARIABLE)))
        assertEquals(1, paste(text(STATIC).copy(text = TextPayload(runs, font = STATIC)), pulse).second.pasted)
    }

    @Test
    fun `the other animations of the copy land without them`() {
        val target = text(STATIC, Build.Enter(beat = 1, effect = "rise"))
        val (builds, result) = paste(target, dissolve, pulse, wave)
        assertEquals(listOf<Build>(dissolve), builds)
        assertEquals(BuildPasteResult(1, listOf(PULSE_REASON, WAVE_REASON)), result)
    }

    @Test
    fun `an effect that also moves the text stays on a static font`() {
        val rise = Build.Enter(beat = 1, effect = "axisRise")
        val turning = pulse.copy(channels = mapOf("rotation" to MotionChannelSpec(from = 8.0, to = 0.0)))
        assertEquals(listOf(rise, turning), paste(text(STATIC), rise, turning).first)
        val stronger = pulse.copy(channels = mapOf("axis.wght" to MotionChannelSpec(from = 0.0, to = 300.0)))
        assertEquals(BuildPasteResult(0, listOf(PULSE_REASON)), paste(text(STATIC), stronger).second)
    }

    @Test
    fun `the axis that the animation names counts`() {
        val width = pulse.copy(args = mapOf("axis" to JsonPrimitive("wdth")))
        assertEquals(1, paste(text(WIDTH_ONLY), width).second.pasted)
        assertEquals(0, paste(text(VARIABLE), width).second.pasted)
        assertEquals(0, paste(text(WIDTH_ONLY), pulse).second.pasted)
    }

    @Test
    fun `the font on the step where the animation plays counts`() {
        val toVariable = fontChange(beat = 2, font = VARIABLE)
        assertEquals(listOf(toVariable, wave) to BuildPasteResult(1, listOf(PULSE_REASON)), paste(text(STATIC, toVariable), pulse, wave))
        val toStatic = fontChange(beat = 2, font = STATIC)
        assertEquals(listOf(toStatic, pulse) to BuildPasteResult(1, listOf(WAVE_REASON)), paste(text(VARIABLE, toStatic), pulse, wave))
    }

    @Test
    fun `an animation that moves up to before the change of font is checked again`() {
        // The two places on step 2 are before and after the Change. Without the pulse, the wave takes the first one.
        val target = text(STATIC, wave.copy(effect = "shake"), fontChange(beat = 2, font = VARIABLE), wave.copy(effect = "spin"))
        val (_, result) = paste(target, pulse.copy(beat = 2), wave)
        assertEquals(BuildPasteResult(0, listOf(PULSE_REASON, WAVE_REASON)), result)
    }

    @Test
    fun `the font of the theme that is shown counts`() {
        assertEquals(1, paste(text(null, style = "title"), pulse, themeName = "light").second.pasted)
        assertEquals(0, paste(text(null, style = "title"), pulse, themeName = "dark").second.pasted)
    }

    @Test
    fun `the paste command asks the fonts of the deck`() {
        val target = text(STATIC, Build.Enter(beat = 1, effect = "rise"))
        val document = deck(target, text(VARIABLE, dissolve, pulse).copy(id = "source"))
        val controller = DocumentTimelineController(store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded))
        controller.fontAxisCatalog = catalog
        controller.updatePresentedLocation("s", 0, 0)
        controller.selectTracksForNode("s", "source")
        assertTrue(controller.copyBuildsOfInspectedNode())
        controller.selectTracksForNode("s", "target")
        assertEquals(BuildPasteResult(1, listOf(PULSE_REASON)), controller.pasteBuildsOntoInspectedNode())
        assertEquals(listOf<Build>(dissolve), controller.store.document.slides.single().nodes.first().builds)
    }

    private companion object {
        const val VARIABLE = "Variable Sans"
        const val WIDTH_ONLY = "Wide Sans"
        const val STATIC = "Static Serif"
        const val PULSE_REASON = "'weightPulse' is only for variable fonts"
        const val WAVE_REASON = "'axisWave' is only for variable fonts"
    }
}

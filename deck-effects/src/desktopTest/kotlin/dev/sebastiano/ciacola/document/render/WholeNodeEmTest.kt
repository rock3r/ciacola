package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

/** What 1 em is, and which piece is which, when a motion preset plays on whole nodes and on children. */
class WholeNodeEmTest {

    private val stage = Size(1920f, 1080f)

    private fun evaluate(node: NodeSpec, beat: Int, tMs: Float, density: Float = 1f): EvaluatedNodeFrame {
        val doc = DeckDocument(
            id = "whole-node-em",
            themes = mapOf("t" to DeckThemeSpec(typography = mapOf("quote" to TextStyleOverride(size = 60.0)))),
            defaultTheme = "t",
            slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))),
        )
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = node,
            slide = doc.slides[0],
            clock = DeckClock(if (beat == 0) DocSegment.Entrance("s0") else DocSegment.Beat("s0", 0), t = tMs, effMs = 400f),
            segmentPlan = SegmentPlanner.planSegment(doc, "s0", beat = beat),
            stageSize = stage,
            densityValue = density,
            colorResolver = DocumentColorResolver(themeSpec = doc.themes["t"], baseTheme = resolveDeckTheme(doc, "t")),
            reducedMotion = false,
        )
    }

    /** The upward `rise` offset a quarter of the way into the entrance. */
    private fun riseOffset(text: TextPayload, frame: FrameSpec, density: Float = 1f): Float {
        val rise = Build.Enter(beat = 0, effect = "rise", durationMs = 400)
        return evaluate(NodeSpec(id = "n", frame = frame, text = text, builds = listOf(rise)), beat = 0, tMs = 100f, density)
            .layerState.translationY
    }

    @Test
    fun `a whole text box moves by its font size, not by the height of the stage`() {
        // 48 is one line of 40 px text, so the frame height gives an em of 40.
        val oneLine = riseOffset(TextPayload(RichTextValue.Plain("Hi"), size = 40.0), FrameSpec(x = 0.0, y = 0.0, w = 480.0, h = 48.0))
        assertTrue(oneLine > 0f, "rise must still be moving, got $oneLine")
        val noHeight = FrameSpec(x = 0.0, y = 0.0, w = 480.0)

        val box = riseOffset(TextPayload(RichTextValue.Plain("Hi"), size = 40.0, layout = TextLayouts.BOX), noHeight)
        assertEquals(oneLine, box, 0.01f, "text box with its own size")
        val area = riseOffset(TextPayload(RichTextValue.Plain("Hi"), size = 40.0), noHeight)
        assertEquals(oneLine, area, 0.01f, "text without a frame height")
        val themed = riseOffset(TextPayload(RichTextValue.Plain("Hi"), style = "quote"), noHeight)
        assertEquals(oneLine * 1.5f, themed, 0.01f, "text sized by its theme role")
    }

    @Test
    fun `a base theme size scales with the density, an authored one does not`() {
        val frame = FrameSpec(x = 0.0, y = 0.0, w = 480.0)
        val body = TextPayload(RichTextValue.Plain("Hi"), style = "body")
        assertEquals(riseOffset(body, frame) * 2f, riseOffset(body, frame, density = 2f), 0.01f)
        val authored = body.copy(size = 40.0)
        assertEquals(riseOffset(authored, frame), riseOffset(authored, frame, density = 2f), 0.01f)
    }

    private fun waveOffsets(phasePerPiece: Double): List<Float> {
        val children = List(3) { NodeSpec(id = "c$it", text = TextPayload(RichTextValue.Plain("Item"), size = 40.0)) }
        val wave = Build.Emphasis(
            beat = 1,
            effect = "wave",
            by = DeliveryBy.Child,
            stagger = Stagger(ms = 0),
            durationMs = 400,
            curve = Curve.Linear,
            args = mapOf("phasePerPiece" to JsonPrimitive(phasePerPiece)),
        )
        val list = NodeSpec(
            id = "list",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 480.0),
            column = ContainerPayload(children = children),
            builds = listOf(wave),
        )
        val deliveries = evaluate(list, beat = 1, tMs = 130f).childDeliveries
        return children.map { deliveries.getValue(it.id).layerState.translationY }
    }

    @Test
    fun `a wave by child gives each child its own phase`() {
        val inStep = waveOffsets(phasePerPiece = 0.0)
        assertEquals(inStep[0], inStep[1], 0.001f, "no phase keeps the children in step")

        val travelling = waveOffsets(phasePerPiece = 0.25)
        assertTrue(travelling.max() - travelling.min() > 1f, "children must be out of step, got $travelling")
    }

    @Test
    fun `text children move by their own font size`() {
        // The default amplitude is 0.18 em, and the children's em is 40 px.
        val offsets = waveOffsets(phasePerPiece = 0.25)
        assertTrue(offsets.all { abs(it) <= 0.18f * 40f + 0.01f }, "offsets must stay within 0.18 em, got $offsets")
        assertTrue(offsets.any { abs(it) > 1f }, "the wave must still move the children, got $offsets")
    }
}

package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CURRENT_DECK_FORMAT_VERSION
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Several builds of one element on one step, and changes on curves that go past their end. */
class SameStepBuildsRenderTest {

    /** Motion paths are measured with Skia. Until its library is loaded, every path is empty. */
    @BeforeTest
    fun loadSkia() = MagicTextV2TestSupport.ensureComposeRegistered()

    private fun doc(node: NodeSpec) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "same-step",
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s0", beats = List(2) { BeatSpec() }, nodes = listOf(node))),
    )

    private fun box(vararg builds: Build) = NodeSpec(
        id = "n",
        frame = FrameSpec(100.0, 100.0, 200.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun text(vararg builds: Build) = NodeSpec(
        id = "n",
        frame = FrameSpec(100.0, 100.0, 800.0, 200.0),
        text = TextPayload(RichTextValue.Plain("one two")),
        builds = builds.toList(),
    )

    private fun plan(node: NodeSpec): SegmentPlan = SegmentPlanner.planSegment(doc(node), "s0", beat = 1)

    /** [node] at [t] of the step from build step 0 to build step 1. */
    private fun frame(node: NodeSpec, t: Float): EvaluatedNodeFrame {
        val d = doc(node)
        val plan = plan(node)
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = node,
            slide = d.slides.single(),
            clock = DeckClock(DocSegment.Beat("s0", fromBeat = 0), t = t, effMs = plan.segmentMs.toFloat()),
            segmentPlan = plan,
            stageSize = Size(1920f, 1080f),
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = d.themes["t"], baseTheme = resolveDeckTheme(d, "t")),
            reducedMotion = false,
        )
    }

    @Test
    fun `an exit shows before an enter on the same step`() {
        val node = box(
            Build.Exit(beat = 1, effect = "dissolve", durationMs = 400),
            Build.Enter(beat = 1, effect = "dissolve", durationMs = 400),
            Build.Enter(beat = 0, effect = "dissolve", durationMs = 400),
        )
        assertEquals(1f, frame(node, 0f).layerState.alpha, 0.001f, "in place as the step starts")
        val leaving = frame(node, 200f).layerState.alpha
        assertTrue(leaving in 0.05f..0.95f, "fades out during the exit: $leaving")
        assertEquals(0f, frame(node, 400f).layerState.alpha, 0.001f, "gone between the two builds")
        val returning = frame(node, 600f).layerState.alpha
        assertTrue(returning in 0.05f..0.95f, "fades in during the enter: $returning")
        assertEquals(1f, frame(node, 800f).layerState.alpha, 0.001f)
    }

    @Test
    fun `a hidden element stays hidden through an exit before its enter`() {
        val node = box(
            Build.Exit(beat = 1, effect = "dissolve", durationMs = 400),
            Build.Enter(beat = 1, effect = "dissolve", durationMs = 400),
        )
        for (t in listOf(0f, 200f, 399f)) assertEquals(0f, frame(node, t).layerState.alpha, 0.001f, "at $t")
    }

    @Test
    fun `an instant enter after an exit shows at the very end of the step`() {
        val node = box(
            Build.Exit(beat = 1, effect = "dissolve", durationMs = 400),
            Build.Enter(beat = 1, effect = "appear", durationMs = 0),
            Build.Enter(beat = 0, effect = "dissolve", durationMs = 400),
        )
        assertEquals(400, plan(node).segmentMs)
        assertEquals(1f, frame(node, 400f).layerState.alpha, 0.001f)
    }

    @Test
    fun `text that changes after it left by word stays hidden`() {
        val node = text(
            Build.Exit(beat = 1, effect = "dissolve", by = DeliveryBy.Word, durationMs = 300),
            Build.Change(beat = 1, set = textPatch("three four"), durationMs = 400),
        )
        assertEquals(1f, frame(node, 100f).layerState.alpha, 0.001f, "the words themselves fade")
        val changing = frame(node, 500f)
        assertTrue(changing.textState is DocumentTextRenderState.Morph, "the text changes at 500")
        assertEquals(0f, changing.layerState.alpha, 0.001f)
    }

    @Test
    fun `text that changes before it enters by word stays hidden`() {
        val node = text(
            Build.Change(beat = 1, set = textPatch("three four"), durationMs = 400),
            Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Word, durationMs = 300),
        )
        assertEquals(0f, frame(node, 200f).layerState.alpha, 0.001f)
        assertEquals(1f, frame(node, 550f).layerState.alpha, 0.001f, "the words themselves fade in")
    }

    /** The largest x [node] is drawn at during the step. */
    private fun furthestX(node: NodeSpec): Double = (0 until plan(node).segmentMs step 5).maxOf { t ->
        val f = frame(node, t.toFloat())
        f.resolvedNode.frame!!.x!! + f.motionPathDelta.x
    }

    @Test
    fun `a box on a motion path does not leave the path just before its end`() {
        for (curve in listOf(null, Curve.EaseInOut, Curve.Linear)) {
            val node = box(Build.Change(beat = 1, set = xPatch(500), path = "M 0 0 L 400 0", durationMs = 4_000, curve = curve))
            val start = node.frame!!.x!!
            // The curve gets to 1 in the last millisecond or two, so look at every 50th of a millisecond.
            for (step in 1..250) {
                val t = 4_000f - step / 50f
                val f = frame(node, t)
                val x = f.resolvedNode.frame!!.x!! + f.motionPathDelta.x
                assertTrue(x in start..start + 400.01, "with $curve the box is at $x after $t ms")
            }
        }
    }

    @Test
    fun `a change on a bouncy spring goes past its target and comes back`() {
        val node = box(Build.Change(beat = 1, set = xPatch(500), curve = bouncy))
        val furthest = furthestX(node)
        assertTrue(furthest > 550.0, "goes past 500: $furthest")
        assertEquals(500.0, frame(node, plan(node).segmentMs.toFloat()).resolvedNode.frame!!.x)
    }

    @Test
    fun `a bouncy spring along a motion path does not jump by the path's length`() {
        val node = box(Build.Change(beat = 1, set = xPatch(500), path = "M 0 0 L 400 0", curve = bouncy))
        val furthest = furthestX(node)
        assertTrue(furthest in 495.0..501.0, "stops at the end of the path: $furthest")
    }

    private val bouncy = Curve.Spring(damping = 0.3, stiffness = 200.0)

    private fun textPatch(value: String) = JsonObject(mapOf("text" to JsonObject(mapOf("value" to JsonPrimitive(value)))))

    private fun xPatch(x: Int) = JsonObject(mapOf("frame" to JsonObject(mapOf("x" to JsonPrimitive(x)))))
}

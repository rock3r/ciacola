package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurveEvaluator
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/** A build without a curve moves as it always did, and the curve that Studio shows for it is the one it plays. */
class ShownCurveIsPlayedTest {

    private val box = NodeSpec(id = "n", frame = FrameSpec(0.0, 0.0, 80.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))
    private val lens = box.copy(shape = null, loupe = LoupePayload(target = "other", mode = LoupeModes.GLASS))

    private fun deck(node: NodeSpec, build: Build) = DeckDocument(
        id = "d",
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node.copy(builds = listOf(build))))),
    )

    private fun plan(deck: DeckDocument): SegmentPlan = SegmentPlanner.planSegment(deck, "s", beat = 1)

    private fun frame(deck: DeckDocument, t: Float): EvaluatedNodeFrame {
        val slide = deck.slides.single()
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = slide.nodes.single(),
            slide = slide,
            clock = DeckClock(DocSegment.Beat("s", 0), t = t, effMs = 1000f),
            segmentPlan = plan(deck),
            stageSize = Size(400f, 240f),
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = deck.themes["t"], baseTheme = resolveDeckTheme(deck, "t")),
            reducedMotion = false,
        )
    }

    /** The content effect's progress, or the scale and the fade of the layer, on some frames. */
    private fun motion(node: NodeSpec, build: Build): List<Float> = listOf(100f, 250f, 500f, 750f, 900f).flatMap { t ->
        val frame = frame(deck(node, build), t)
        frame.contentEffect?.let { listOf(it.progress) } ?: listOf(frame.layerState.scaleX, frame.layerState.alpha)
    }

    private fun assertClose(expected: List<Float>, actual: List<Float>, name: String) {
        assertEquals(expected.size, actual.size, name)
        for (i in expected.indices) assertEquals(expected[i], actual[i], 1e-3f, "$name, value $i")
    }

    private fun content(curve: Curve?): Map<String, Pair<NodeSpec, Build>> = mapOf(
        "trace" to (box to Build.Enter(beat = 1, effect = "trace", durationMs = 1000, curve = curve)),
        "sparkle" to (box to Build.Exit(beat = 1, effect = "sparkle", durationMs = 1000, curve = curve)),
        "shimmer" to (box to Build.Enter(beat = 1, effect = "shimmer", durationMs = 1000, curve = curve)),
        "sheen" to (box to Build.Emphasis(beat = 1, effect = "sheen", durationMs = 1000, curve = curve)),
        "emerge" to (lens to Build.Enter(beat = 1, effect = "emerge", durationMs = 1000, curve = curve)),
        "melt" to (lens to Build.Exit(beat = 1, effect = "melt", durationMs = 1000, curve = curve)),
    )

    private fun zoomOut(toScale: Double?, curve: Curve?): Build.Exit =
        Build.Exit(beat = 1, effect = "zoom", durationMs = 1000, args = listOfNotNull(toScale?.let { "toScale" to JsonPrimitive(it) }).toMap(), curve = curve)

    @Test
    fun `builds without a curve move as before`() {
        for ((name, case) in content(null)) assertClose(listOf(0.1f, 0.25f, 0.5f, 0.75f, 0.9f), motion(case.first, case.second), name)

        for ((toScale, curve) in listOf(3.0 to Curve.Preset("keynote.zoomBigExit"), 0.5 to Curve.EaseIn)) {
            val expected = listOf(0.1f, 0.25f, 0.5f, 0.75f, 0.9f).flatMap {
                val p = CurveEvaluator.evaluateFraction(curve, it)
                listOf(1f + (toScale.toFloat() - 1f) * p, 1f - p)
            }
            assertClose(expected, motion(box, zoomOut(toScale, null)), "zoom to $toScale")
        }
    }

    @Test
    fun `picking the shown curve changes no frame`() {
        fun shown(node: NodeSpec, build: Build): Curve = plan(deck(node, build)).tracks.single { it.nodeId == "n" }.curve
        for ((name, case) in content(null)) {
            val (node, build) = case
            assertClose(motion(node, build), motion(node, content(shown(node, build)).getValue(name).second), name)
        }
        for (toScale in listOf(null, 0.5, 1.5, 3.0)) {
            val build = zoomOut(toScale, null)
            assertClose(motion(box, build), motion(box, zoomOut(toScale, shown(box, build))), "zoom to $toScale")
        }
    }
}

package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * The surface of a container or a text that a build plays by pieces fades in with the first piece and
 * out with the last one. It does not show before the first piece starts.
 */
class PieceSurfaceFadeTest {

    private enum class Kind { Stack, Row, Column }

    private val red = SurfaceSpec(fill = Fill.Solid("#FF0000"))

    /** The builds wait 500 ms. Then two pieces of 500 ms follow each other. */
    private val stagger = Stagger(ms = 500)

    private fun enter(by: DeliveryBy, beat: Int = 1, effect: String = "dissolve", stagger: Stagger? = this.stagger) = Build.Enter(
        beat = beat, effect = effect, by = by, stagger = stagger, delayMs = 500, durationMs = 500, curve = Curve.Linear,
    )

    private fun exit(by: DeliveryBy, effect: String = "dissolve") = Build.Exit(
        beat = 1, effect = effect, by = by, stagger = stagger, delayMs = 500, durationMs = 500, curve = Curve.Linear,
    )

    private fun child(id: String, x: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x, 0.0, 40.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#0000FF")),
    )

    private fun card(vararg builds: Build, kind: Kind = Kind.Stack, surface: SurfaceSpec? = red): NodeSpec {
        val container = ContainerPayload(children = listOf(child("a", 0.0), child("b", 60.0)), surface = surface)
        return NodeSpec(
            id = "n",
            frame = FrameSpec(50.0, 50.0, 300.0, 140.0),
            stack = container.takeIf { kind == Kind.Stack },
            row = container.takeIf { kind == Kind.Row },
            column = container.takeIf { kind == Kind.Column },
            builds = builds.toList(),
        )
    }

    private fun text(vararg builds: Build) = NodeSpec(
        id = "n",
        frame = FrameSpec(50.0, 50.0, 300.0, 140.0),
        text = TextPayload(RichTextValue.Plain("One two"), size = 24.0, surface = red.copy(padding = PaddingSpec(all = 20.0))),
        builds = builds.toList(),
    )

    private fun deck(node: NodeSpec) = DeckDocument(
        id = "surfaces",
        stage = compactStage(),
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(id = "s", background = Fill.Solid("#000000"), beats = List(2) { BeatSpec() }, nodes = listOf(node)),
        ),
    )

    private fun plan(document: DeckDocument, reducedMotion: Boolean = false) =
        SegmentPlanner.planSegment(document, "s", beat = 1, reducedMotion = reducedMotion)

    /** Renders the step of [node] at each of [timesMs]. */
    private fun framesAt(node: NodeSpec, vararg timesMs: Int): List<RenderedFrame> {
        val document = deck(node)
        val lengthMs = plan(document).segmentMs.toFloat()
        return DocumentStageHarness(document).use { h ->
            timesMs.map { h.seekSegment(h.valueStateIndex(0, 0), it / lengthMs) }
        }
    }

    private fun atRest(node: NodeSpec, step: Int): RenderedFrame =
        DocumentStageHarness(deck(node)).use { it.jumpAndSettle(Storyboard.Index(0, step)) }

    /** Red of the surface near its bottom right corner, away from the children and the glyphs. */
    private fun RenderedFrame.surfaceRed() = pixelRgba(330, 170)[0]

    private fun assertAbsent(red: Int, at: String) = assertTrue(red <= 3, "$at: no surface, red is $red")
    private fun assertPartly(red: Int, at: String) = assertTrue(red in 90..165, "$at: half of the surface, red is $red")
    private fun assertFull(red: Int, at: String) = assertTrue(red >= 250, "$at: the whole surface, red is $red")

    private fun assertFadesIn(node: NodeSpec, what: String) {
        val (waiting, first, second) = framesAt(node, 250, 750, 1250).map { it.surfaceRed() }
        assertAbsent(waiting, "$what, in the delay")
        assertPartly(first, "$what, in the first slot")
        assertFull(second, "$what, in the second slot")
        assertFull(atRest(node, 1).surfaceRed(), "$what, at rest after the step")
    }

    private fun assertFadesOut(node: NodeSpec, what: String) {
        assertFull(atRest(node, 0).surfaceRed(), "$what, at rest before the step")
        val (waiting, first, last) = framesAt(node, 250, 750, 1250).map { it.surfaceRed() }
        assertFull(waiting, "$what, in the delay")
        assertFull(first, "$what, in the first slot")
        assertPartly(last, "$what, in the last slot")
    }

    @Test
    fun `the card fades in with its first child`() {
        for (kind in Kind.entries) assertFadesIn(card(enter(DeliveryBy.Child), kind = kind), "$kind")
    }

    @Test
    fun `the card fades out with its last child`() {
        for (kind in Kind.entries) assertFadesOut(card(exit(DeliveryBy.Child), kind = kind), "$kind")
    }

    @Test
    fun `the first child is the one that starts first`() {
        assertFadesIn(card(enter(DeliveryBy.Child, stagger = Stagger(ms = 500, reverse = true))), "reversed")
        val manual = Stagger(manual = mapOf("a" to 500, "b" to 0))
        assertFadesIn(card(enter(DeliveryBy.Child, stagger = manual)), "set by hand")
    }

    @Test
    fun `the border of the card fades with it`() {
        val border = SurfaceSpec(stroke = StrokeSpec(color = "#FF0000", width = 10.0))
        val (waiting, first, second) = framesAt(card(enter(DeliveryBy.Child), surface = border), 250, 750, 1250).map { it.pixelRgba(200, 185)[0] }
        assertAbsent(waiting, "border, in the delay")
        assertPartly(first, "border, in the first slot")
        assertFull(second, "border, in the second slot")
    }

    @Test
    fun `the surface of a text fades with its words`() {
        assertFadesIn(text(enter(DeliveryBy.Word)), "text")
        assertFadesOut(text(exit(DeliveryBy.Word)), "text")
    }

    @Test
    fun `the surface of a typed text shows when the typing starts`() {
        val node = text(enter(DeliveryBy.Whole, effect = "keyboard", stagger = null))
        val (waiting, typing) = framesAt(node, 250, 600).map { it.surfaceRed() }
        assertAbsent(waiting, "in the delay")
        assertFull(typing, "while the text is typed")
    }

    @Test
    fun `the surface fades the same way in a backward step`() {
        DocumentStageHarness(deck(card(enter(DeliveryBy.Child))), initialIndex = Storyboard.Index(0, 1)).use { h ->
            val (frames, _) = h.advanceAndCaptureMultiple(AdvanceDirection.Backward, listOf(1f / 6f, 0.5f, 5f / 6f))
            assertAbsent(frames.getValue(1f / 6f).surfaceRed(), "backward, in the delay")
            assertPartly(frames.getValue(0.5f).surfaceRed(), "backward, in the first slot")
            assertFull(frames.getValue(5f / 6f).surfaceRed(), "backward, in the second slot")
        }
    }

    @Test
    fun `the fade of the surface does not dim the children`() {
        val black = SurfaceSpec(fill = Fill.Solid("#000000"))
        val withSurface = framesAt(card(enter(DeliveryBy.Child), surface = black), 750).single().pixelRgba(70, 70)[2]
        val without = framesAt(card(enter(DeliveryBy.Child), surface = null), 750).single().pixelRgba(70, 70)[2]
        assertTrue(without in 40..215, "the child is partly there, blue is $without")
        assertTrue(abs(withSurface - without) <= 2, "blue is $withSurface on the surface and $without without it")
    }

    @Test
    fun `a card that enters whole still fades as one`() {
        val (waiting, half) = framesAt(card(enter(DeliveryBy.Whole, stagger = null)), 250, 750)
        assertAbsent(waiting.surfaceRed(), "whole, in the delay")
        assertPartly(half.surfaceRed(), "whole, halfway")
        val child = half.pixelRgba(70, 70)
        assertTrue(child[0] <= 3 && child[2] in 90..165, "the card does not show through its child: ${child.toList()}")
    }

    @Test
    fun `a change of the surface plays after the card has come in`() {
        val green = Json.parseToJsonElement("""{"stack":{"surface":{"fill":"#00FF00"}}}""").jsonObject
        val node = card(enter(DeliveryBy.Child), Build.Change(beat = 1, set = green, durationMs = 500, curve = Curve.Linear))
        val (coming, changing) = framesAt(node, 750, 1950)
        assertPartly(coming.surfaceRed(), "red card, in the first slot")
        val late = changing.pixelRgba(330, 170)
        assertTrue(late[1] > 150 && late[1] > late[0], "the card is nearly green: ${late.toList()}")
    }

    private fun evaluate(node: NodeSpec, timeMs: Float, reducedMotion: Boolean = false): EvaluatedNodeFrame {
        val document = deck(node)
        val plan = plan(document, reducedMotion)
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = node,
            slide = document.slides.single(),
            clock = DeckClock(DocSegment.Beat("s", fromBeat = 0), t = timeMs, effMs = plan.segmentMs.toFloat()),
            segmentPlan = plan,
            stageSize = Size(400f, 240f),
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = document.themes["t"], baseTheme = resolveDeckTheme(document, "t")),
            reducedMotion = reducedMotion,
        )
    }

    private fun assertAlphas(node: NodeSpec, vararg expected: Pair<Float, Float>) {
        for ((timeMs, alpha) in expected) assertEquals(alpha, evaluate(node, timeMs).surfaceAlpha, 0.01f, "at $timeMs ms")
    }

    private fun quickEnter(beat: Int) = Build.Enter(beat = beat, effect = "dissolve", by = DeliveryBy.Child, durationMs = 400)

    private val quickExit = Build.Exit(beat = 1, effect = "dissolve", by = DeliveryBy.Child, durationMs = 400)

    @Test
    fun `the build that plays the children plays the surface`() {
        assertAlphas(card(quickEnter(1), quickExit), 0f to 0f, 200f to 0.5f, 400f to 1f, 600f to 0.5f, 800f to 0f)
        assertAlphas(card(quickEnter(0), quickExit, quickEnter(1)), 0f to 1f, 200f to 0.5f, 600f to 0.5f, 800f to 1f)
    }

    @Test
    fun `a card that comes back whole has its surface`() {
        val comeBack = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Whole, durationMs = 400, curve = Curve.Linear)
        val node = card(quickEnter(0), quickExit, comeBack)
        assertAlphas(node, 200f to 0.5f, 600f to 1f, 800f to 1f)
        assertEquals(0.5f, evaluate(node, 600f).layerState.alpha, 0.01f, "the whole card fades in")
        val (coming, end) = framesAt(node, 600, 795).map { it.surfaceRed() }
        assertPartly(coming, "halfway back")
        assertFull(end, "nearly back")
    }

    @Test
    fun `appear and keyboard do not fade the surface`() {
        assertAlphas(card(enter(DeliveryBy.Child, effect = "appear").copy(durationMs = null)), 499f to 0f, 501f to 1f)
        assertAlphas(card(exit(DeliveryBy.Child, effect = "appear").copy(durationMs = null)), 501f to 1f, 999f to 1f, 1001f to 0f)
        assertAlphas(text(enter(DeliveryBy.Whole, effect = "keyboard", stagger = null)), 499f to 0f, 501f to 1f)
    }

    @Test
    fun `an emphasis by child leaves the surface alone`() {
        val jiggle = Build.Emphasis(beat = 1, effect = "jiggle", by = DeliveryBy.Child, durationMs = 400)
        assertAlphas(card(jiggle), 0f to 1f, 200f to 1f, 400f to 1f)
    }

    @Test
    fun `reduced motion fades a card as one node`() {
        val half = evaluate(card(quickEnter(1)), plan(deck(card(quickEnter(1))), reducedMotion = true).segmentMs / 2f, reducedMotion = true)
        assertEquals(1f, half.surfaceAlpha)
        assertTrue(half.layerState.alpha in 0.2f..0.8f, "the node itself fades: ${half.layerState.alpha}")
    }
}

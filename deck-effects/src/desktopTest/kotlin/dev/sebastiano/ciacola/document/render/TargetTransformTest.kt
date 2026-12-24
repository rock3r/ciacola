package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.effects.LocalGlassLoupeGeometryObserver
import dev.sebastiano.ciacola.effects.LocalLoupeGeometryObserver
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Loupes and connectors point at a node where it is drawn: through its own `offset` and `rotation`
 * at rest, and at every step of a build that moves the node or its container.
 */
class TargetTransformTest {

    /** The glass lens anchor and the callout pill of the last frame that drew them, in stage pixels. */
    private class Lenses {
        var glassAnchor: Offset? = null
        var pill: Rect? = null

        fun config() = DocumentRenderConfig(
            baseDensity = 1f,
            fontsDir = bundledFontsDirPath(),
            stageDecorator = ContentDecorator { inner ->
                CompositionLocalProvider(
                    LocalGlassLoupeGeometryObserver provides { glassAnchor = it.anchor },
                    LocalLoupeGeometryObserver provides { pill = it.pillRectInStage },
                ) { inner() }
            },
        )

        fun centre(mode: String): Offset? = if (mode == LoupeModes.GLASS) glassAnchor else pill?.center
    }

    private val modes = listOf(LoupeModes.GLASS, LoupeModes.CALLOUT)

    private fun box(id: String, frame: FrameSpec, offset: Vec2? = null, rotation: Double = 0.0, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        frame = frame,
        offset = offset,
        rotation = rotation,
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#3B82F6")),
        builds = builds,
    )

    private fun loupe(mode: String, vararg children: NodeSpec) = NodeSpec(
        id = "lens",
        frame = FrameSpec(0.0, 0.0, 640.0, 320.0),
        loupe = LoupePayload(mode = mode, target = "target", zoom = 2.0, children = children.toList()),
    )

    private fun slide(id: String, nodes: List<NodeSpec>, beats: Int = 1, transition: TransitionSpec? = null) = SlideSpec(
        id = id,
        background = Fill.Solid("#0B1020"),
        beats = List(beats) { BeatSpec() },
        transition = transition,
        nodes = nodes,
    )

    private fun deck(vararg slides: SlideSpec) =
        DeckDocument(id = "target-transform", stage = compactStage(640, 320), slides = slides.toList())

    private fun move(x: Double, y: Double) = Build.Change(
        beat = 1,
        durationMs = 1000,
        curve = Curve.Linear,
        set = buildJsonObject { put("offset", buildJsonObject { put("x", x); put("y", y) }) },
    )

    private fun assertNear(expected: Offset, actual: Offset?, what: String) {
        assertNotNull(actual, "$what: nothing was drawn")
        assertTrue((expected - actual).getDistance() <= 1.5f, "$what: expected $expected but was $actual")
    }

    @Test
    fun `a lens at rest is on the target its own offset moved`() {
        for (mode in modes) {
            val lenses = Lenses()
            val target = box("target", FrameSpec(100.0, 100.0, 80.0, 40.0), offset = Vec2(100.0, 50.0))
            DocumentStageHarness(deck(slide("s", listOf(loupe(mode, target)))), initialConfig = lenses.config()).use { it.settle(6) }
            assertNear(Offset(240f, 170f), lenses.centre(mode), mode)
        }
    }

    @Test
    fun `the callout frames the upright box around a rotated target`() {
        val lenses = Lenses()
        val target = box("target", FrameSpec(60.0, 140.0, 160.0, 40.0), rotation = 90.0)
        DocumentStageHarness(deck(slide("s", listOf(loupe(LoupeModes.CALLOUT, target)))), initialConfig = lenses.config()).use { it.settle(6) }
        val pill = assertNotNull(lenses.pill)
        assertNear(Offset(140f, 160f), pill.center, "pill")
        assertTrue(pill.height > pill.width + 80f, "the pill stands up like its target: $pill")
    }

    @Test
    fun `a lens follows its target through a Move build`() {
        for (mode in modes) {
            val lenses = Lenses()
            val target = box("target", FrameSpec(100.0, 100.0, 80.0, 40.0), builds = listOf(move(100.0, 80.0)))
            DocumentStageHarness(deck(slide("s", listOf(loupe(mode, target)), beats = 2)), initialConfig = lenses.config()).use { h ->
                h.settle(6)
                assertNear(Offset(140f, 120f), lenses.centre(mode), "$mode before the move")
                val from = h.valueStateIndex(0, 0)
                h.seekSegment(from, 0.25f)
                assertNear(Offset(165f, 140f), lenses.centre(mode), "$mode at a quarter")
                h.seekSegment(from, 0.75f, rebuildScene = false)
                assertNear(Offset(215f, 180f), lenses.centre(mode), "$mode at three quarters")
            }
        }
    }

    @Test
    fun `a lens follows its target when a build moves the container`() {
        for (mode in modes) {
            val lenses = Lenses()
            val group = NodeSpec(
                id = "group",
                frame = FrameSpec(100.0, 100.0, 80.0, 40.0),
                stack = ContainerPayload(children = listOf(box("target", FrameSpec(0.0, 0.0, 80.0, 40.0)))),
                builds = listOf(move(100.0, 80.0)),
            )
            DocumentStageHarness(deck(slide("s", listOf(loupe(mode, group)), beats = 2)), initialConfig = lenses.config()).use { h ->
                h.settle(6)
                val from = h.valueStateIndex(0, 0)
                h.seekSegment(from, 0.25f)
                h.seekSegment(from, 0.75f, rebuildScene = false)
                assertNear(Offset(215f, 180f), lenses.centre(mode), mode)
            }
        }
    }

    @Test
    fun `a lens stays on an offset target during a Magic Move`() {
        for (mode in modes) {
            val lenses = Lenses()
            val nodes = listOf(loupe(mode, box("target", FrameSpec(100.0, 100.0, 80.0, 40.0), offset = Vec2(100.0, 50.0))))
            val magic = TransitionSpec(type = TransitionType.MagicMove, durationMs = 200, curve = Curve.Linear)
            DocumentStageHarness(deck(slide("a", nodes, transition = magic), slide("b", nodes)), initialConfig = lenses.config()).use { h ->
                h.settle(6)
                lenses.glassAnchor = null
                lenses.pill = null
                h.seekSegment(h.crossFromStateIndex(0), 0.5f)
                assertNear(Offset(240f, 170f), lenses.centre(mode), mode)
            }
        }
    }

    /** A glass lens on a target centred at (140, 120). */
    private fun glass(anchor: Vec2?, builds: List<Build> = emptyList()): NodeSpec {
        val lens = loupe(LoupeModes.GLASS, box("target", FrameSpec(100.0, 100.0, 80.0, 40.0)))
        return lens.copy(loupe = lens.loupe!!.copy(anchor = anchor), builds = builds)
    }

    /** A build that sets the lens's anchor to [to], or takes it away. */
    private fun anchorBuild(to: Vec2?, curve: Curve = Curve.Linear) = Build.Change(
        beat = 1,
        durationMs = 1000,
        curve = curve,
        set = buildJsonObject {
            put("loupe", buildJsonObject { put("anchor", if (to == null) JsonNull else buildJsonObject { put("x", to.x); put("y", to.y) }) })
        },
    )

    /** Plays a build from the anchor [from] to [to]; the lens must go from [start] to [end] in a straight line. */
    private fun assertAnchorBuildMoves(from: Vec2?, to: Vec2?, start: Offset, end: Offset, what: String) {
        val lenses = Lenses()
        val slide = slide("s", listOf(glass(from, listOf(anchorBuild(to)))), beats = 2)
        DocumentStageHarness(deck(slide), initialConfig = lenses.config()).use { h ->
            h.settle(6)
            assertNear(start, lenses.glassAnchor, "$what: before the build")
            val state = h.valueStateIndex(0, 0)
            h.seekSegment(state, 0.25f)
            assertNear(start + (end - start) * 0.25f, lenses.glassAnchor, "$what: at a quarter")
            h.seekSegment(state, 0.5f, rebuildScene = false)
            assertNear(start + (end - start) * 0.5f, lenses.glassAnchor, "$what: at half")
            h.jumpAndSettle(Storyboard.Index(0, 1), settleFrames = 6)
            assertNear(end, lenses.glassAnchor, "$what: after the build")
        }
    }

    @Test
    fun `a glass lens moves from its target to the anchor a build adds`() =
        assertAnchorBuildMoves(from = null, to = Vec2(400.0, 240.0), start = Offset(140f, 120f), end = Offset(400f, 240f), "added")

    @Test
    fun `a glass lens moves back to its target when a build removes the anchor`() =
        assertAnchorBuildMoves(from = Vec2(400.0, 240.0), to = null, start = Offset(400f, 240f), end = Offset(140f, 120f), "removed")

    @Test
    fun `a glass lens moves from one anchor to another`() =
        assertAnchorBuildMoves(from = Vec2(400.0, 240.0), to = Vec2(200.0, 80.0), start = Offset(400f, 240f), end = Offset(200f, 80f), "both")

    @Test
    fun `a glass lens stays at its end while the curve of an anchor build is past it`() {
        // This curve is at 1.625 halfway.
        val overshoot = Curve.Bezier(1.0 / 3.0, 2.0, 2.0 / 3.0, 2.0)
        for ((from, to, end) in listOf(
            Triple(null, Vec2(400.0, 240.0), Offset(400f, 240f)),
            Triple(Vec2(400.0, 240.0), null, Offset(140f, 120f)),
        )) {
            val lenses = Lenses()
            val slide = slide("s", listOf(glass(from, listOf(anchorBuild(to, overshoot)))), beats = 2)
            DocumentStageHarness(deck(slide), initialConfig = lenses.config()).use { h ->
                h.settle(6)
                h.seekSegment(h.valueStateIndex(0, 0), 0.5f)
                assertNear(end, lenses.glassAnchor, "from $from to $to")
            }
        }
    }

    @Test
    fun `a Magic Move carries a glass lens between its target and an anchor`() {
        val anchor = Vec2(400.0, 240.0)
        val onTarget = Offset(140f, 120f)
        val onAnchor = Offset(400f, 240f)
        val magic = TransitionSpec(type = TransitionType.MagicMove, durationMs = 200, curve = Curve.Linear)
        for ((before, after) in listOf(null to anchor, anchor to null)) {
            val lenses = Lenses()
            val (start, end) = if (before == null) onTarget to onAnchor else onAnchor to onTarget
            val slides = arrayOf(slide("a", listOf(glass(before)), transition = magic), slide("b", listOf(glass(after))))
            DocumentStageHarness(deck(*slides), initialConfig = lenses.config()).use { h ->
                h.settle(6)
                assertNear(start, lenses.glassAnchor, "$before to $after: before the move")
                val state = h.crossFromStateIndex(0)
                for (t in listOf(0.25f, 0.5f)) {
                    lenses.glassAnchor = null
                    h.seekSegment(state, t)
                    assertNear(start + (end - start) * t, lenses.glassAnchor, "$before to $after: at $t")
                }
                h.jumpAndSettle(Storyboard.Index(1, 0), settleFrames = 6)
                assertNear(end, lenses.glassAnchor, "$before to $after: after the move")
            }
        }
    }

    @Test
    fun `a target its container clips away has no lens`() {
        for (mode in modes) {
            val lenses = Lenses()
            val window = NodeSpec(
                id = "window",
                frame = FrameSpec(100.0, 100.0, 120.0, 80.0),
                stack = ContainerPayload(clip = true, children = listOf(box("target", FrameSpec(200.0, 0.0, 80.0, 40.0)))),
            )
            DocumentStageHarness(deck(slide("s", listOf(loupe(mode, window)))), initialConfig = lenses.config()).use { it.settle(6) }
            assertNull(lenses.centre(mode), "$mode: nothing to magnify, so no lens in the corner of the slide")
        }
    }

    @Test
    fun `two nested loupes on one target both find it`() {
        val lenses = Lenses()
        val inner = loupe(LoupeModes.GLASS, box("target", FrameSpec(100.0, 100.0, 80.0, 40.0))).copy(id = "inner")
        DocumentStageHarness(deck(slide("s", listOf(loupe(LoupeModes.CALLOUT, inner)))), initialConfig = lenses.config()).use { it.settle(6) }
        assertNear(Offset(140f, 120f), lenses.glassAnchor, "inner lens")
        assertNear(Offset(140f, 120f), lenses.pill?.center, "outer pill")
    }

    private fun linkedDeck(to: NodeSpec, beats: Int = 1) = deck(
        slide(
            "s",
            listOf(
                box("from", FrameSpec(40.0, 140.0, 40.0, 40.0)),
                to,
                NodeSpec(
                    id = "link",
                    connector = ConnectorPayload(
                        from = "from",
                        to = "to",
                        fromAnchor = "right",
                        toAnchor = "left",
                        style = "line",
                        stroke = StrokeSpec(color = "#FACC15", width = 6.0),
                    ),
                ),
            ),
            beats = beats,
        ),
    )

    /** The middle of the yellow connector in pixel column [x]. */
    private fun RenderedFrame.connectorYAt(x: Int): Float {
        val ys = (0 until height).filter { y ->
            val (r, g, b) = pixelRgba(x, y)
            r > 120 && g > 100 && b < 90 && abs(r - g) < 70
        }
        assertTrue(ys.isNotEmpty(), "no connector in column $x")
        return ys.average().toFloat()
    }

    @Test
    fun `a connector at rest ends at the node its own offset moved`() {
        val to = box("to", FrameSpec(300.0, 140.0, 40.0, 40.0), offset = Vec2(0.0, 100.0))
        val frame = DocumentStageHarness(linkedDeck(to)).use { it.settle(6) }
        // From (80, 160) to (300, 260).
        assertEquals(244f, frame.connectorYAt(265), 4f)
    }

    @Test
    fun `a connector follows a node and a container through a Move build`() {
        val node = box("to", FrameSpec(300.0, 140.0, 40.0, 40.0), builds = listOf(move(0.0, 100.0)))
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(300.0, 140.0, 40.0, 40.0),
            stack = ContainerPayload(children = listOf(box("to", FrameSpec(0.0, 0.0, 40.0, 40.0)))),
            builds = listOf(move(0.0, 100.0)),
        )
        for (moving in listOf(node, group)) {
            DocumentStageHarness(linkedDeck(moving, beats = 2)).use { h ->
                h.settle(6)
                val from = h.valueStateIndex(0, 0)
                h.seekSegment(from, 0.25f)
                // From (80, 160) to (300, 235) at three quarters.
                assertEquals(223f, h.seekSegment(from, 0.75f, rebuildScene = false).connectorYAt(265), 4f, moving.id)
            }
        }
    }
}

package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RepeatLayouts
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Repeat copies outside the node frame fade with the node instead of being cut to the frame: through
 * the node's own opacity, a fading container around it, and a dissolve build. A container's copies
 * also keep what its children draw outside the container frame.
 */
class RepeatFadeClipTest {

    /** A white square at stage x 300..400, y 200..300, with copies at x 500..600 and 700..800. */
    private fun squares(opacity: Double = 1.0, builds: List<Build> = emptyList()) = NodeSpec(
        id = "squares",
        frame = FrameSpec(300.0, 200.0, 100.0, 100.0),
        opacity = opacity,
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
        repeat = RepeatSpec(count = 2, step = Vec2(200.0, 0.0)),
        builds = builds,
    )

    private fun doc(node: NodeSpec, beats: Int = 1) = DeckDocument(
        id = "repeat-fade-clip",
        stage = compactStage(1000, 500),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                beats = List(beats) { BeatSpec() },
                nodes = listOf(node),
            ),
        ),
    )

    private fun assertCopiesFade(frame: RenderedFrame, label: String, faded: IntRange = 100..160) {
        val original = frame.pixelRgba(350, 250)[0]
        assertTrue(original in faded, "$label: the original is faded (red $original)")
        for (x in listOf(550, 750)) {
            val copy = frame.pixelRgba(x, 250)[0]
            assertTrue(abs(copy - original) <= 8, "$label: the copy at x=$x outside the frame fades like the original ($copy vs $original)")
        }
    }

    @Test
    fun `a translucent repeated node keeps its copies outside the frame`() {
        DocumentStageHarness(doc(squares(opacity = 0.5))).use { h ->
            assertCopiesFade(h.settle(4), "node opacity")
        }
    }

    @Test
    fun `a translucent container keeps the copies of a repeated child`() {
        val group = NodeSpec(
            id = "group",
            // The container is as small as its child, so the copies are outside both frames.
            frame = FrameSpec(300.0, 200.0, 100.0, 100.0),
            opacity = 0.5,
            stack = ContainerPayload(children = listOf(squares().copy(frame = FrameSpec(0.0, 0.0, 100.0, 100.0)))),
        )
        DocumentStageHarness(doc(group)).use { h ->
            assertCopiesFade(h.settle(4), "container opacity")
        }
    }

    @Test
    fun `a dissolve build keeps the copies outside the frame`() {
        val node = squares(builds = listOf(Build.Enter(beat = 1, effect = "dissolve")))
        DocumentStageHarness(doc(node, beats = 2)).use { h ->
            h.settle(4)
            assertCopiesFade(h.seekSegment(h.valueStateIndex(0, 0), 0.5f), "dissolve enter", faded = 20..235)
        }
    }

    @Test
    fun `a large container field keeps what its children draw outside the container`() {
        // 48 container copies (the bitmap threshold), 120 px apart. The child's own copy sits 60 px
        // to the right, outside the 40 px container frame and its padding.
        val child = NodeSpec(
            id = "child",
            frame = FrameSpec(0.0, 0.0, 40.0, 40.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
            repeat = RepeatSpec(count = 1, step = Vec2(60.0, 0.0)),
        )
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(480.0, 480.0, 40.0, 40.0),
            stack = ContainerPayload(children = listOf(child)),
            repeat = RepeatSpec(layout = RepeatLayouts.GRID, columns = 7, rows = 7, spacing = Vec2(120.0, 120.0)),
        )
        val document = doc(group).copy(stage = compactStage(1000, 1000))
        DocumentStageHarness(document).use { h ->
            val frame = h.settle(4)
            assertTrue(frame.pixelRgba(560, 500)[0] > 200, "the child's own copy draws (red ${frame.pixelRgba(560, 500)[0]})")
            // The container copy one cell to the right holds the child at x 600..640 and its copy at 660..700.
            assertTrue(frame.pixelRgba(620, 500)[0] > 200, "the container copy draws its child")
            val outside = frame.pixelRgba(680, 500)[0]
            assertTrue(outside > 200, "the container copy keeps the child's copy outside its frame (red $outside)")
        }
    }
}

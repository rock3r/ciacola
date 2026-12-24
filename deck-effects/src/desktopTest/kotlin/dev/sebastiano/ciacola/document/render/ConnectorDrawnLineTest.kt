package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.bnorm.storyboard.ContentDecorator
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.LineHeads
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The line that a connector reports to Studio is where the slide draws it, so a click on the line finds it. */
class ConnectorDrawnLineTest {

    private val registry = StageInspectionRegistry()

    private fun box(id: String, x: Double, y: Double, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        frame = FrameSpec(x, y, 40.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#3B82F6")),
        builds = builds,
    )

    private val link = NodeSpec(
        id = "link",
        connector = ConnectorPayload(
            from = "from",
            to = "to",
            fromAnchor = "right",
            toAnchor = "left",
            style = "line",
            stroke = StrokeSpec(color = "#FACC15", width = 6.0),
        ),
    )

    private fun harness(nodes: List<NodeSpec>, beats: Int = 1) = DocumentStageHarness(
        DeckDocument(
            id = "drawn-line",
            stage = compactStage(640, 320),
            slides = listOf(SlideSpec(id = "s", beats = List(beats) { BeatSpec() }, nodes = nodes)),
        ),
        initialConfig = DocumentRenderConfig(
            baseDensity = 1f,
            fontsDir = bundledFontsDirPath(),
            stageDecorator = ContentDecorator { inner ->
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) { inner() }
            },
        ),
    )

    private fun isOnLine(x: Float, y: Float): Boolean? = registry.drawnLineOf("link")?.touches(Rect(Offset(x, y), radius = 2f))

    @Test
    fun `the line follows a node through a Move build`() {
        val move = Build.Change(
            beat = 1,
            durationMs = 1000,
            curve = Curve.Linear,
            set = buildJsonObject { put("offset", buildJsonObject { put("x", 0.0); put("y", 100.0) }) },
        )
        harness(listOf(box("from", 40.0, 140.0), box("to", 300.0, 140.0, listOf(move)), link), beats = 2).use { h ->
            h.settle(6)
            assertEquals(true, isOnLine(265f, 160f), "before the move")
            val from = h.valueStateIndex(0, 0)
            h.seekSegment(from, 0.25f)
            h.seekSegment(from, 0.75f, rebuildScene = false)
            // From (80, 160) to (300, 235) at three quarters.
            assertEquals(true, isOnLine(265f, 223f), "at three quarters")
            assertEquals(false, isOnLine(265f, 160f), "where it was before")
        }
    }

    @Test
    fun `the line turns with its container`() {
        // In the group it goes from (40, 100) to (160, 100). The turn makes it upright, from (300, 100) to (300, 220).
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(200.0, 60.0, 200.0, 200.0),
            rotation = 90.0,
            stack = ContainerPayload(children = listOf(box("from", 0.0, 80.0), box("to", 160.0, 80.0), link)),
        )
        harness(listOf(group)).use { h ->
            h.settle(6)
            assertEquals(listOf(true, true), listOf(isOnLine(300f, 106f), isOnLine(300f, 214f)))
            assertEquals(false, isOnLine(260f, 160f), "where it is without the turn")
        }
    }

    @Test
    fun `the line is as wide as a container stretched to one side draws it`() {
        // The upright line at x 250 is 6 units wide in the group, and 24 on the stage.
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(200.0, 60.0, 100.0, 200.0),
            scale = ScaleValue.NonUniform(4.0, 1.0),
            stack = ContainerPayload(
                children = listOf(
                    box("from", 30.0, 0.0),
                    box("to", 30.0, 160.0),
                    link.copy(connector = link.connector?.copy(fromAnchor = "bottom", toAnchor = "top")),
                ),
            ),
        )
        harness(listOf(group)).use { h ->
            h.settle(6)
            assertEquals(listOf(true, true, true), listOf(238f, 250f, 262f).map { isOnLine(it, 160f) }, "on the stroke")
            assertEquals(listOf(false, false), listOf(234f, 266f).map { isOnLine(it, 160f) }, "next to it")
        }
    }

    /** `from` and `to` with a line from (80, 160) to (300, 160). A head at its end is 25.2 units long and as wide. */
    private fun straight(link: NodeSpec) = listOf(box("from", 40.0, 140.0), box("to", 300.0, 140.0), link)

    private fun linkWith(head: HeadStyle, width: Double = 6.0) = link.copy(
        connector = link.connector?.copy(heads = LineHeads(end = head), stroke = StrokeSpec(color = "#FACC15", width = width)),
    )

    @Test
    fun `the arrowhead belongs to the line`() {
        for (head in listOf(HeadStyle.Filled, HeadStyle.Open)) {
            harness(straight(linkWith(head))).use { h ->
                h.settle(6)
                assertEquals(listOf(true, true), listOf(148f, 172f).map { isOnLine(276f, it) }, "on the wings of $head")
                assertEquals(listOf(false, false), listOf(140f, 180f).map { isOnLine(276f, it) }, "past the wings of $head")
                assertEquals(false, isOnLine(200f, 172f), "next to the shaft of $head")
            }
        }
    }

    @Test
    fun `a filled arrowhead is picked inside its edges too`() {
        // 36 units long. The shaft stops before (285, 160), and the edges are more than 6 units away.
        harness(straight(linkWith(HeadStyle.Filled, width = 10.0))).use { h ->
            h.settle(6)
            assertEquals(true, isOnLine(285f, 160f))
        }
    }

    @Test
    fun `during Line Draw only the drawn part belongs to the line`() {
        val draw = Build.Enter(beat = 1, effect = "lineDraw", durationMs = 1000, curve = Curve.Linear)
        harness(straight(linkWith(HeadStyle.Open).copy(builds = listOf(draw))), beats = 2).use { h ->
            h.settle(6)
            val from = h.valueStateIndex(0, 0)
            h.seekSegment(from, 0.5f)
            assertEquals(listOf(true, false), listOf(100f, 280f).map { isOnLine(it, 160f) }, "halfway")
            h.seekSegment(from, 1f, rebuildScene = false)
            assertEquals(listOf(true, true), listOf(100f, 280f).map { isOnLine(it, 160f) }, "at the end")
        }
    }
}

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The Path section tells the author to drag the points on stage only when the stage shows points for that element. */
@OptIn(ExperimentalTestApi::class)
class PathPointsHintTest {

    private fun car(frame: FrameSpec?) = NodeSpec(
        id = "car",
        frame = frame,
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = listOf(
            Build.Change(
                beat = 1,
                set = buildJsonObject { put("frame", buildJsonObject { put("x", 300); put("y", 300) }) },
                path = "M 0 0 C 100 0 200 100 200 200",
            ),
        ),
    )

    private val placed = FrameSpec(100.0, 100.0, 80.0, 40.0)

    /** Selects the car's path animation on a slide that also has [node], which is the car or holds it. */
    private fun assertHint(node: NodeSpec, shown: Boolean) = runComposeUiTest {
        val deck = TimelineFixtures.deck().let { deck ->
            val slide = deck.slides.first()
            deck.copy(slides = listOf(slide.copy(nodes = slide.nodes + node)) + deck.slides.drop(1))
        }
        val controller = TimelineFixtures.controller(deck)
        controller.selectTrack(
            controller.snapshot.trackRefsByTrackId.values.first { it is DocumentTimelineTrackRef.SlideBuildTrack && it.nodeId == "car" }.trackId,
        )
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(380.dp, 2400.dp)) { DocumentTimelineRightInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-track-path-align", useUnmergedTree = true).assertExists("the Path section shows")
        onAllNodesWithText("Drag the points on stage", substring = true, useUnmergedTree = true).assertCountEquals(if (shown) 1 else 0)
    }

    @Test
    fun `an element with its own place on the slide has points to drag`() = assertHint(car(placed), shown = true)

    @Test
    fun `an element in a stack has no points to drag`() =
        assertHint(NodeSpec(id = "box", frame = FrameSpec(0.0, 0.0, 600.0, 400.0), stack = ContainerPayload(children = listOf(car(placed)))), shown = false)

    @Test
    fun `an element in a row has no points to drag`() =
        assertHint(NodeSpec(id = "box", frame = FrameSpec(0.0, 0.0, 600.0, 400.0), row = ContainerPayload(children = listOf(car(null)))), shown = false)

    @Test
    fun `an element without a position has no points to drag`() = assertHint(car(FrameSpec(w = 80.0, h = 40.0)), shown = false)
}

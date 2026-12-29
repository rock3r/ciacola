package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Move Up and Move Down work on the animations of one step, also when the deck stores one of another step between them. */
@OptIn(ExperimentalTestApi::class)
class MoveAnimationOnStepTest {

    private fun DeckDocument.editProse(change: (NodeSpec) -> NodeSpec): DeckDocument = copy(
        slides = slides.map { slide -> slide.copy(nodes = slide.nodes.map { if (it.id == "s1:prose") change(it) else it }) },
    )

    private fun controller(edit: (NodeSpec) -> NodeSpec = { it }): DocumentTimelineController {
        val deck = TimelineFixtures.deck().editProse(edit)
        return TimelineFixtures.controller(deck.copy(slides = deck.slides.map { it.copy(beats = List(3) { BeatSpec() }) })).apply {
            refreshSnapshot()
            updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        }
    }

    private fun DocumentTimelineController.builds() =
        store.document.slides.first().nodes.first { it.id == "s1:prose" }.builds

    private fun DocumentTimelineController.kinds() = builds().map { "${it::class.simpleName} ${it.beat}" }

    /** The builds that play on step [beat], in the order of their starts. */
    private fun DocumentTimelineController.playedOn(beat: Int): List<String> =
        SegmentPlanner.planSegment(store.document, "s001", beat).tracks.filter { it.nodeId == "s1:prose" }
            .sortedBy { it.startMs }.map { it.kind.name }

    private fun DocumentTimelineController.selectedIndex() =
        (selectedTrackRef() as? DocumentTimelineTrackRef.SlideBuildTrack)?.buildIndex

    private fun ComposeUiTest.openMenu(row: Int) {
        onNodeWithTag("ciacola-animate-build-row-menu-$row", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    @Test
    fun `a move on a step before the exit can be reordered with the entrance`() = runComposeUiTest {
        // The element enters on step 1. The author adds an exit on step 2 and then drags the element on step 1.
        val controller = controller()
        assertTrue(controller.addBuild("s001", "s1:prose", Build.Exit(beat = 2, effect = "dissolve", durationMs = 200)))
        val position = buildJsonObject { putJsonObject("frame") { put("x", 300.0) } }
        assertTrue(controller.store.edit("Move element") { doc -> doc.editProse { JsonMergePatch.applyEditAtBeat(it, 1, position) } })
        controller.refreshSnapshot()
        assertEquals(listOf("Enter 1", "Exit 2", "Change 1"), controller.kinds())
        assertEquals(listOf("Enter", "Change"), controller.playedOn(1))
        controller.selectTracksForNode("s001", "s1:prose")
        setContent {
            CiacolaJewelTheme(isDark = true) { Box(Modifier.size(420.dp, 900.dp)) { DocumentTimelineMotionInspector(controller = controller) } }
        }
        waitForIdle()

        openMenu(row = 0)
        onNodeWithText("Move Up").assertIsNotEnabled()
        onNodeWithText("Move Down").assertIsEnabled().performClick()
        waitForIdle()

        assertEquals(listOf("Change", "Enter"), controller.playedOn(1))
        assertEquals(listOf("Exit"), controller.playedOn(2))
        assertEquals(listOf("Change 1", "Enter 1", "Exit 2"), controller.kinds())
        assertEquals(1, controller.selectedIndex(), "the entrance stays selected")

        openMenu(row = 1)
        onNodeWithText("Move Down").assertIsNotEnabled()
        onNodeWithText("Move Up").assertIsEnabled().performClick()
        waitForIdle()
        assertEquals(listOf("Enter", "Change"), controller.playedOn(1))
        assertEquals(0, controller.selectedIndex(), "the entrance stays selected")
    }

    @Test
    fun `a chart that builds in over several steps keeps its place on the later steps`() {
        val enter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Set, perBeat = true, durationMs = 300)
        val later = Build.Emphasis(beat = 2, effect = "pulse", durationMs = 250)
        val pulse = Build.Emphasis(beat = 1, effect = "pulse", durationMs = 250)
        fun chart(vararg builds: Build) = controller {
            NodeSpec(
                id = it.id,
                frame = it.frame,
                chart = ChartPayload(
                    type = ChartType.Bar,
                    categories = listOf("A", "B", "C"),
                    series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0))),
                ),
                builds = builds.toList(),
            )
        }

        val down = chart(enter, later, pulse)
        assertEquals(listOf("Enter", "Emphasis"), down.playedOn(2))
        assertTrue(down.moveBuildOnStep("s001", "s1:prose", buildIndex = 0, down = true))
        assertEquals(listOf("Emphasis", "Enter"), down.playedOn(1))
        assertEquals(listOf("Enter", "Emphasis"), down.playedOn(2), "the second piece still comes before the pulse")
        assertEquals(1, down.selectedIndex())

        val up = chart(pulse, later, enter)
        assertEquals(listOf("Emphasis", "Enter"), up.playedOn(2))
        assertTrue(up.moveBuildOnStep("s001", "s1:prose", buildIndex = 2, down = false))
        assertEquals(listOf("Enter", "Emphasis"), up.playedOn(1))
        assertEquals(listOf("Emphasis", "Enter"), up.playedOn(2), "the second piece still comes after the pulse")
        assertEquals(1, up.selectedIndex())
    }
}

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildStart
import dev.sebastiano.ciacola.document.BuildStartEdits
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Effect section's Start row and the Timing section's Delay field (#147). */
@OptIn(ExperimentalTestApi::class)
class BuildStartInspectorTest {

    private fun DocumentTimelineController.slide() = store.document.slides.first { it.id == "s001" }
    private fun DocumentTimelineController.beatOf(nodeId: String) = slide().nodes.first { it.id == nodeId }.builds.single().beat
    private fun DocumentTimelineController.buildTrack(nodeId: String) = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.slideId == "s001" && it.nodeId == nodeId }

    private fun ComposeUiTest.showAside(document: DeckDocument = TimelineFixtures.deck()): DocumentTimelineController {
        val controller = TimelineFixtures.controller(document)
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTrack(controller.buildTrack("s1:aside").trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(480.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    @Test
    fun `on click moves a build to a new step after its own, follows it there, and undoes in one step`() = runComposeUiTest {
        val controller = showAside() // prose then aside, both on step 1: aside plays with previous
        assertEquals(BuildStart.WithPrevious, BuildStartEdits.startOf(controller.slide(), "s1:aside", 0))
        val steps = controller.slide().beats.size

        onNodeWithTag("ciacola-track-start-onclick", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(1, controller.beatOf("s1:prose"))
        assertEquals(2, controller.beatOf("s1:aside"))
        assertEquals(steps + 1, controller.slide().beats.size)
        assertEquals(controller.buildTrack("s1:aside").trackId, (controller.selection as DocumentTimelineSelection.Track).trackId)

        runOnIdle { controller.store.undo() }
        assertEquals(1, controller.beatOf("s1:aside"))
        assertEquals(steps, controller.slide().beats.size)
    }

    @Test
    fun `after previous chains the build after the previous one`() = runComposeUiTest {
        val controller = showAside()
        onNodeWithTag("ciacola-track-start-afterprevious", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("s1:prose", controller.slide().nodes.first { it.id == "s1:aside" }.builds.single().after)
    }

    @Test
    fun `a build that starts apart from the one before it has no start selected, and with previous fixes it`() = runComposeUiTest {
        // prose plays its enter and then a pulse. aside comes behind the pulse, but starts with the step.
        val deck = TimelineFixtures.deck().let { doc ->
            doc.copy(
                slides = doc.slides.map { slide ->
                    slide.copy(
                        nodes = slide.nodes.map { node ->
                            val pulse = Build.Emphasis(beat = 1, effect = "pulse", durationMs = 200)
                            if (node.id == "s1:prose") node.copy(builds = node.builds + pulse) else node
                        },
                    )
                },
            )
        }
        val controller = showAside(deck)
        fun tracks() = SegmentPlanner.planSegment(controller.store.document, "s001", 1).tracks
        assertNull(BuildStartEdits.startOf(controller.slide(), "s1:aside", 0))
        assertTrue(TimelineGroupBarEdit.takesStartDelta(deck, controller.buildTrack("s1:aside")), "a group drag still moves it")

        onNodeWithTag("ciacola-track-start-withprevious", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(BuildStart.WithPrevious, BuildStartEdits.startOf(controller.slide(), "s1:aside", 0))
        assertEquals(tracks().last { it.nodeId == "s1:prose" }.startMs, tracks().single { it.nodeId == "s1:aside" }.startMs)
    }

    @Test
    fun `delay shows and edits only the build's own delay, whatever its manual stagger offset`() = runComposeUiTest {
        val controller = showAside()
        runOnIdle { controller.setBeatNodeManualDelay("s001", 1, "s1:aside", 120) }
        waitForIdle()
        val delay = onNodeWithTag("ciacola-scrub-input-track-delay", useUnmergedTree = true)
        delay.assertTextEquals("0")
        // The bar's tooltip reads its start in the step, offset included.
        val block = controller.snapshot.snapshot.tracks.first { it.trackId == controller.buildTrack("s1:aside").trackId }.blocks.first()
        assertEquals(controller.buildTrack("s1:aside").trackPlan.startMs, block.delayMs)

        delay.performTextReplacement("250")
        delay.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(250, controller.slide().nodes.first { it.id == "s1:aside" }.builds.single().delayMs)
        assertEquals(120, controller.slide().beats[1].stagger?.manual?.get("s1:aside"), "the manual offset stays the bar drag's")
    }
}

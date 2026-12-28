package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An open menu acts on the animation or Build Step it was opened for when an agent changes the deck meanwhile. */
@OptIn(ExperimentalTestApi::class)
class OpenMenuTargetsTest {

    private val enter = Build.Enter(beat = 1, effect = "fadeMove", durationMs = 300)
    private val pulse = Build.Emphasis(beat = 1, effect = "pulse", durationMs = 250)
    private val jiggle = Build.Emphasis(beat = 1, effect = "jiggle", durationMs = 200)

    private fun DeckDocument.withProse(builds: List<Build>): DeckDocument = copy(
        slides = slides.map { slide ->
            slide.copy(nodes = slide.nodes.map { if (it.id == "s1:prose") it.copy(builds = builds) else it })
        },
    )

    private fun controller(vararg builds: Build): DocumentTimelineController =
        TimelineFixtures.controller(TimelineFixtures.deck().withProse(builds.toList())).apply {
            refreshSnapshot()
            updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        }

    private fun DocumentTimelineController.builds() =
        store.document.slides.first().nodes.first { it.id == "s1:prose" }.builds

    /** An agent's edit: it changes the deck and leaves the open menu alone. */
    private fun ComposeUiTest.agentEdit(controller: DocumentTimelineController, change: (DeckDocument) -> DeckDocument) {
        runOnIdle {
            controller.store.applyExternalChange(change(controller.store.document))
            controller.refreshSnapshot()
        }
        waitForIdle()
    }

    private fun ComposeUiTest.showTimeline(controller: DocumentTimelineController) {
        setContent {
            CiacolaJewelTheme(isDark = true) { Box(Modifier.size(1280.dp, 680.dp)) { DocumentTimelineStudioPanel(controller = controller) } }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.showAnimatePane(controller: DocumentTimelineController) {
        controller.selectTracksForNode("s001", "s1:prose")
        setContent {
            CiacolaJewelTheme(isDark = true) { Box(Modifier.size(420.dp, 900.dp)) { DocumentTimelineMotionInspector(controller = controller) } }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.openBarMenu(controller: DocumentTimelineController, buildIndex: Int) {
        val bar = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == "s1:prose" && it.buildIndex == buildIndex }
        onNodeWithTag("ciacola-doc-track-bar-${bar.trackId}", useUnmergedTree = true).performMouseInput { rightClick(center) }
        waitForIdle()
        onNodeWithTag("ciacola-track-menu-delete", useUnmergedTree = true).assertExists()
    }

    @Test
    fun barMenuDeletesTheAnimationItWasOpenedFor() = runComposeUiTest {
        val controller = controller(enter, pulse)
        showTimeline(controller)
        openBarMenu(controller, buildIndex = 1)

        agentEdit(controller) { it.withProse(listOf(enter, jiggle, pulse)) }
        onNodeWithTag("ciacola-track-menu-delete", useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals(listOf(enter, jiggle), controller.builds())
    }

    @Test
    fun barMenuClosesWhenItsAnimationIsGone() = runComposeUiTest {
        // Far apart: a short bar is drawn wider than it lasts and would cover its neighbour.
        val late = jiggle.copy(delayMs = 1_500)
        val controller = controller(enter, pulse.copy(delayMs = 1_000), late)
        showTimeline(controller)
        openBarMenu(controller, buildIndex = 1)

        agentEdit(controller) { it.withProse(listOf(enter, late)) }

        onNodeWithTag("ciacola-track-menu-delete", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(listOf(enter, late), controller.builds())
    }

    @Test
    fun listMenuDeletesTheAnimationItWasOpenedFor() = runComposeUiTest {
        val controller = controller(enter, pulse)
        showAnimatePane(controller)
        onNodeWithTag("ciacola-animate-build-row-menu-1", useUnmergedTree = true).performClick()
        waitForIdle()

        agentEdit(controller) { it.withProse(listOf(enter, jiggle, pulse)) }
        onNodeWithTag("ciacola-animate-build-row-popup-2", useUnmergedTree = true).assertExists()
        onNodeWithText("Delete").performClick()
        waitForIdle()

        assertEquals(listOf(enter, jiggle), controller.builds())
    }

    /** The animation is made longer, and then a new one is added that is as it was before. */
    private fun ComposeUiTest.agentEditsAndAddsItsOldTwin(controller: DocumentTimelineController) {
        val longer = pulse.copy(durationMs = 400)
        agentEdit(controller) { it.withProse(listOf(enter, longer)) }
        agentEdit(controller) { it.withProse(listOf(enter, longer, pulse)) }
    }

    @Test
    fun barMenuStaysWithItsAnimationOverSeveralEdits() = runComposeUiTest {
        val controller = controller(enter, pulse)
        showTimeline(controller)
        openBarMenu(controller, buildIndex = 1)

        agentEditsAndAddsItsOldTwin(controller)
        onNodeWithTag("ciacola-track-menu-delete", useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals(listOf(enter, pulse), controller.builds())
    }

    @Test
    fun listMenuStaysWithItsAnimationOverSeveralEdits() = runComposeUiTest {
        val controller = controller(enter, pulse)
        showAnimatePane(controller)
        onNodeWithTag("ciacola-animate-build-row-menu-1", useUnmergedTree = true).performClick()
        waitForIdle()

        agentEditsAndAddsItsOldTwin(controller)
        onNodeWithText("Delete").performClick()
        waitForIdle()

        assertEquals(listOf(enter, pulse), controller.builds())
    }

    @Test
    fun listMenuClosesWhenItsAnimationIsGoneAndStaysClosed() = runComposeUiTest {
        val controller = controller(enter, pulse, jiggle)
        showAnimatePane(controller)
        onNodeWithTag("ciacola-animate-build-row-menu-1", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-animate-build-row-popup-1", useUnmergedTree = true).assertExists()

        agentEdit(controller) { it.withProse(listOf(enter, jiggle)) }
        onNodeWithTag("ciacola-animate-build-row-popup-1", useUnmergedTree = true).assertDoesNotExist()

        agentEdit(controller) { it.withProse(listOf(enter, pulse, jiggle)) }
        onNodeWithTag("ciacola-animate-build-row-popup-1", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun buildStepMenuClosesWhenAStepIsAdded() = runComposeUiTest {
        val controller = controller(enter)
        showTimeline(controller)
        onNodeWithTag("ciacola-header-beat-s001-1", useUnmergedTree = true).performMouseInput { rightClick(center) }
        waitForIdle()
        onNodeWithTag("ciacola-beat-menu-delete", useUnmergedTree = true).assertExists()

        agentEdit(controller) { deck ->
            deck.copy(slides = deck.slides.map { if (it.id == "s001") it.copy(beats = it.beats + BeatSpec()) else it })
        }

        onNodeWithTag("ciacola-beat-menu-delete", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun slideMenuActsOnTheSlideItWasOpenedForWhenPlaybackPagesTheTimeline() = runComposeUiTest {
        val controller = TimelineFixtures.controller(TimelineFixtures.largeDeck())
        var acted: String? = null
        TimelineSlideMenus.register(controller) { slideId ->
            listOf(CiacolaContextMenuEntry.Action(label = "Delete slide", testTag = "slide-menu-delete") { acted = slideId })
        }
        showTimeline(controller)
        val surface = TimelineSurface.Docked
        val viewport = controller.viewport
        val clip = buildHeaderBandEntries(controller.snapshot).filterIsInstance<HeaderBandEntry.Slide>().first { it.slideId == "big-1" }
        // About three slides fit, from the start of the deck.
        runOnIdle {
            viewport.markSurfaceActive(surface)
            viewport.setZoomDpPerMs(150f / (clip.endMs - clip.startMs), anchorX = 0f, surface = surface)
            viewport.scrollHorizontallyTo(0f, surface)
            controller.togglePlayback()
        }
        waitForIdle()

        // On the clip, away from its Build Step ticks and its transitions.
        val stepMs = requireNotNull(controller.snapshot.beatHeader("big-1", 1)).startMs
        val (from, to) = listOf(clip.startMs to stepMs, stepMs to clip.endMs).maxBy { it.second - it.first }
        val pointerX = viewport.xForTime((from + to) / 2f, surface)
        onNodeWithTag("ciacola-timeline-header-segments", useUnmergedTree = true).performMouseInput {
            rightClick(Offset(pointerX, height / 2f))
        }
        waitForIdle()
        onNodeWithTag("slide-menu-delete", useUnmergedTree = true).assertExists()

        // The playhead plays on to the right edge, so the timeline turns to its next page.
        val nearRightEdgeMs = viewport.timeForX(viewport.viewportWidthPx(surface) * 0.95f, surface).toInt()
        runOnIdle { controller.syncPlayheadFromStage(nearRightEdgeMs) }
        waitForIdle()
        assertTrue(viewport.timeForX(pointerX, surface) > clip.endMs, "Another slide is at that point now")
        onNodeWithTag("slide-menu-delete", useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals("big-1", acted)
    }
}

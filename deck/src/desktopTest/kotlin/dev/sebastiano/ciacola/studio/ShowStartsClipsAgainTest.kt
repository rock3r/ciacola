package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckClipControls
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.element.DocumentStageDirectEditOverlay
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A mode change keeps the slide composed, so nothing on it starts again by itself. Animated images start
 * again when a show starts and when it ends, which also ends a pause of the show.
 */
@OptIn(ExperimentalTestApi::class)
class ShowStartsClipsAgainTest {
    private val doc = DeckDocument(id = "show-start", slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec()))))

    /** How many times [action] starts the animated images again. */
    private fun restartsOf(action: () -> Unit): Int {
        val before = DeckClipControls.restartEpoch
        action()
        return DeckClipControls.restartEpoch - before
    }

    @Test
    fun aNewShowStartsTheAnimatedImagesOnce() {
        val shows = mapOf<String, (StudioWorkspaceController) -> Unit>(
            "Present" to { it.switchMode(StudioMode.Present) },
            "Present from the presenter view" to { it.markPresentMode() },
            // As in the app, where closing the tools can mark Present before the switch does.
            "Present with both" to {
                it.onEnterCleanShowMode = { it.markPresentMode() }
                it.switchMode(StudioMode.Present)
            },
            "full screen" to { it.syncFullscreenPresenting(true) },
        )
        for (from in listOf(StudioMode.Edit, StudioMode.Review)) {
            for ((name, start) in shows) {
                val workspace = testWorkspace(doc)
                workspace.switchMode(from)
                assertEquals(1, restartsOf { start(workspace) }, "$name from $from")
            }
        }
    }

    @Test
    fun aShowThatRunsKeepsItsAnimatedImages() {
        val workspace = testWorkspace(doc)
        workspace.switchMode(StudioMode.Present)
        assertEquals(0, restartsOf { workspace.switchMode(StudioMode.Present) }, "Present again")
        assertEquals(0, restartsOf { workspace.markPresentMode() }, "Present again from the presenter view")
        assertEquals(0, restartsOf { workspace.syncFullscreenPresenting(true) }, "into full screen")
        assertEquals(0, restartsOf { workspace.syncFullscreenPresenting(false) }, "out of full screen")
    }

    @Test
    fun theEndOfAShowLeavesNoPausedImage() {
        val ends = mapOf<String, (StudioWorkspaceController) -> Unit>(
            "Edit" to { it.switchMode(StudioMode.Edit) },
            "Review" to { it.switchMode(StudioMode.Review) },
            "an inspector tab" to { it.selectTabInStudio(StudioInspectorTab.Animate) },
        )
        for ((name, end) in ends) {
            val workspace = testWorkspace(doc)
            workspace.switchMode(StudioMode.Present)
            assertEquals(1, restartsOf { end(workspace) }, name)
        }
        val workspace = testWorkspace(doc)
        workspace.syncFullscreenPresenting(true)
        assertEquals(1, restartsOf { workspace.syncFullscreenPresenting(false) }, "out of full screen in Edit")
    }

    @Test
    fun theSlideStaysComposedInEveryMode() = runComposeUiTest {
        val workspace = testWorkspace(doc)
        workspace.elementController.selectLocation("s1", 0)
        var builds = 0
        val deck = Storyboard.build(title = "Kept") {
            scene(frames = listOf(0)) { remember { Any().also { builds++ } } }
        }
        setContent {
            val animatic = rememberAnimatic(storyboard = { deck })
            val timelineWindow = rememberDocumentTimelineWindow(controller = workspace.timelineController, initialDocked = true)
            SideEffect { workspace.timelineWindow = timelineWindow }
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(320.dp, 180.dp)) {
                    DocumentStageDirectEditOverlay(
                        controller = workspace.elementController,
                        enabled = workspace.isElementPickingEnabled,
                        ownsStageKeys = false,
                    ) { Easel(animatic) }
                }
            }
        }
        waitForIdle()
        val first = builds
        for (mode in listOf(StudioMode.Present, StudioMode.Edit, StudioMode.Review, StudioMode.Present, StudioMode.Edit)) {
            runOnIdle { workspace.switchMode(mode) }
            waitForIdle()
            val overlays = onAllNodesWithTag("ciacola-doc-stage-direct-edit").fetchSemanticsNodes().size
            assertEquals(if (mode == StudioMode.Edit) 1 else 0, overlays, "the overlay in $mode")
            assertEquals(first, builds, "the slide is not built again for $mode")
        }
    }
}

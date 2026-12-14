package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * The timeline window takes its arguments once each frame is applied, never while composing (#228).
 * Each test reads a field in the same composition, right after the call that used to set it there: it
 * must still hold the value from before.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineWindowCompositionPurityTest {

    @Test
    fun theWindowSwapsItsControllerAndDockContentOnlyAfterTheFrameIsApplied() = runComposeUiTest {
        val first = TimelineFixtures.controller()
        val second = TimelineFixtures.controller()
        val issues: @Composable () -> Unit = {}
        var controller by mutableStateOf(first)
        var issuesOpen by mutableStateOf(false)
        val controllerWhileComposing = mutableListOf<DocumentTimelineController>()
        val issuesWhileComposing = mutableListOf<Boolean>()
        lateinit var window: DocumentTimelineWindow
        setContent {
            val current = controller
            window = rememberDocumentTimelineWindow(
                controller = current,
                initialDocked = true,
                alternateBottomContent = if (issuesOpen) issues else null,
            )
            Snapshot.withoutReadObservation {
                controllerWhileComposing += window.controller
                issuesWhileComposing += window.alternateBottomContent != null
            }
        }
        waitForIdle()
        runOnIdle {
            controller = second
            issuesOpen = true
        }
        waitForIdle()

        assertEquals(listOf(first, first), controllerWhileComposing.take(2), "the controller changes after the frame is applied")
        assertEquals(listOf(false, false), issuesWhileComposing.take(2), "the dock content changes after the frame is applied")
        assertSame(second, window.controller)
        assertSame(issues, window.alternateBottomContent)
    }

    @Test
    fun theFirstFrameAlreadyHoldsTheOverlayAndChromeArguments() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        val overlay: @Composable () -> Unit = {}
        lateinit var window: DocumentTimelineWindow
        val overlayWhileComposing = mutableListOf<(@Composable () -> Unit)?>()
        setContent {
            window = rememberDocumentTimelineWindow(
                controller = controller,
                fullWindowOverlayContent = overlay,
                showStudioChrome = false,
            )
            overlayWhileComposing += Snapshot.withoutReadObservation { window.fullWindowOverlayContent }
        }
        waitForIdle()

        assertSame(overlay, overlayWhileComposing.first(), "the overlay is there from the first frame")
        assertEquals(false, window.showStudioChrome)
    }

    @Test
    fun aCallbackTheHostSetsAfterTheCallIsKept() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        var recompose by mutableIntStateOf(0)
        val hostSaver: (Float) -> Unit = {}
        lateinit var window: DocumentTimelineWindow
        setContent {
            recompose
            window = rememberDocumentTimelineWindow(controller = controller, initialDocked = true)
            window.onSplitFractionChanged = hostSaver
        }
        waitForIdle()
        runOnIdle { recompose++ }
        waitForIdle()

        assertSame(hostSaver, window.onSplitFractionChanged, "an argument that did not change does not clear it")
    }
}

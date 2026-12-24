package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Full screen opened from Edit only hides the timeline. The stage must play as in Present all the same. */
@OptIn(ExperimentalTestApi::class)
class FullScreenFromEditTest {
    private val doc = DeckDocument(
        id = "full-screen",
        slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec(autoAdvanceMs = 1_000), BeatSpec()))),
    )

    @Test
    fun timedStepsRunInFullScreenAndNotInEdit() = runComposeUiTest {
        val deck = Storyboard.build(title = "Full screen") { scene(frames = listOf(0, 1, 2)) {} }
        val workspace = testWorkspace(doc)
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope
        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { deck })
            val timelineWindow = rememberDocumentTimelineWindow(controller = workspace.timelineController, initialDocked = true)
            SideEffect { workspace.timelineWindow = timelineWindow }
            val session = remember { RenderSession.forPresent(documentProvider = { doc }) }
            StageAutoAdvanceEffect(animatic = animatic, session = session, presenter = { null }, workspace = workspace, isScrubbing = false)
            Box(Modifier.size(320.dp, 180.dp)) { Easel(animatic) }
        }
        waitForIdle()
        fun stepAndWait(): Storyboard.Index {
            runOnIdle { scope.launch { animatic.advance(AdvanceDirection.Forward) } }
            mainClock.advanceTimeBy(5_000)
            waitForIdle()
            return animatic.currentIndex
        }
        assertEquals(Storyboard.Index(0, 1), stepAndWait(), "in Edit the author stays on the timed step")

        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(0, 0)) } }
        workspace.syncFullscreenPresenting(true)
        waitForIdle()

        assertEquals(true, workspace.isStudioOpen, "full screen only hides the timeline")
        assertEquals(Storyboard.Index(0, 2), stepAndWait(), "in full screen the timed step runs")
    }
}

internal fun testWorkspace(doc: DeckDocument): StudioWorkspaceController {
    val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
    return StudioWorkspaceController(
        store = store,
        timelineController = DocumentTimelineController(store = store),
        elementController = DocumentElementInspectorController(store = store),
        themeController = DocumentThemeInspectorController(store = store),
        lintController = DocumentDeckLintController(store = store),
    )
}

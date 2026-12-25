package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.StagePreview
import dev.sebastiano.ciacola.timeline.StageTransitionPreview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What the author left open in Edit does not reach the audience: a half-played animation, an entered specimen, or the preview of a pick. */
@OptIn(ExperimentalTestApi::class)
class PresentStartsCleanTest {
    private val store = createLoadedTestDeckStore(withAnimatedFirstStep(loadFoundationTestDocument(), slideIndex = 1))
    private val timeline = DocumentTimelineController(store)
    private var presenting by mutableStateOf(false)
    private lateinit var animatic: Animatic
    private lateinit var scope: CoroutineScope

    /** [document] with an element that enters on the first Build Step of the slide at [slideIndex]. */
    private fun withAnimatedFirstStep(document: DeckDocument, slideIndex: Int): DeckDocument = document.copy(
        slides = document.slides.mapIndexed { index, slide ->
            if (index != slideIndex) return@mapIndexed slide
            val entering = slide.nodes.first { it.text != null }
            slide.copy(nodes = slide.nodes.map { if (it.id == entering.id) it.copy(builds = listOf(Build.Enter(beat = 0, effect = "rise", durationMs = 600))) else it })
        },
    )

    private fun ComposeUiTest.showStage() {
        val storyboard = buildFoundationTestStoryboard(store = store)
        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { storyboard })
            TimelineAnimaticSyncEffects(timelineController = timeline, animatic = animatic, appScope = scope, paused = presenting)
            Box(Modifier.size(480.dp, 270.dp)) { Easel(animatic) }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.next() {
        runOnIdle { scope.launch { animatic.advance(AdvanceDirection.Forward) } }
        mainClock.advanceTimeBy(20_000)
        waitForIdle()
    }

    @Test
    fun aPlayheadInsideAnAnimationDoesNotFreezeTheFirstStep() = runComposeUiTest {
        showStage()
        next() // Away from the start of the deck, which is where a broken jump would land.
        val snap = timeline.snapshot.snapshot
        val span = snap.stateSpans.filter { it.sceneIndex == 0 && !it.isBoundary && it.durationMs > 100 }[1]
        runOnIdle { timeline.seekToMs(span.startMs + span.durationMs / 2, isTimelineScrub = true) }
        waitForIdle()
        assertTrue(animatic.activeFraction in 0.2f..0.8f, "the scrub parks the stage inside the animation")
        val (scene, step) = animatic.presentedLocation()

        presenting = true
        waitForIdle()

        assertEquals(0f, animatic.activeFraction)
        assertEquals(animatic.activeFromStateIndex, animatic.activeToStateIndex, "the stage rests")
        assertEquals(Storyboard.Index(scene, step), animatic.currentIndex, "on the step that Studio showed")

        next()
        assertEquals(Storyboard.Index(scene, step + 1), animatic.currentIndex, "the first press plays a whole step")
    }

    @Test
    fun theStartOfALaterSlideShowsItsWholeFirstStep() = runComposeUiTest {
        showStage()
        val first = timeline.snapshot.beatHeaders.first { it.sceneIndex > 0 && it.beatIndex == 0 && it.segmentMs > 0 }
        runOnIdle { timeline.seekToMs(first.startMs, allowCrossSlide = true) } // As a click on the step's tick does.
        waitForIdle()
        val parked = animatic.stateDescriptors[animatic.activeFromStateIndex]
        assertTrue(parked.isBoundaryStart && parked.sceneIndex == first.sceneIndex, "the stage waits before the first step")

        presenting = true
        waitForIdle()

        val shown = animatic.stateDescriptors[animatic.activeFromStateIndex]
        assertFalse(shown.isBoundaryStart, "the first step is on screen")
        assertEquals(animatic.activeFromStateIndex, animatic.activeToStateIndex, "the stage rests")
        assertEquals(Storyboard.Index(first.sceneIndex, 0), animatic.currentIndex)
    }

    @Test
    fun aStepThatPlaysWhenPresentStartsIsNotCutShort() = runComposeUiTest {
        showStage()
        mainClock.autoAdvance = false
        scope.launch { animatic.advance(AdvanceDirection.Forward) }
        var frames = 0
        while (animatic.activeFraction !in 0.05f..0.5f && frames++ < 200) mainClock.advanceTimeByFrame()
        val before = animatic.activeFraction
        assertTrue(before in 0.05f..0.5f, "the step plays: $before")

        presenting = true
        repeat(3) { mainClock.advanceTimeByFrame() }

        assertTrue(animatic.activeFraction > before, "it plays on: $before, then ${animatic.activeFraction}")
    }

    private fun workspace(capture: DocumentKeyboardCaptureController = DocumentKeyboardCaptureController()) = StudioWorkspaceController(
        store = store,
        timelineController = timeline,
        elementController = DocumentElementInspectorController(store = store),
        themeController = DocumentThemeInspectorController(store = store),
        lintController = DocumentDeckLintController(store = store),
        keyboardController = capture,
    )

    private fun workspaceWithEnteredSpecimen(capture: DocumentKeyboardCaptureController): StudioWorkspaceController {
        capture.enterInteractive("s1", "keys")
        return workspace(capture)
    }

    private fun preview(): StagePreview =
        StageTransitionPreview("s1", "s2", TransitionSpec(type = TransitionType.Push), sweepMs = 3000, once = true)

    @Test
    fun theAnimationOfAPickDoesNotCoverTheSlideInAnotherMode() {
        val ways = mapOf<String, (StudioWorkspaceController) -> Unit>(
            "Present" to { it.switchMode(StudioMode.Present) },
            "Present from the presenter view" to { it.markPresentMode() },
            "full screen" to { it.syncFullscreenPresenting(true) },
            "Review" to { it.switchMode(StudioMode.Review) },
        )
        for ((name, start) in ways) {
            val workspace = workspace()
            timeline.stagePreview = preview()
            workspace.switchMode(StudioMode.Edit)
            assertNotNull(timeline.stagePreview, "Edit is on already")
            start(workspace)
            assertNull(timeline.stagePreview, name)
        }
    }

    @Test
    fun undoAndRedoStopTheAnimationOfAPick() {
        val workspace = workspace()
        store.edit("Rename") { it.copy(title = "Another title") }
        timeline.stagePreview = preview()
        assertTrue(workspace.undo())
        assertNull(timeline.stagePreview, "undo")
        timeline.stagePreview = preview()
        assertTrue(workspace.redo())
        assertNull(timeline.stagePreview, "redo")
    }

    @Test
    fun aSpecimenEnteredInEditGivesTheKeysBackToTheDeck() {
        val ways = mapOf<String, (StudioWorkspaceController) -> Unit>(
            "Present" to { it.switchMode(StudioMode.Present) },
            "Present from the presenter view" to { it.markPresentMode() },
            "full screen" to { it.syncFullscreenPresenting(true) },
        )
        for ((name, start) in ways) {
            val capture = DocumentKeyboardCaptureController()
            val workspace = workspaceWithEnteredSpecimen(capture)
            assertTrue(capture.isCaptured)
            start(workspace)
            assertFalse(capture.isCaptured, name)
        }
    }

    @Test
    fun aSpecimenEnteredWhilePresentingKeepsTheKeys() {
        val capture = DocumentKeyboardCaptureController()
        val workspace = workspaceWithEnteredSpecimen(capture)
        workspace.switchMode(StudioMode.Present)
        workspace.syncFullscreenPresenting(true)
        capture.enterInteractive("s1", "keys")
        workspace.syncFullscreenPresenting(true)
        assertTrue(capture.isCaptured)
    }
}

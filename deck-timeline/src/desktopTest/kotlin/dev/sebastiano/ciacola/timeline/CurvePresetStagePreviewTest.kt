package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyPress
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurvePresetCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.decorateInTheme

/** Picking a curve preset plays the animation once on stage with the new curve, and stops when the person moves on. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class CurvePresetStagePreviewTest {

    private val pop: Curve = checkNotNull(CurvePresetCatalog.find("keynote.pop")).curve

    private fun DocumentTimelineController.buildTrack(nodeId: String) = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.nodeId == nodeId }

    private fun DocumentTimelineController.build(nodeId: String): Build =
        store.document.slides.flatMap { it.nodes }.first { it.id == nodeId }.builds.single()

    private fun controllerOnFirstSlide(): DocumentTimelineController =
        TimelineFixtures.controller().apply { updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1) }

    @Test
    fun `a picked curve plays the build once with that curve, without another edit`() {
        val controller = controllerOnFirstSlide()
        val ref = controller.buildTrack("s1:prose")
        controller.updateTrackCurve(ref, pop, useActiveGesture = false)
        val document = controller.store.document
        val history = controller.store.undoHistoryLabels()
        val playhead = controller.playheadMs

        assertTrue(controller.playPickedCurve(ref))

        val preview = assertIs<StageEffectPreview>(controller.stagePreview)
        assertTrue(preview.once, "a picked curve plays once")
        assertEquals(pop, preview.build.curve)
        assertEquals(controller.build("s1:prose"), preview.build)
        assertEquals(ref.buildIndex, preview.buildIndex)
        assertEquals(1, preview.restStep, "the rest of the slide stays as the stage shows it")
        val scene = checkNotNull(StagePreviewDocuments.scene(document, preview))
        val nodes = scene.document.slides.single { !it.skipped }.nodes
        assertEquals(scene.to.frame, nodes.single { it.id == "s1:prose" }.builds.single().beat, "only the picked build plays")
        assertEquals(scene.from.frame, nodes.single { it.id == "s1:aside" }.builds.single().beat, "the same-step aside stays built")
        assertSame(document, controller.store.document, "the preview never edits the document")
        assertEquals(history, controller.store.undoHistoryLabels(), "the preview adds no undo step")
        assertEquals(playhead, controller.playheadMs, "the preview never moves the playhead")
    }

    @Test
    fun `nothing plays while the stage shows another slide`() {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s002", sceneIndex = 1, beatIndex = 0)
        assertFalse(controller.playPickedCurve(controller.buildTrack("s1:prose")))
        assertNull(controller.stagePreview)
    }

    @Test
    fun `nothing plays for a specimen track or a loop`() {
        val controller = controllerOnFirstSlide()
        val others = controller.snapshot.trackRefsByTrackId.values.filter {
            it is DocumentTimelineTrackRef.SpecimenTrackBar || it is DocumentTimelineTrackRef.LoopTrackBar
        }
        assertTrue(others.isNotEmpty())
        for (ref in others) assertFalse(controller.playPickedCurve(ref))
        assertNull(controller.stagePreview)
    }

    @Test
    fun `a picked transition curve plays the transition once between its slides`() {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s002", sceneIndex = 1, beatIndex = 1)
        assertTrue(controller.playPickedTransitionCurve("s002", "s003"))
        val preview = assertIs<StageTransitionPreview>(controller.stagePreview)
        assertTrue(preview.once)
        assertEquals("s002", preview.fromSlideId)
        assertEquals("s003", preview.toSlideId)
    }

    @Test
    fun `stopping ends only a play-once preview, and only the one it names`() {
        val controller = controllerOnFirstSlide()
        val ref = controller.buildTrack("s1:prose")
        val hover = StageEffectPreview("s001", "s1:prose", ref.buildIndex, controller.build("s1:prose"), sweepMs = 500)
        controller.stagePreview = hover
        assertFalse(controller.stopPlayOncePreview(), "a hover preview belongs to its picker")
        assertSame(hover, controller.stagePreview)

        controller.playPickedCurve(ref)
        val first = checkNotNull(controller.stagePreview)
        controller.updateTrackCurve(ref, Curve.Preset("linear"), useActiveGesture = false)
        controller.playPickedCurve(ref)
        val second = checkNotNull(controller.stagePreview)
        assertFalse(controller.stopPlayOncePreview(first), "a new pick is not stopped by the old one's end")
        assertSame(second, controller.stagePreview)
        assertTrue(controller.stopPlayOncePreview(second))
        assertNull(controller.stagePreview)
        assertFalse(controller.stopPlayOncePreview())
    }

    @Test
    fun `stepping, playing or scrubbing moves on from where the preview started`() {
        val controller = controllerOnFirstSlide()
        val anchor = controller.playOnceAnchor()
        assertFalse(controller.movedOnFrom(anchor))

        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 0)
        assertTrue(controller.movedOnFrom(anchor), "stepping to another Build Step")
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        assertFalse(controller.movedOnFrom(anchor))

        controller.isScrubbingRuler = true
        assertTrue(controller.movedOnFrom(anchor), "scrubbing the ruler")
        controller.isScrubbingRuler = false

        controller.isPlaying = true
        assertTrue(controller.movedOnFrom(anchor), "playing")
    }

    @Test
    fun `Esc in the timeline stops the preview before it clears the selection`() {
        val controller = controllerOnFirstSlide()
        val ref = controller.buildTrack("s1:prose")
        controller.selectTrack(ref.trackId)
        controller.playPickedCurve(ref)
        val selection = controller.selection

        assertTrue(controller.cancelInnermost())
        assertNull(controller.stagePreview)
        assertEquals(selection, controller.selection, "the first Esc only stops the preview")
    }

    @Test
    fun `picking a quick curve in the Animate pane applies it in one step and plays it, and Esc stops it`() = runComposeUiTest {
        val controller = controllerOnFirstSlide()
        val ref = controller.buildTrack("s1:prose")
        controller.selectTrack(ref.trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(480.dp, 1400.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        val historyBefore = controller.store.undoHistoryLabels().size

        onNodeWithTag("ciacola-inspector-curve-pop", useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals(pop, controller.build("s1:prose").curve, "the pick applies the preset as before")
        assertEquals(historyBefore + 1, controller.store.undoHistoryLabels().size, "one undo step, for the pick only")
        val preview = assertIs<StageEffectPreview>(controller.stagePreview)
        assertTrue(preview.once)
        assertEquals(pop, preview.build.curve)

        val quick = quickCurveSegments()
        quick.requestFocus()
        waitForIdle()
        quick.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertNull(controller.stagePreview, "Esc stops the preview")
        assertEquals(ref.trackId, (controller.selection as? DocumentTimelineSelection.Track)?.trackId, "and keeps the selection")
    }

    @Test
    fun `a held Esc stops the preview once and does not walk on down the Escape chain`() = runComposeUiTest {
        val controller = controllerOnFirstSlide()
        controller.selectTrack(controller.buildTrack("s1:prose").trackId)
        // Stands in for the stage's Escape chain, which clears the selected element once per press.
        var chainHits = 0
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(
                    Modifier
                        .size(480.dp, 1400.dp)
                        .shortcut(StudioActions.Cancel, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { chainHits++ },
                ) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-inspector-curve-pop", useUnmergedTree = true).performClick()
        waitForIdle()
        assertTrue(controller.stagePreview?.once == true)
        quickCurveSegments().requestFocus()
        waitForIdle()
        fun escape(type: KeyEventType) {
            onRoot().performKeyPress(KeyEvent(Key.Escape, type))
            waitForIdle()
        }

        escape(KeyEventType.KeyDown)
        assertNull(controller.stagePreview, "the first press stops the preview")
        escape(KeyEventType.KeyDown)
        escape(KeyEventType.KeyDown)
        assertEquals(0, chainHits, "the auto-repeats of that press stay with it")

        escape(KeyEventType.KeyUp)
        escape(KeyEventType.KeyDown)
        assertEquals(1, chainHits, "a new press goes on down the chain")
    }

    @Test
    fun `Esc on the docked stage stops a preview that plays with nothing selected in the timeline`() = runComposeUiTest {
        val controller = controllerPreviewingAnUndoneAnimation()
        val window = DocumentTimelineWindow(controller = controller, initialDocked = true, initialExpanded = false)
        assertHeldEscStopsOnlyThePreview(controller, focus = { onNodeWithTag("fake-stage").requestFocus() }) {
            window.decorator.decorateInTheme(isDark = true) {
                Box(Modifier.size(320.dp, 180.dp).testTag("fake-stage").focusable())
            }
        }
    }

    @Test
    fun `Esc in the detached timeline window stops a preview that plays with nothing selected`() = runComposeUiTest {
        val controller = controllerPreviewingAnUndoneAnimation()
        val window = DocumentTimelineWindow(controller = controller, initialDetachedVisible = true)
        // The window root holds the keyboard when the window opens.
        assertHeldEscStopsOnlyThePreview(controller, focus = {}) { window.Content() }
    }

    /**
     * Adding an animation plays it once. Undo during that preview removes the animation and its row,
     * so the timeline has no selection, and the preview still plays.
     */
    private fun controllerPreviewingAnUndoneAnimation(): DocumentTimelineController {
        val controller = controllerOnFirstSlide()
        assertTrue(controller.addBuild("s001", "pulse-a", Build.Enter(beat = 1, effect = "dissolve", durationMs = 200)))
        controller.playChosenBuild("s001", "pulse-a", 0)
        controller.performUndo()
        assertEquals(DocumentTimelineSelection.None, controller.selection, "precondition: nothing is selected")
        assertTrue(controller.stagePreview?.once == true, "precondition: the preview still plays")
        return controller
    }

    private fun ComposeUiTest.assertHeldEscStopsOnlyThePreview(
        controller: DocumentTimelineController,
        focus: () -> Unit,
        content: @Composable () -> Unit,
    ) {
        // Stands in for Studio's Escape chain, which clears the selected element once per press.
        var chainHits = 0
        setKeymapContent {
            Box(
                Modifier
                    .size(1_280.dp, 800.dp)
                    .shortcut(StudioActions.Cancel, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { chainHits++ },
            ) { content() }
        }
        waitForIdle()
        focus()
        waitForIdle()
        fun escape(type: KeyEventType) {
            onRoot().performKeyPress(KeyEvent(Key.Escape, type))
            waitForIdle()
        }

        escape(KeyEventType.KeyDown)
        assertNull(controller.stagePreview, "the first press stops the preview")
        repeat(2) { escape(KeyEventType.KeyDown) }
        assertEquals(0, chainHits, "and goes no further down the chain, however long it is held")

        escape(KeyEventType.KeyUp)
        escape(KeyEventType.KeyDown)
        assertEquals(1, chainHits, "a new press goes on down the chain")
        escape(KeyEventType.KeyUp)
    }

    /** The quick curves' Jewel segmented control: the focusable group inside the tagged control. */
    private fun ComposeUiTest.quickCurveSegments() = onNode(
        hasAnyAncestor(hasTestTag("ciacola-inspector-curve-quick-segments")) and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup),
        useUnmergedTree = true,
    )
}

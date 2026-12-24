package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.KeyInjectionScope
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The stage's element keys, pressed for real through the Story window's keymap bindings. */
@OptIn(ExperimentalTestApi::class)
class StageElementKeysTest {

    // The element clipboard is shared by the whole process.
    @BeforeTest
    @AfterTest
    fun emptyClipboard() = DocumentElementArrangeOps.clearNodeClipboardForTests()

    private class Scene(
        val store: DeckDocumentStore,
        val element: DocumentElementInspectorController,
        val capture: DocumentKeyboardCaptureController,
        /** The build steps the playhead's arrows asked for: the arrows the stage left alone. */
        val playheadSteps: List<Int>,
    ) {
        fun nodeIds(slide: Int = 0): List<String> = store.document.slides[slide].nodes.map { it.id }

        fun frame(id: String): FrameSpec = store.document.slides[0].nodes.first { it.id == id }.frame!!
    }

    private fun document() = DeckDocument(
        id = "stage-element-keys",
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "headline",
                        frame = FrameSpec(100.0, 100.0, 320.0, 64.0),
                        text = TextPayload(value = RichTextValue.Plain("Hello Stage")),
                    ),
                    NodeSpec(
                        id = "card",
                        frame = FrameSpec(400.0, 300.0, 200.0, 120.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent")),
                    ),
                    NodeSpec(
                        id = "late",
                        frame = FrameSpec(50.0, 500.0, 100.0, 100.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        builds = listOf(Build.Enter(beat = 1, effect = "dissolve")),
                    ),
                ),
            ),
            SlideSpec(id = "s2", beats = listOf(BeatSpec())),
        ),
    )

    /** A stage, another focusable panel and a text field under the Story window's keys. */
    private fun ComposeUiTest.showStudio(isMac: Boolean = false): Scene {
        val store = createLoadedTestDeckStore(document())
        val element = DocumentElementInspectorController(store = store)
        val capture = DocumentKeyboardCaptureController()
        val tracker = AuthoringTextInputFocusTracker()
        val steps = mutableListOf<Int>()
        var stageFocused by mutableStateOf(false)
        setContent {
            val timeline = remember { DocumentTimelineController(store = store).apply { onStepBeat = { steps += it } } }
            val workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    elementController = element,
                    themeController = DocumentThemeInspectorController(store = store),
                    timelineController = timeline,
                    lintController = DocumentDeckLintController(store = store),
                    keyboardController = capture,
                    isTextInputActiveProvider = { tracker.hasFocusedTextInput },
                    keymap = StudioKeymap(isMac = isMac),
                ).apply { isStageFocusedProvider = { stageFocused } }
            }
            workspace.timelineWindow = rememberDocumentTimelineWindow(controller = timeline, initialDocked = true)
            var text by remember { mutableStateOf("some text") }
            CompositionLocalProvider(LocalAuthoringTextInputTracker provides tracker) {
                Column(Modifier.size(800.dp, 500.dp).studioKeyTestHost(workspace)) {
                    Box(
                        Modifier.size(600.dp, 300.dp).onFocusChanged { stageFocused = it.hasFocus }.focusable().testTag("stage"),
                    )
                    Box(Modifier.size(600.dp, 40.dp).focusable().testTag("panel"))
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.trackAuthoringTextInputFocus().testTag("field"),
                    )
                }
            }
        }
        waitForIdle()
        runOnIdle { element.selectLocation("s1", 0) }
        return Scene(store, element, capture, steps)
    }

    /** Gives [tag] the keyboard and presses [keys] there. */
    private fun ComposeUiTest.pressOn(tag: String, keys: KeyInjectionScope.() -> Unit) {
        onNodeWithTag(tag).requestFocus()
        waitForIdle()
        onNodeWithTag(tag).performKeyInput(keys)
        waitForIdle()
    }

    private fun ComposeUiTest.select(scene: Scene, vararg ids: String) {
        runOnIdle { scene.element.selectNodes(ids.toSet()) }
        waitForIdle()
    }

    private fun KeyInjectionScope.ctrl(key: Key) = withKeyDown(Key.CtrlLeft) { pressKey(key) }

    private fun KeyInjectionScope.command(key: Key) = withKeyDown(Key.MetaLeft) { pressKey(key) }

    @Test
    fun deleteAndDuplicateNeedTheStageFocusedAndNoTextField() = runComposeUiTest {
        val scene = showStudio()
        val before = scene.store.document
        select(scene, "headline")

        pressOn("panel") { pressKey(Key.Delete) }
        pressOn("panel") { ctrl(Key.D) }
        assertEquals(before, scene.store.document, "with the keyboard on another panel, nothing is deleted or duplicated")

        pressOn("field") { pressKey(Key.Delete) }
        pressOn("field") { ctrl(Key.D) }
        assertEquals(before, scene.store.document, "a focused text field keeps its keys")

        pressOn("stage") { pressKey(Key.Delete) }
        assertEquals(listOf("card", "late"), scene.nodeIds(), "Delete deletes the selection")
        select(scene, "card")
        pressOn("stage") { pressKey(Key.Backspace) }
        assertEquals(listOf("late"), scene.nodeIds(), "Backspace does too")
    }

    @Test
    fun onLinuxCtrlDuplicatesAndMetaDoesNot() = runComposeUiTest {
        val scene = showStudio(isMac = false)
        select(scene, "headline")
        pressOn("stage") { command(Key.D) }
        assertEquals(3, scene.nodeIds().size, "Meta+D is not the Linux chord")
        pressOn("stage") { ctrl(Key.D) }
        assertEquals(4, scene.nodeIds().size)
        assertNotEquals("headline", scene.element.selectedNodeId, "the copy is selected")
    }

    @Test
    fun onMacCommandDuplicatesAndCtrlDoesNot() = runComposeUiTest {
        val scene = showStudio(isMac = true)
        select(scene, "headline")
        pressOn("stage") { ctrl(Key.D) }
        assertEquals(3, scene.nodeIds().size, "Ctrl+D is not the macOS chord")
        pressOn("stage") { command(Key.D) }
        assertEquals(4, scene.nodeIds().size)
    }

    @Test
    fun copyCutAndPasteMoveElementsWithinAndAcrossSlides() = runComposeUiTest {
        val scene = showStudio()
        select(scene, "headline")
        pressOn("stage") { ctrl(Key.C) }
        runOnIdle { scene.element.selectLocation("s2", 0) }
        pressOn("stage") { ctrl(Key.V) }
        assertEquals(1, scene.nodeIds(slide = 1).size, "the copy lands on the other slide")
        assertNotEquals("headline", scene.nodeIds(slide = 1).single(), "with an id of its own")
        assertEquals(listOf("headline", "card", "late"), scene.nodeIds(), "copying leaves the source alone")

        runOnIdle { scene.element.selectLocation("s1", 0) }
        select(scene, "card")
        pressOn("stage") { ctrl(Key.X) }
        assertEquals(listOf("headline", "late"), scene.nodeIds(), "cutting removes the source")
        pressOn("stage") { ctrl(Key.V) }
        assertEquals(3, scene.nodeIds().size, "and pasting brings it back")
    }

    @Test
    fun bracketsMoveTheSelectionForwardAndBackward() = runComposeUiTest {
        val scene = showStudio()
        select(scene, "headline")
        pressOn("stage") { ctrl(Key.RightBracket) }
        assertEquals(listOf("card", "headline", "late"), scene.nodeIds())
        pressOn("stage") { ctrl(Key.LeftBracket) }
        assertEquals(listOf("headline", "card", "late"), scene.nodeIds())
    }

    @Test
    fun selectAllTakesTheElementsOnThisBuildStepAndLeavesATextFieldAlone() = runComposeUiTest {
        val scene = showStudio()
        pressOn("field") { ctrl(Key.A) }
        assertTrue(scene.element.selectedNodeIds.isEmpty(), "a focused text field keeps Ctrl+A")

        pressOn("stage") { ctrl(Key.A) }
        assertEquals(setOf("headline", "card"), scene.element.selectedNodeIds, "the element that enters later is left out")
    }

    @Test
    fun arrowsNudgeByOneTenOrTwentyFiveAndUndoTakesTheNudgesBack() = runComposeUiTest {
        val scene = showStudio()
        select(scene, "headline", "card")

        pressOn("stage") { pressKey(Key.DirectionRight) }
        assertEquals(101.0, scene.frame("headline").x)
        assertEquals(401.0, scene.frame("card").x)
        pressOn("stage") { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionRight) } }
        assertEquals(111.0, scene.frame("headline").x)
        pressOn("stage") { withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionDown) } }
        assertEquals(110.0, scene.frame("headline").y)
        assertEquals(310.0, scene.frame("card").y)
        pressOn("stage") { withKeyDown(Key.AltLeft) { withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionLeft) } } }
        assertEquals(86.0, scene.frame("headline").x)
        assertEquals(386.0, scene.frame("card").x)
        assertTrue(scene.playheadSteps.isEmpty(), "a nudge never moves the playhead: ${scene.playheadSteps}")

        // Quick presses are one undo step (NudgeBurstUndoTest). On a slow machine these can be more.
        while (scene.store.canUndo) {
            pressOn("stage") { ctrl(Key.Z) }
            assertEquals(300.0, scene.frame("card").x!! - scene.frame("headline").x!!, "undo moves both elements together")
        }
        assertEquals(100.0, scene.frame("headline").x)
        assertEquals(400.0, scene.frame("card").x)
    }

    @Test
    fun arrowsGoToTheTextFieldOrThePlayheadWhenThereIsNothingToNudge() = runComposeUiTest {
        val scene = showStudio()
        val before = scene.store.document
        select(scene, "headline")
        pressOn("field") { pressKey(Key.DirectionRight) }
        assertEquals(before, scene.store.document, "arrows belong to the focused text field")
        assertTrue(scene.playheadSteps.isEmpty(), "and do not move the playhead from there")

        runOnIdle { scene.element.selectNode(null) }
        pressOn("stage") { pressKey(Key.DirectionRight) }
        assertEquals(listOf(1), scene.playheadSteps, "with nothing selected, the arrow steps the playhead")

        // `late` enters on the next build step, so it is not on the stage here.
        select(scene, "late")
        pressOn("stage") { pressKey(Key.DirectionRight) }
        assertEquals(listOf(1, 1), scene.playheadSteps, "an element that is not on this build step takes no arrows")
        assertEquals(before, scene.store.document)
    }

    @Test
    fun aCapturedKeyboardSpecimenKeepsTheArrowsAndSelectAll() = runComposeUiTest {
        val scene = showStudio()
        val before = scene.store.document
        select(scene, "headline")
        runOnIdle { scene.capture.enterInteractive(slideId = "s1", nodeId = "specimen") }
        waitForIdle()

        pressOn("stage") { pressKey(Key.DirectionRight) }
        pressOn("stage") { ctrl(Key.A) }
        assertEquals(before, scene.store.document, "arrows must reach the specimen, not nudge the element")
        assertEquals(setOf("headline"), scene.element.selectedNodeIds, "Ctrl+A must reach the specimen, not select all")

        runOnIdle { scene.capture.exitInteractive() }
        waitForIdle()
        pressOn("stage") { pressKey(Key.DirectionRight) }
        assertEquals(101.0, scene.frame("headline").x, "the stage has its keys back")
    }
}

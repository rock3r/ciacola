package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeysDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentStageDirectEditOverlay
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Slide commands that show the first build step of the slide on stage, while an element is dragged on a
 * later step. The drag began on that later step, so it must not be saved on the first one.
 */
@OptIn(ExperimentalTestApi::class)
class StudioStepChangeDuringStageMoveTest {

    private val node = "box"
    private val overlay = "ciacola-doc-stage-direct-edit"

    private fun fixture(): DeckDocument = DeckDocument(
        id = "step-change-during-stage-move",
        title = "Step change during a stage move",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "One box",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = node,
                        frame = FrameSpec(x = 160.0, y = 160.0, w = 400.0, h = 200.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FF0000")),
                        builds = listOf(
                            Build.Change(beat = 1, set = buildJsonObject { putJsonObject("frame") { put("x", 700.0) } }),
                        ),
                    ),
                ),
            ),
            SlideSpec(id = "s2", title = "Next", background = Fill.Solid("#111827")),
        ),
    )

    private fun workspace(): StudioWorkspaceController {
        val store = createLoadedTestDeckStore(fixture())
        val specimens = AllDocumentDecks.foundation.specimens
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
            keymap = StudioKeymap(isMac = false),
        ).apply {
            elementController.selectLocation("s1", 1)
            elementController.selectNode(node)
            elementController.editAllBuilds = false
        }
    }

    /** The Story window's key chain around a stage with its direct edit overlay, at half size. */
    private fun ComposeUiTest.showStudio(): StudioWorkspaceController {
        lateinit var workspace: StudioWorkspaceController
        val stageFocus = FocusRequester()
        setContent {
            workspace = remember { workspace() }
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp).studioKeyTestHost(workspace)) {
                    Box(Modifier.size(960.dp, 540.dp).focusRequester(stageFocus).focusable()) {
                        DocumentStageDirectEditOverlay(
                            controller = workspace.elementController,
                            stageScale = density.density * 0.5f,
                            ownsStageKeys = false,
                        )
                    }
                }
            }
        }
        runOnIdle {
            workspace.isStageFocusedProvider = { true }
            workspace.onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } }
            stageFocus.requestFocus()
        }
        waitForIdle()
        return workspace
    }

    private fun StudioWorkspaceController.box(): NodeSpec =
        store.document.slides.first { it.id == "s1" }.nodes.single()

    private fun ComposeUiTest.press(from: Offset) {
        val px = density.density
        onNodeWithTag(overlay).performMouseInput {
            moveTo(from)
            press()
            repeat(6) { moveBy(Offset(10f * px, 0f)) }
        }
        waitForIdle()
    }

    /** Presses the box where the second build step shows it and drags it right, without releasing. */
    private fun ComposeUiTest.startMove() = press(Offset(450f, 130f) * density.density)

    /** Drags further right and releases. */
    private fun ComposeUiTest.finishDrag() {
        val px = density.density
        onNodeWithTag(overlay).performMouseInput {
            repeat(4) { moveBy(Offset(10f * px, 0f)) }
            release()
        }
        waitForIdle()
    }

    private fun ComposeUiTest.pressSlideKeys(key: Key) {
        onRoot().performKeyInput { withKeysDown(listOf(Key.CtrlLeft, Key.AltLeft)) { pressKey(key) } }
        waitForIdle()
    }

    @Test
    fun moveSlideKeysDuringAMoveCancelIt() = runComposeUiTest {
        val workspace = showStudio()
        val element = workspace.elementController
        val before = workspace.box()

        startMove()
        assertNotNull(element.dragPreviewNodeId, "the drag moves the box")
        pressSlideKeys(Key.DirectionDown)
        assertEquals(listOf("s2", "s1"), workspace.store.document.slides.map { it.id }, "the slide moved down")
        assertEquals(0, element.activeBeat, "the slide shows its first build step")
        assertNull(element.dragPreviewNodeId, "the step change cancels the move with the button still down")

        finishDrag()
        assertEquals(before, workspace.box(), "the rest of the drag changes no build step")
        assertEquals(1, workspace.store.undoHistoryLabels().size, "only the slide move can be undone")
    }

    @Test
    fun renameSlideKeysDuringAMoveCancelIt() = runComposeUiTest {
        val workspace = showStudio()
        startMove()
        assertNotNull(workspace.elementController.dragPreviewNodeId, "the drag moves the box")
        pressSlideKeys(Key.R)
        assertEquals(0, workspace.elementController.activeBeat, "the slide shows its first build step")

        finishDrag()
        assertEquals(fixture().slides, workspace.store.document.slides)
        assertFalse(workspace.store.canUndo)
    }

    @Test
    fun renameSlideKeysDuringAResizeKeepItOnItsOwnStep() = runComposeUiTest {
        val workspace = showStudio()
        val before = workspace.box()
        val stage = onNodeWithTag(overlay).fetchSemanticsNode().boundsInRoot
        val handle = onNodeWithTag("ciacola-stage-resize-handle-$node-SE", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        press(handle.center - stage.topLeft)
        assertTrue(workspace.store.hasOpenTransaction, "the drag resizes the box")

        pressSlideKeys(Key.R)
        finishDrag()
        assertFalse(workspace.store.hasOpenTransaction)
        val box = workspace.box()
        assertEquals(before.frame, box.frame, "the first build step keeps its size")
        assertTrue(assertNotNull(JsonMergePatch.resolveNodeAtBeat(box, 1).frame?.w) > 400.0, "the second one is wider")
        assertEquals(1, workspace.store.undoHistoryLabels().size)
    }

    @Test
    fun aMoveWithNoStepChangeIsSavedOnItsOwnStep() = runComposeUiTest {
        val workspace = showStudio()
        startMove()
        finishDrag()
        val box = workspace.box()
        assertEquals(160.0, box.frame?.x, "the first build step keeps its place")
        assertTrue(assertNotNull(JsonMergePatch.resolveNodeAtBeat(box, 1).frame?.x) > 700.0, "the second one moved")
        assertEquals(1, workspace.store.undoHistoryLabels().size)
    }
}

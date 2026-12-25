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
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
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

/**
 * Undo and Redo while an element is dragged on the stage. The move writes nothing until release, so
 * Undo cancels it and keeps the edits made before it, and Redo waits for it to end.
 */
@OptIn(ExperimentalTestApi::class)
class StudioUndoDuringStageMoveTest {

    private val node = "box"
    private val overlay = "ciacola-doc-stage-direct-edit"

    private fun fixture(): DeckDocument = DeckDocument(
        id = "undo-during-stage-move",
        title = "Undo during a stage move",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "One box",
                background = Fill.Solid("#111827"),
                nodes = listOf(
                    NodeSpec(
                        id = node,
                        frame = FrameSpec(x = 160.0, y = 160.0, w = 400.0, h = 200.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FF0000")),
                    ),
                ),
            ),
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
            elementController.selectLocation("s1", 0)
            elementController.selectNode(node)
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

    private fun StudioWorkspaceController.x(): Double? =
        store.document.slides.first { it.id == "s1" }.nodes.first { it.id == node }.frame?.x

    /** Presses the box and drags it right, without releasing. */
    private fun ComposeUiTest.startMove() {
        val px = density.density
        onNodeWithTag(overlay).performMouseInput {
            moveTo(Offset(180f * px, 130f * px))
            press()
            repeat(6) { moveBy(Offset(10f * px, 0f)) }
        }
        waitForIdle()
    }

    /** Drags further right and releases. */
    private fun ComposeUiTest.finishMove() {
        val px = density.density
        onNodeWithTag(overlay).performMouseInput {
            repeat(4) { moveBy(Offset(10f * px, 0f)) }
            release()
        }
        waitForIdle()
    }

    private fun ComposeUiTest.pressUndoKeys() {
        onRoot().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) } }
        waitForIdle()
    }

    @Test
    fun undoKeysDuringAMoveCancelItAndKeepTheEditBeforeIt() = runComposeUiTest {
        val workspace = showStudio()
        val element = workspace.elementController
        runOnIdle { assertTrue(element.nudgeSelectedNodes(0.0, 25.0)) }
        val before = workspace.store.document
        val historyBefore = workspace.store.undoHistoryLabels()

        startMove()
        assertNotNull(element.dragPreviewNodeId, "the drag moves the box")

        pressUndoKeys()
        assertNull(element.dragPreviewNodeId, "Undo cancels the move with the button still down")
        assertEquals(before, workspace.store.document, "Undo keeps the edit before the move")

        finishMove()
        assertNull(element.dragPreviewNodeId)
        assertEquals(before, workspace.store.document, "the rest of the drag changes nothing")
        assertEquals(historyBefore, workspace.store.undoHistoryLabels(), "no undo step was added or taken")
        assertFalse(workspace.store.canRedo, "a cancelled move leaves nothing to redo")

        pressUndoKeys()
        assertEquals(fixture().slides, workspace.store.document.slides, "the next Undo takes back the edit before the move")
    }

    @Test
    fun undoDuringAMoveInADeckWithNothingToUndoCancelsIt() = runComposeUiTest {
        val workspace = showStudio()
        startMove()
        runOnIdle { assertTrue(workspace.undo(), "Undo had a move to cancel") }
        finishMove()
        assertEquals(160.0, workspace.x())
        assertFalse(workspace.store.canUndo)
    }

    @Test
    fun redoDuringAMoveDoesNothingAndTheMoveStillEnds() = runComposeUiTest {
        val workspace = showStudio()
        runOnIdle {
            assertTrue(workspace.elementController.nudgeSelectedNodes(0.0, 25.0))
            assertTrue(workspace.undo())
        }
        val before = workspace.store.document

        startMove()
        runOnIdle { assertFalse(workspace.redo(), "Redo waits for the move to end") }
        assertEquals(before, workspace.store.document)
        assertNotNull(workspace.elementController.dragPreviewNodeId, "the move goes on")

        finishMove()
        val moved = assertNotNull(workspace.store.document.slides.first().nodes.single().frame)
        assertTrue(assertNotNull(moved.x) > 160.0, "the box moved")
        assertEquals(160.0, moved.y, "the redone nudge never got into the move")
        assertEquals(1, workspace.store.undoHistoryLabels().size, "the move is one undo step")
    }

    @Test
    fun redoWithNoMoveStillRedoes() {
        val workspace = workspace()
        assertTrue(workspace.elementController.nudgeSelectedNodes(25.0, 0.0))
        val nudged = workspace.store.document
        assertTrue(workspace.undo())
        assertTrue(workspace.redo())
        assertEquals(nudged, workspace.store.document)
    }

    @Test
    fun leavingTheDeckOrTheModeDuringAMoveDropsIt() {
        val ways: List<Pair<String, StudioWorkspaceController.() -> Unit>> = listOf(
            "leaving the deck" to { prepareToLeaveDeck(this, elementController, presenterController = null) },
            "Review" to { switchMode(StudioMode.Review) },
            "Present" to { switchMode(StudioMode.Present) },
        )
        for ((name, leave) in ways) {
            val workspace = workspace()
            val before = workspace.store.document
            workspace.elementController.beginMultiDrag(node)
            workspace.elementController.updateMultiDrag(40.0, 0.0)

            workspace.leave()

            assertNull(workspace.elementController.dragPreviewNodeId, "$name ends the move")
            assertFalse(workspace.elementController.commitMultiDrag(40.0, 0.0), "$name: the release has nothing to move")
            assertEquals(before, workspace.store.document, name)
            assertFalse(workspace.store.canUndo, name)
        }
    }
}

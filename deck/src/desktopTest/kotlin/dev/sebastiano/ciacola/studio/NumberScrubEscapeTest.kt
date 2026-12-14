package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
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
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.NumberFieldScrubs
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

/**
 * Esc and Undo during a numeric field's label scrub (#504, Esc rule step 3). Each one cancels the
 * scrub and puts the value back, and the rest of the drag changes nothing: no edit and no undo step.
 */
@OptIn(ExperimentalTestApi::class)
class NumberScrubEscapeTest {

    private val node = "box"

    private fun fixture(): DeckDocument = DeckDocument(
        id = "number-scrub-escape",
        title = "Number scrub and Esc",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "One box",
                background = Fill.Solid("#111827"),
                nodes = listOf(
                    NodeSpec(
                        id = "box",
                        frame = FrameSpec(x = 160.0, y = 160.0, w = 400.0, h = 200.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FF0000")),
                    ),
                ),
            ),
        ),
    )
    private val xLabel = "ciacola-scrub-label-ciacola-doc-frame-x"

    @AfterTest
    fun noScrubLeftOver() {
        NumberFieldScrubs.cancel()
    }

    /** The Story window's key chain around a focusable stage, with the Design inspector beside it. */
    private fun ComposeUiTest.showStudio(): StudioWorkspaceController {
        val store = createLoadedTestDeckStore(fixture())
        val specimens = AllDocumentDecks.foundation.specimens
        lateinit var workspace: StudioWorkspaceController
        val stageFocus = FocusRequester()
        setContent {
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = DocumentTimelineController(store = store, specimens = specimens),
                    elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                    keymap = StudioKeymap(isMac = false),
                )
            }
            CiacolaJewelTheme(isDark = true) {
                Row(Modifier.size(1000.dp, 900.dp).studioKeyTestHost(workspace)) {
                    Box(Modifier.width(400.dp).fillMaxHeight().focusRequester(stageFocus).focusable().testTag("stage"))
                    Box(Modifier.width(380.dp).fillMaxHeight()) {
                        DocumentElementInspectorUi(controller = workspace.elementController, onCopyText = { true })
                    }
                }
            }
        }
        runOnIdle {
            workspace.isStageFocusedProvider = { true }
            workspace.onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } }
            workspace.elementController.selectLocation("s1", 0)
            workspace.elementController.selectNode(node)
            stageFocus.requestFocus()
        }
        waitForIdle()
        return workspace
    }

    private fun StudioWorkspaceController.x(): Double? =
        store.document.slides.first { it.id == "s1" }.nodes.first { it.id == node }.frame?.x

    /** Presses the X label and drags it right, without releasing. */
    private fun ComposeUiTest.startScrub() {
        onNodeWithTag(xLabel, useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            repeat(4) {
                moveBy(Offset(10f, 0f))
                advanceEventTime(30)
            }
        }
        waitForIdle()
    }

    /** Drags further right and releases. */
    private fun ComposeUiTest.finishScrub() {
        onNodeWithTag(xLabel, useUnmergedTree = true).performMouseInput {
            repeat(4) {
                moveBy(Offset(10f, 0f))
                advanceEventTime(30)
            }
            release()
        }
        waitForIdle()
    }

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
    }

    @Test
    fun escDuringALabelScrubPutsTheValueBackAndTheRestOfTheDragChangesNothing() = runComposeUiTest {
        val workspace = showStudio()
        val before = workspace.x()
        val undoBefore = workspace.store.undoLabel

        startScrub()
        assertNotEquals(before, workspace.x(), "the drag scrubs X")

        press(Key.Escape)
        assertEquals(before, workspace.x(), "Esc puts X back")
        assertFalse(NumberFieldScrubs.isScrubbing, "Esc stops the scrub")
        assertEquals(setOf(node), workspace.elementController.selectedNodeIds.toSet(), "the first Esc keeps the selection")

        finishScrub()
        assertEquals(before, workspace.x(), "the rest of the drag changes nothing")
        assertFalse(workspace.store.hasOpenTransaction)
        assertEquals(undoBefore, workspace.store.undoLabel, "no undo step was added")
    }

    @Test
    fun undoDuringALabelScrubCancelsItTooAndTheRestOfTheDragChangesNothing() = runComposeUiTest {
        val workspace = showStudio()
        val before = workspace.x()
        val undoBefore = workspace.store.undoLabel

        startScrub()
        assertNotEquals(before, workspace.x(), "the drag scrubs X")

        runOnIdle { workspace.undo() }
        waitForIdle()
        assertEquals(before, workspace.x(), "Undo puts X back")
        assertFalse(NumberFieldScrubs.isScrubbing, "Undo stops the scrub")

        finishScrub()
        assertEquals(before, workspace.x(), "the rest of the drag changes nothing")
        assertEquals(undoBefore, workspace.store.undoLabel, "no undo step was added")
    }
}

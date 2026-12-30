package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class DesignInspectorUiTest {

    private fun setup(): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        return store to c
    }

    @Test
    fun appBarOwnsUndoAndNoBeatBadgeOrRawIdLabelsByDefault() = runComposeUiTest {
        val (_, c) = setup()
        c.selectNode("a")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 900.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-inspector-undo", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-doc-inspector-beat-badge", useUnmergedTree = true).assertDoesNotExist()
        onAllNodesWithText("Beat 0 · Base", substring = true).assertCountEquals(0)
        // Layers show plain display names; raw IDs never appear as primary labels.
        onNodeWithTag("ciacola-doc-node-item-a", useUnmergedTree = true).assertExists()
        onAllNodesWithText("Hello stage world", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty().let(::assertTrue)
        onAllNodesWithText("Rectangle", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty().let(::assertTrue)
        onAllNodesWithText("late", useUnmergedTree = true).assertCountEquals(0)
        // Morph by lives in the Animate pane's Morph section now (#596), not in Design.
        onNodeWithText("Character", useUnmergedTree = true).assertDoesNotExist()
        onAllNodesWithText("Chara", useUnmergedTree = true).assertCountEquals(0)
        onNodeWithTag("ciacola-doc-text-align-start", useUnmergedTree = true).assertExists()
    }

    @Test
    fun mixedValuesShowPlaceholderAndTypedEntryCommitsToAllInOneUndo() = runComposeUiTest {
        val (store, c) = setup()
        c.selectNodes(setOf("a", "b"), primaryId = "a")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 900.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-scrub-placeholder-ciacola-doc-frame-x", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-distribute-horizontal", useUnmergedTree = true).assertIsNotEnabled()

        val input = onNodeWithTag("ciacola-scrub-input-ciacola-doc-frame-x", useUnmergedTree = true)
        input.performClick()
        input.performTextReplacement("720")
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        val nodes = store.document.slides.first().nodes
        assertEquals(720.0, nodes.first { it.id == "a" }.frame?.x)
        assertEquals(720.0, nodes.first { it.id == "b" }.frame?.x)
        runOnIdle { store.undo() }
        val after = store.document.slides.first().nodes
        assertEquals(100.0, after.first { it.id == "a" }.frame?.x)
        assertEquals(400.0, after.first { it.id == "b" }.frame?.x)

        onNodeWithTag("ciacola-doc-align-left", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(100.0, store.document.slides.first().nodes.first { it.id == "b" }.frame?.x)
    }

    @Test
    fun absentNodeOffersGoToBuildAndShowsNoRawIds() = runComposeUiTest {
        val (_, c) = setup()
        val navigated = mutableListOf<Int>()
        val copied = mutableListOf<String>()
        c.onNavigateToBeat = { navigated += it }
        c.selectNode("late")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 900.dp)) {
                    DocumentElementInspectorUi(controller = c, onCopyText = { copied += it; true })
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-node-not-present", useUnmergedTree = true).assertExists()
        assertEquals(2, onAllNodesWithText("Go to Build Step 2", useUnmergedTree = true).fetchSemanticsNodes().size)
        onNodeWithTag("ciacola-doc-go-to-build", useUnmergedTree = true).performClick()
        onNodeWithTag("ciacola-doc-node-go-to-build-late", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(listOf(1, 1), navigated)

        // The element reference for agents lives in the App Bar's `⋯ ▸ Developer` submenu, not in
        // the author's Design tab (#180).
        onNodeWithTag("ciacola-doc-raw-id-row", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(0, onAllNodesWithText("s1/late", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(emptyList<String>(), copied)
        assertEquals("s1/late", c.selectedElementReference())
        c.selectNode(null)
        assertEquals(null, c.selectedElementReference())
    }

    @Test
    fun layoutLabelsStartInOneColumn() = runComposeUiTest {
        val (_, c) = setup()
        c.selectNode("b")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 900.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        fun left(text: String) = onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left
        assertEquals(left("Opacity"), left("Origin"), "Origin starts in the label column, like Opacity")
    }

    @Test
    fun theStylePickerWorksFromTheKeyboard() = runComposeUiTest {
        val (store, c) = setup()
        c.selectNode("a")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        fun style() = store.document.slides.first().nodes.first { it.id == "a" }.text?.style
        val picker = onNodeWithTag("ciacola-doc-text-style-dropdown", useUnmergedTree = true)
        picker.requestFocus()
        waitForIdle()

        // Space opens the menu and Escape closes it without choosing anything.
        picker.performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        onNodeWithText("Title", useUnmergedTree = true).assertExists()
        picker.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithText("Title", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(null, style())

        // Space opens it again (Jewel's combo box, like IntelliJ's, opens on Space or the arrows, not
        // Enter); the open menu takes the keys: arrows move and Enter picks.
        picker.requestFocus()
        waitForIdle()
        picker.assertIsFocused()
        picker.performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        val menu = onNodeWithText("Title", useUnmergedTree = true)
        menu.performKeyInput { pressKey(Key.DirectionDown) }
        menu.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertTrue(style() != null, "a role was picked from the keyboard")
        onNodeWithText("Title", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun theColorPickerIsAnOutlinedPickerInTheSameColumnAsStyle() = runComposeUiTest {
        val (_, c) = setup()
        c.selectNode("a")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                // Tall enough that the Text section's colour row is not scrolled out of the pane.
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        // Position and size, not boundsInRoot: the colour row's popover anchor clips its bounds to empty.
        fun bounds(tag: String) = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
            .let { androidx.compose.ui.geometry.Rect(it.positionInRoot, it.size.toSize()) }
        val style = bounds("ciacola-doc-text-style-dropdown")
        val color = bounds("ciacola-doc-text-color-token-dropdown")
        assertEquals(style.left, color.left, "the colour picker starts where the Style picker does")
        assertEquals(style.right, color.right, "and ends where it ends, instead of a short borderless `Foreground ▾`")
        assertEquals(style.height, color.height, "at the same height")
        // The swatch sits inside the picker.
        val swatch = bounds("ciacola-doc-text-color-swatch")
        assertTrue(swatch.left >= color.left && swatch.right <= color.right, "swatch $swatch inside picker $color")
    }

    @Test
    fun labelScrubAndArrowSteppingEditTheValue() = runComposeUiTest {
        val (store, c) = setup()
        c.selectNode("b")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 900.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-scrub-label-ciacola-doc-frame-x", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(6) { moveBy(Offset(5f, 0f)) }
            release()
        }
        waitForIdle()
        val scrubbed = store.document.slides.first().nodes.first { it.id == "b" }.frame!!.x!!
        assertTrue(scrubbed > 400.0, "Dragging the label scrubs X upward (got $scrubbed)")
        runOnIdle { store.undo() }
        assertEquals(400.0, store.document.slides.first().nodes.first { it.id == "b" }.frame?.x, "Scrub is one undo step")

        val input = onNodeWithTag("ciacola-scrub-input-ciacola-doc-frame-y", useUnmergedTree = true)
        input.performClick()
        input.performKeyInput { pressKey(Key.DirectionUp) }
        waitForIdle()
        assertEquals(301.0, store.document.slides.first().nodes.first { it.id == "b" }.frame?.y)
        input.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionDown) } }
        waitForIdle()
        assertEquals(291.0, store.document.slides.first().nodes.first { it.id == "b" }.frame?.y, "Shift steps ×10")
    }

    @Test
    fun draggingAMixedFieldLabelMovesEveryElementByTheSameAmountInOneUndo() = runComposeUiTest {
        val (store, c) = setup()
        c.selectNodes(setOf("a", "b"), primaryId = "a")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 900.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-scrub-label-ciacola-doc-frame-x", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            repeat(6) {
                moveBy(Offset(10f, 0f))
                advanceEventTime(30)
            }
            release()
        }
        waitForIdle()
        val nodes = store.document.slides.first().nodes
        val a = nodes.first { it.id == "a" }.frame!!.x!!
        val b = nodes.first { it.id == "b" }.frame!!.x!!
        assertTrue(a > 100.0, "Dragging the X label scrubs X upward (got $a)")
        assertEquals(300.0, b - a, 1e-9, "Each element keeps its own X and moves by the same amount")
        runOnIdle { store.undo() }
        val after = store.document.slides.first().nodes
        assertEquals(100.0, after.first { it.id == "a" }.frame?.x, "The drag is one undo step")
        assertEquals(400.0, after.first { it.id == "b" }.frame?.x)
    }

    @Test
    fun layersRowClickSelectsAndUnsetColourUsesSlashSwatch() = runComposeUiTest {
        val (_, c) = setup()
        c.selectNode("a")
        setKeymapContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(380.dp, 1200.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-node-item-c", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("c", c.selectedNodeId)
        assertEquals(setOf("c"), c.selectedNodeIds)
        // Ellipse has no fill and no stroke: both swatches draw the diagonal slash.
        onNodeWithTag("ciacola-doc-shape-fill-swatch-unset", useUnmergedTree = true).assertExists()
        assertTrue(onAllNodesWithText("None", useUnmergedTree = true).fetchSemanticsNodes().size >= 2)
        onAllNodesWithText("Tok", useUnmergedTree = true).assertCountEquals(0)
    }
}

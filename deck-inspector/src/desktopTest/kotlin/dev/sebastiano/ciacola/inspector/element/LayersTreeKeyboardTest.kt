package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * The Layers tree behaves like an IntelliJ tree (#167) and composes only the rows in view (#235):
 * arrows, `Home` / `End`, `Left` / `Right` on groups, speed search, `Shift+F10`, and the stage
 * selection revealed in the list.
 */
@OptIn(ExperimentalTestApi::class)
class LayersTreeKeyboardTest {

    private var focusManager: FocusManager? = null

    @AfterTest
    fun removeListener() {
        StudioCompositionProbe.listener = null
    }

    private fun text(id: String, value: String, y: Double = 0.0) =
        NodeSpec(id = id, frame = FrameSpec(x = 0.0, y = y, w = 400.0, h = 40.0), text = TextPayload(value = RichTextValue.Plain(value)))

    /** Rows: Title, Group (First child, Second child), Footer. */
    private fun groupDoc(): DeckDocument {
        val group = NodeSpec(
            id = "grp",
            frame = FrameSpec(x = 100.0, y = 200.0, w = 400.0, h = 200.0),
            stack = ContainerPayload(children = listOf(text("c1", "First child"), text("c2", "Second child", y = 50.0))),
        )
        val late = text("late", "Late arrival", y = 900.0).copy(builds = listOf(Build.Enter(beat = 2, effect = "fade", durationMs = 300)))
        return DeckDocument(
            id = "d",
            title = "d",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = List(3) { BeatSpec() },
                    nodes = listOf(text("title", "Title"), group, text("footer", "Footer", y = 700.0), late),
                ),
            ),
        )
    }

    /** Two slides with a group each; the second slide's group comes after [filler] rectangles. */
    private fun twoSlideDoc(filler: Int): DeckDocument {
        fun group(id: String, child: String, y: Double) = NodeSpec(
            id = id,
            frame = FrameSpec(x = 100.0, y = y, w = 400.0, h = 100.0),
            stack = ContainerPayload(children = listOf(text(child, "Child of $id"))),
        )
        val rects = (0 until filler).map { i ->
            NodeSpec(
                id = "r$i",
                frame = FrameSpec(x = i * 10.0, y = 0.0, w = 10.0, h = 10.0),
                shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
            )
        }
        return DeckDocument(
            id = "two",
            title = "two",
            slides = listOf(
                SlideSpec(id = "s1", nodes = listOf(text("title", "Title"), group("g1", "k1", 200.0))),
                SlideSpec(id = "s2", nodes = rects + group("g2", "k2", 600.0)),
            ),
        )
    }

    private fun bigDoc(count: Int): DeckDocument = DeckDocument(
        id = "big",
        title = "big",
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = (0 until count).map { i ->
                    NodeSpec(
                        id = "n$i",
                        frame = FrameSpec(x = (i % 20) * 60.0, y = (i / 20) * 60.0, w = 50.0, h = 50.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
                    )
                },
            ),
        ),
    )

    /**
     * Shows [doc]'s Layers tree. With [outerCancels], an outer `Esc` binding stands in for the Studio
     * Esc chain: it counts each run and, like the chain, clears the selection.
     */
    private fun ComposeUiTest.show(doc: DeckDocument, outerCancels: AtomicInteger? = null): DocumentElementInspectorController {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                focusManager = LocalFocusManager.current
                val outer = if (outerCancels != null) {
                    Modifier.shortcut(StudioActions.Cancel) {
                        outerCancels.incrementAndGet()
                        controller.selectNode(null)
                    }
                } else {
                    Modifier
                }
                Box(outer.size(320.dp, 600.dp)) { DocumentLayersTree(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.list(): SemanticsNodeInteraction = onNodeWithTag("ciacola-doc-layers-list", useUnmergedTree = true)

    private fun ComposeUiTest.highlighted(): String =
        list().fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription).orEmpty()

    private fun ComposeUiTest.press(vararg keys: Long) {
        list().performKeyInput { keys.forEach { pressKey(Key(it)) } }
        waitForIdle()
    }

    private fun ComposeUiTest.focusList() {
        list().requestFocus()
        waitForIdle()
    }

    @Test
    fun `the arrows, Home and End move the highlight and Enter selects it`() = runComposeUiTest {
        val controller = show(groupDoc())
        focusList()
        assertEquals("Title, 1 of 6", highlighted())
        press(Key.DirectionDown.keyCode)
        assertEquals("Stack, 2 of 6", highlighted().replace(Regex("^[^,]+"), "Stack"))
        press(Key.MoveEnd.keyCode)
        assertTrue(highlighted().endsWith("6 of 6"), highlighted())
        press(Key.MoveHome.keyCode)
        assertEquals("Title, 1 of 6", highlighted())
        press(Key.DirectionDown.keyCode, Key.DirectionDown.keyCode, Key.Enter.keyCode)
        assertEquals("c1", controller.selectedNodeId)
    }

    @Test
    fun `Left and Right collapse, expand and walk the hierarchy like an IntelliJ tree`() = runComposeUiTest {
        val controller = show(groupDoc())
        focusList()
        press(Key.DirectionDown.keyCode) // the group, expanded
        press(Key.DirectionLeft.keyCode) // collapses it
        onNodeWithTag("ciacola-doc-node-item-c1", useUnmergedTree = true).assertDoesNotExist()
        assertTrue(highlighted().endsWith("2 of 4"), highlighted())
        press(Key.DirectionRight.keyCode) // expands it again, highlight stays
        onNodeWithTag("ciacola-doc-node-item-c1", useUnmergedTree = true).assertExists()
        assertTrue(highlighted().endsWith("2 of 6"), highlighted())
        press(Key.DirectionRight.keyCode) // on an expanded group: goes to its first child
        assertEquals("First child, 3 of 6", highlighted())
        press(Key.DirectionDown.keyCode, Key.DirectionLeft.keyCode) // on a child: goes up to the group
        assertTrue(highlighted().endsWith("2 of 6"), highlighted())
        press(Key.Enter.keyCode)
        assertEquals("grp", controller.selectedNodeId)
    }

    @Test
    fun `typing finds a layer, Down goes to the next match, and Esc clears the search before the Esc chain`() = runComposeUiTest {
        val cancels = AtomicInteger()
        val controller = show(groupDoc(), outerCancels = cancels)
        focusList()
        press(Key.C.keyCode, Key.H.keyCode, Key.I.keyCode, Key.L.keyCode, Key.D.keyCode)
        assertEquals("First child, 3 of 6", highlighted())
        onNodeWithTag("SpeedSearchArea.Input", useUnmergedTree = true).assertExists()
        press(Key.DirectionDown.keyCode)
        assertEquals("Second child, 4 of 6", highlighted())
        press(Key.Escape.keyCode)
        onNodeWithTag("SpeedSearchArea.Input", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(0, cancels.get(), "the first Esc only clears the search")
        press(Key.Escape.keyCode)
        assertEquals(1, cancels.get(), "the next Esc reaches the Studio Esc chain")

        // A typed letter that is also a keymap key (K plays the timeline) finds a layer instead.
        press(Key.F.keyCode, Key.O.keyCode)
        assertEquals("Footer, 5 of 6", highlighted())
        press(Key.Enter.keyCode)
        assertEquals("footer", controller.selectedNodeId)
        onNodeWithTag("SpeedSearchArea.Input", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `typing finds a layer whose name has accents`() = runComposeUiTest {
        val slide = SlideSpec(id = "s1", nodes = listOf(text("a", "Title"), text("b", "Perché Compose"), text("c", "Perche\u0301 no")))
        show(DeckDocument(id = "d", title = "d", slides = listOf(slide)))
        focusList()
        press(Key.P.keyCode, Key.E.keyCode, Key.R.keyCode, Key.C.keyCode, Key.H.keyCode, Key.E.keyCode)
        assertEquals("Perché Compose, 2 of 3", highlighted())
        press(Key.DirectionDown.keyCode)
        assertEquals("Perche\u0301 no, 3 of 3", highlighted())
    }

    @Test
    fun `a held Esc clears the search and keeps the selection until the key-up`() = runComposeUiTest {
        val cancels = AtomicInteger()
        val controller = show(groupDoc(), outerCancels = cancels)
        runOnIdle { controller.selectNode("footer") }
        waitForIdle()
        focusList()
        press(Key.C.keyCode, Key.H.keyCode)
        onNodeWithTag("SpeedSearchArea.Input", useUnmergedTree = true).assertExists()

        // Hold Esc long enough for several auto-repeats, then let go.
        list().performKeyInput {
            keyDown(Key.Escape)
            advanceEventTime(800)
            keyUp(Key.Escape)
        }
        waitForIdle()
        onNodeWithTag("SpeedSearchArea.Input", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(0, cancels.get(), "the repeats of the held Esc do not reach the Esc chain")
        assertEquals("footer", controller.selectedNodeId, "the held Esc keeps the selection")

        // The next press is a new step of the Esc chain.
        press(Key.Escape.keyCode)
        assertEquals(1, cancels.get())
        assertNull(controller.selectedNodeId)
    }

    @Test
    fun `after a slide switch a stage selection opens the new slide's group and shows its row`() = runComposeUiTest {
        val controller = show(twoSlideDoc(filler = 30))
        runOnIdle { controller.selectLocation("s2", 0) }
        waitForIdle()
        // Collapse the second slide's group: End goes to its child, the last row, Left to the group,
        // and the next Left collapses it.
        focusList()
        press(Key.MoveEnd.keyCode, Key.DirectionLeft.keyCode, Key.DirectionLeft.keyCode)
        onNodeWithTag("ciacola-doc-node-item-k2", useUnmergedTree = true).assertDoesNotExist()
        press(Key.MoveHome.keyCode)
        onNodeWithTag("ciacola-doc-node-item-r0", useUnmergedTree = true).assertIsDisplayed()
        // Give the keyboard back to the stage, as a stage click does.
        runOnIdle { checkNotNull(focusManager).clearFocus(force = true) }
        waitForIdle()

        runOnIdle { controller.selectNode("k2") }
        waitForIdle()
        onNodeWithTag("ciacola-doc-node-item-k2", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-doc-node-item-r0", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `Shift+F10 opens the highlighted row's menu and selects its layer`() = runComposeUiTest {
        val controller = show(groupDoc())
        focusList()
        press(Key.MoveEnd.keyCode, Key.DirectionUp.keyCode) // Footer
        list().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } }
        waitForIdle()
        assertEquals("footer", controller.selectedNodeId)
        onNodeWithText("Duplicate", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Duplicate", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(5, controller.store.document.slides.single().nodes.size, "Duplicate acted on the footer")
    }

    @Test
    fun `Shift+F10 brings a highlighted row scrolled out of view back and opens its menu`() = runComposeUiTest {
        val controller = show(bigDoc(COUNT))
        focusList()
        press(Key.MoveEnd.keyCode) // highlights n299 and scrolls to it
        onNodeWithTag("ciacola-doc-node-item-n${COUNT - 1}", useUnmergedTree = true).assertIsDisplayed()
        // The wheel scrolls the list back to the top: the highlighted row is no longer composed.
        list().performMouseInput { moveTo(center); repeat(40) { scroll(-20f) } }
        waitForIdle()
        onNodeWithTag("ciacola-doc-node-item-n0", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-doc-node-item-n${COUNT - 1}", useUnmergedTree = true).assertDoesNotExist()

        list().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } }
        waitForIdle()
        onNodeWithTag("ciacola-doc-node-item-n${COUNT - 1}", useUnmergedTree = true).assertIsDisplayed()
        assertEquals("n${COUNT - 1}", controller.selectedNodeId)
        onNodeWithText("Duplicate", useUnmergedTree = true).assertIsDisplayed()
        // The request was used once: closing the menu does not open it again.
        list().performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithText("Duplicate", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `a layer absent on this build step offers Go to Build in its menu`() = runComposeUiTest {
        val controller = show(groupDoc())
        var navigatedTo: Int? = null
        controller.onNavigateToBeat = { navigatedTo = it }
        onNodeWithTag("ciacola-doc-node-item-late", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press(MouseButton.Secondary)
            release(MouseButton.Secondary)
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-node-menu-go-to-build-late", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(2, navigatedTo)
        assertEquals("late", controller.selectedNodeId)
    }

    @Test
    fun `a stage selection expands its group and shows its row, and the tree selects on the stage`() = runComposeUiTest {
        val controller = show(groupDoc())
        onNodeWithTag("ciacola-doc-node-toggle-grp", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-node-item-c2", useUnmergedTree = true).assertDoesNotExist()

        // Stage to tree: the selected child's group opens, and the arrows start on its row.
        runOnIdle { controller.selectNode("c2") }
        waitForIdle()
        onNodeWithTag("ciacola-doc-node-item-c2", useUnmergedTree = true).assertExists()
        focusList()
        assertEquals("Second child, 4 of 6", highlighted())

        // Tree to stage: Enter selects on the stage, Shift+Enter adds to it.
        press(Key.DirectionUp.keyCode, Key.Enter.keyCode)
        assertEquals("c1", controller.selectedNodeId)
        list().performKeyInput { pressKey(Key.DirectionDown); withKeyDown(Key.ShiftLeft) { pressKey(Key.Enter) } }
        waitForIdle()
        assertEquals(setOf("c1", "c2"), controller.selectedNodeIds)

        runOnIdle { controller.selectNode(null) }
        waitForIdle()
        assertNull(controller.selectedNodeId)
    }

    /** As in IntelliJ's Project tree, a clicked row takes the keyboard, and the arrows then walk the tree. */
    @Test
    fun `a clicked row takes the keyboard, and Down then moves to the next row`() = runComposeUiTest {
        val controller = show(groupDoc())
        onNodeWithTag("ciacola-doc-node-item-c1", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("c1", controller.selectedNodeId)
        list().assertIsFocused()
        assertTrue(controller.layersTreeHasFocus, "the clicked row's tree holds the keyboard")
        assertEquals("First child, 3 of 6", highlighted())

        press(Key.DirectionDown.keyCode)
        assertEquals("Second child, 4 of 6", highlighted())
        press(Key.Enter.keyCode)
        assertEquals("c2", controller.selectedNodeId)

        // A click on another row while the tree holds the keyboard moves the ring there.
        onNodeWithTag("ciacola-doc-node-item-title", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("title", controller.selectedNodeId)
        assertEquals("Title, 1 of 6", highlighted())
    }

    /** A toggling click that removes a row keeps the ring on that row, not on the primary selection that is left. */
    @Test
    fun `a toggling click focuses the clicked row even when it leaves the selection`() = runComposeUiTest {
        val controller = show(groupDoc())
        runOnIdle { controller.selectNodes(setOf("title", "footer"), primaryId = "footer") }
        waitForIdle()
        // ⌘ on macOS, Ctrl elsewhere: Shift-click selects a range (LayersTreeSelectionAndRenameTest).
        val toggleKey = if (System.getProperty("os.name").orEmpty().lowercase().contains("mac")) Key.MetaLeft else Key.CtrlLeft
        onNodeWithTag("ciacola-doc-node-item-footer", useUnmergedTree = true).performMultiModalInput {
            key { keyDown(toggleKey) }
            mouse { click() }
            key { keyUp(toggleKey) }
        }
        waitForIdle()
        assertEquals(setOf("title"), controller.selectedNodeIds)
        list().assertIsFocused()
        assertTrue(highlighted().startsWith("Footer"), highlighted())
    }

    @Test
    fun `a large slide composes only the rows in view, and End and a stage selection bring far rows in`() = runComposeUiTest {
        val rows = AtomicInteger()
        StudioCompositionProbe.listener = { if (it == StudioCompositionProbe.LayersTreeRow) rows.incrementAndGet() }
        val controller = show(bigDoc(COUNT))
        println("Layers rows composed for a $COUNT-layer slide: ${rows.get()}")
        assertTrue(rows.get() <= VISIBLE_ROWS + 1, "only the rows in view compose, not all $COUNT: ${rows.get()}")
        onNodeWithTag("ciacola-doc-node-item-n${COUNT - 1}", useUnmergedTree = true).assertDoesNotExist()

        // A stage selection far down the list, made while the tree does not hold focus.
        runOnIdle { controller.selectNode("n150") }
        waitForIdle()
        onNodeWithTag("ciacola-doc-node-item-n150", useUnmergedTree = true).assertIsDisplayed()

        focusList()
        assertEquals("Rectangle, 151 of $COUNT", highlighted())
        press(Key.MoveEnd.keyCode)
        assertEquals("Rectangle, $COUNT of $COUNT", highlighted())
        onNodeWithTag("ciacola-doc-node-item-n${COUNT - 1}", useUnmergedTree = true).assertIsDisplayed()
        press(Key.MoveHome.keyCode)
        onNodeWithTag("ciacola-doc-node-item-n0", useUnmergedTree = true).assertIsDisplayed()
    }

    private companion object {
        const val COUNT = 300
        const val VISIBLE_ROWS = 8
    }
}

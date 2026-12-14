package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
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

    private fun ComposeUiTest.show(doc: DeckDocument, outerCancels: AtomicInteger? = null): DocumentElementInspectorController {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                val outer = if (outerCancels != null) Modifier.shortcut(StudioActions.Cancel) { outerCancels.incrementAndGet() } else Modifier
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

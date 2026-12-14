package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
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
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Keyboard traversal of the Design pane (#182): composite widgets are one Tab stop with arrow keys. */
@OptIn(ExperimentalTestApi::class)
class InspectorTabStopsTest {

    private fun setup(layers: Int, select: String = "prose"): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val others = (1..layers - 2).map { i ->
            NodeSpec(id = "box$i", frame = FrameSpec(x = 100.0 * i, y = 600.0, w = 80.0, h = 80.0), shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent")))
        }
        val doc = DeckDocument(
            id = "d",
            title = "d",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    nodes = listOf(
                        NodeSpec(id = "title", frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 100.0), text = TextPayload(value = RichTextValue.Plain("Title"))),
                        NodeSpec(id = "prose", frame = FrameSpec(x = 0.0, y = 200.0, w = 800.0, h = 100.0), text = TextPayload(value = RichTextValue.Plain("Prose"), surface = SurfaceSpec())),
                    ) + others,
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode(select)
        return store to c
    }

    private fun ComposeUiTest.show(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.focused(merged: Boolean = false): SemanticsNode? =
        onAllNodes(isFocused(), useUnmergedTree = !merged).fetchSemanticsNodes().firstOrNull()

    /** The stops Tab visits until it reaches the surface Fill picker. */
    private fun ComposeUiTest.stopsToFill(onStop: (merged: SemanticsNode?) -> Unit = {}): List<SemanticsNode> {
        val stops = mutableListOf<SemanticsNode>()
        repeat(80) {
            onRoot().performKeyInput { pressKey(Key.Tab) }
            waitForIdle()
            val node = focused() ?: return@repeat
            stops += node
            onStop(focused(merged = true))
            if (node.config.getOrNull(SemanticsProperties.TestTag)?.contains("surface-fill") == true) return stops
        }
        error("Tab never reached the surface Fill; visited ${stops.map { it.config.getOrNull(SemanticsProperties.TestTag) }}")
    }

    @Test
    fun fillIsFifteenTabsAwayHoweverManyLayersThereAre() {
        for (layers in listOf(2, 6)) runComposeUiTest {
            val (_, c) = setup(layers)
            show(c)
            val stops = stopsToFill()
            assertEquals(15, stops.size, "with $layers layers: ${stops.map { it.config.getOrNull(SemanticsProperties.TestTag) }}")
        }
    }

    @Test
    fun everyCheckboxOnTheWayIsNamed() = runComposeUiTest {
        val (_, c) = setup(2)
        show(c)
        // A checkbox's name is merged up from its label, so read the merged node.
        val checkboxes = mutableListOf<SemanticsNode>()
        stopsToFill { merged -> if (merged?.config?.getOrNull(SemanticsProperties.Role) == Role.Checkbox) checkboxes += merged }
        assertTrue(checkboxes.isNotEmpty(), "no checkbox on the way to Fill")
        val unnamed = checkboxes.filter { node ->
            node.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty() &&
                node.config.getOrNull(SemanticsProperties.ContentDescription).isNullOrEmpty()
        }
        assertTrue(unnamed.isEmpty(), "unnamed checkboxes: ${unnamed.map { it.config }}")
    }

    @Test
    fun theOriginGridMovesWithArrowsAndSpacePicks() = runComposeUiTest {
        val (store, c) = setup(2)
        show(c)
        val grid = onNodeWithTag("ciacola-doc-origin-grid", useUnmergedTree = true)
        grid.requestFocus()
        waitForIdle()
        // A screen reader hears the highlighted cell and its place after every move.
        assertEquals("Center Center, 5 of 9", grid.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        grid.performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals("Center Right, 6 of 9", grid.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        // Then Up, and Space picks the top right corner.
        grid.performKeyInput { pressKey(Key.DirectionUp); pressKey(Key.Spacebar) }
        waitForIdle()
        assertEquals(Vec2(1.0, 0.0), store.document.slides.single().nodes.first { it.id == "prose" }.origin)
    }

    @Test
    fun theLayersListIsOneStopAndEnterSelectsTheRowTheArrowsReached() = runComposeUiTest {
        val (_, c) = setup(4)
        show(c)
        val list = onNodeWithTag("ciacola-doc-layers-list", useUnmergedTree = true)
        list.requestFocus()
        waitForIdle()
        // The selected row (prose, the second) is where the arrows start.
        list.performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()
        assertEquals("Rectangle, 3 of 4", list.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        list.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("box1", c.selectedNodeId)
    }

    @Test
    fun aSegmentedControlIsOneStopAndSpacePicksTheSegmentTheArrowsReached() = runComposeUiTest {
        val (store, c) = setup(3, select = "box1")
        show(c)
        // Jewel's segmented control: the focusable selectable group around the segments.
        val geometry = onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup) and hasAnyDescendant(hasTestTag("ciacola-doc-shape-geometry-rect")),
            useUnmergedTree = true,
        )
        geometry.requestFocus()
        waitForIdle()
        geometry.performKeyInput { pressKey(Key.DirectionRight); pressKey(Key.Spacebar) }
        waitForIdle()
        assertEquals(ShapeGeometry.Ellipse, store.document.slides.single().nodes.first { it.id == "box1" }.shape?.geometry)
    }
}

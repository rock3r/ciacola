package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Layers tree resolves each node at the current build step once per change of the slide, the
 * build step or the collapsed set, never on a recomposition such as a selection change (#235).
 */
@OptIn(ExperimentalTestApi::class)
class LayersTreeResolveTest {

    private val resolutions = AtomicInteger()

    @AfterTest
    fun removeListener() {
        StudioCompositionProbe.listener = null
    }

    private fun doc(): DeckDocument {
        val base = arrangeTestDocument()
        val other = SlideSpec(
            id = "s2",
            nodes = listOf(
                NodeSpec(id = "x", frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 100.0), text = TextPayload(value = RichTextValue.Plain("Other slide"))),
            ),
        )
        return base.copy(slides = base.slides + other)
    }

    private fun DeckDocument.withNode(id: String, change: (NodeSpec) -> NodeSpec): DeckDocument = copy(
        slides = slides.map { s -> s.copy(nodes = s.nodes.map { n -> if (n.id == id) change(n) else n }) },
    )

    private fun ComposeUiTest.resolutionsDuring(times: Int, change: (Int) -> Unit): Int {
        waitForIdle()
        val start = resolutions.get()
        repeat(times) { i ->
            runOnIdle { change(i) }
            waitForIdle()
        }
        return resolutions.get() - start
    }

    @Test
    fun `layer names are resolved once per relevant change, not per recomposition`() = runComposeUiTest {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
        val rowCount = store.document.slides.first().nodes.size
        StudioCompositionProbe.listener = { if (it == StudioCompositionProbe.LayersNodeResolved) resolutions.incrementAndGet() }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 1000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        val initial = resolutions.get()

        val ids = store.document.slides.first().nodes.map { it.id }
        val selection = resolutionsDuring(EDITS) { i -> controller.selectNode(ids[i % ids.size]) }
        val otherSlide = resolutionsDuring(EDITS) { i ->
            store.edit("Opacity of x") { d -> d.withNode("x") { it.copy(opacity = 0.9 - i * 0.05) } }
        }
        val sameSlide = resolutionsDuring(EDITS) { i ->
            store.edit("Opacity of b") { d -> d.withNode("b") { it.copy(opacity = 0.9 - i * 0.05) } }
        }
        val buildStep = resolutionsDuring(1) { controller.selectLocation("s1", 1) }

        println("#235 Layers node resolutions ($rowCount rows, $EDITS changes each):")
        println("  first composition:         $initial")
        println("  select a node:             $selection")
        println("  edit a node on another slide: $otherSlide")
        println("  edit a node on this slide: $sameSlide")
        println("  move to the next build step (1 change): $buildStep")

        assertEquals(rowCount, initial, "one resolution per row on the first composition")
        assertEquals(0, selection, "a selection change resolves nothing")
        assertEquals(0, otherSlide, "an edit on another slide resolves nothing")
        assertEquals(EDITS * rowCount, sameSlide, "an edit on this slide resolves each row once")
        assertEquals(rowCount, buildStep, "a new build step resolves each row once")
    }

    @Test
    fun `a click after a container collapses picks the clicked row and the arrows start there`() = runComposeUiTest {
        val group = NodeSpec(
            id = "grp",
            frame = FrameSpec(x = 100.0, y = 200.0, w = 400.0, h = 200.0),
            stack = ContainerPayload(
                children = listOf(
                    NodeSpec(id = "c1", frame = FrameSpec(x = 0.0, y = 0.0, w = 200.0, h = 40.0), text = TextPayload(value = RichTextValue.Plain("First child"))),
                    NodeSpec(id = "c2", frame = FrameSpec(x = 0.0, y = 50.0, w = 200.0, h = 40.0), text = TextPayload(value = RichTextValue.Plain("Second child"))),
                ),
            ),
        )
        val after = NodeSpec(id = "after", frame = FrameSpec(x = 0.0, y = 600.0, w = 400.0, h = 80.0), text = TextPayload(value = RichTextValue.Plain("After the group")))
        val store = DeckDocumentStore(
            DeckDocument(id = "d", title = "d", slides = listOf(SlideSpec(id = "s1", nodes = listOf(group, after)))),
            initialLoad = DeckLoadState.Loaded,
        )
        val controller = DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 1000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()

        // Collapsing the group moves the keyed `after` row from the fourth place to the second.
        onNodeWithTag("ciacola-doc-node-toggle-grp", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-node-item-c1", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-doc-node-item-after", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("after", controller.selectedNodeId)

        val list = onNodeWithTag("ciacola-doc-layers-list", useUnmergedTree = true)
        list.requestFocus()
        waitForIdle()
        val state = list.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription).orEmpty()
        assertTrue(state.endsWith("2 of 2"), "the arrows start on the clicked row: $state")
        list.performKeyInput { pressKey(Key.DirectionUp); pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("grp", controller.selectedNodeId)
    }

    private companion object {
        const val EDITS = 5
    }
}

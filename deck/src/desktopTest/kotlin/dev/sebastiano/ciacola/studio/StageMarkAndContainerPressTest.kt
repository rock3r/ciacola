package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentStageDirectEditOverlay
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Presses on the stage, over the real slide renderer. A press on a mark reaches the text under it, and a
 * drag from inside a selected container moves the container.
 */
@OptIn(ExperimentalTestApi::class)
class StageMarkAndContainerPressTest {

    private fun shape(id: String, frame: FrameSpec) =
        NodeSpec(id = id, frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#4B5563")))

    private val document = DeckDocument(
        id = "stage-press",
        title = "Stage press",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 100.0, y = 60.0, w = 1000.0, h = 120.0),
                        text = TextPayload(value = RichTextValue.Plain(TITLE), size = 60.0),
                    ),
                    NodeSpec(id = "mark", mark = MarkPayload(anchor = "title", start = MARKED.start, end = MARKED.end)),
                    shape("box", FrameSpec(x = 1400.0, y = 60.0, w = 200.0, h = 120.0)),
                    // The children fill the row, so it has no free area to press.
                    NodeSpec(
                        id = "row",
                        frame = FrameSpec(x = 100.0, y = 300.0, w = 600.0, h = 160.0),
                        row = ContainerPayload(children = List(3) { shape("cell$it", FrameSpec(w = 200.0, h = 160.0)) }),
                    ),
                    NodeSpec(
                        id = "stack",
                        frame = FrameSpec(x = 900.0, y = 400.0, w = 800.0, h = 500.0),
                        stack = ContainerPayload(
                            children = listOf(
                                shape("inner", FrameSpec(x = 60.0, y = 100.0, w = 200.0, h = 160.0)),
                                NodeSpec(
                                    id = "nested",
                                    frame = FrameSpec(x = 400.0, y = 60.0, w = 300.0, h = 360.0),
                                    column = ContainerPayload(children = listOf(shape("leaf", FrameSpec(w = 240.0, h = 160.0)))),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private class Stage(
        val store: DeckDocumentStore,
        val registry: StageInspectionRegistry,
        val controller: DocumentElementInspectorController,
        val coordinates: () -> LayoutCoordinates?,
    ) {
        fun node(id: String): NodeSpec = assertNotNull(DocumentThemeResolver.findNode(store.document.slides.single().nodes, id))
    }

    private fun ComposeUiTest.mount(vararg selected: String): Stage {
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val registry = StageInspectionRegistry()
        val controller = DocumentElementInspectorController(store)
        var coordinates: LayoutCoordinates? = null
        val scale = density.density * 0.5f
        setKeymapContent {
            val session = remember { RenderSession.forPresent(store, freeClockMillis = { 0L }) }
            val storyboard = rememberDocumentStoryboard(session = session, config = remember { DocumentRenderConfig(themeName = "dark") })
            val animatic = rememberAnimatic(storyboard = { storyboard })
            CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(960.dp, 540.dp).onPlaced { coordinates = it }) {
                        DocumentStageDirectEditOverlay(controller = controller, stageScale = scale) { Easel(animatic) }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle {
            controller.selectLocation("s1", 0)
            if (selected.isNotEmpty()) controller.selectNodes(selected.toSet(), selected.first())
        }
        waitForIdle()
        return Stage(store, registry, controller) { coordinates }
    }

    /** Where the stage draws the middle of the marked word, in the overlay's pixels. */
    private fun Stage.markedWord(): Offset {
        val drawn = assertNotNull(registry.textLayoutOf("title"), "the renderer reports the title's layout")
        val glyph = drawn.layout.getBoundingBox((MARKED.start + MARKED.end) / 2)
        return assertNotNull(drawn.localToTarget(assertNotNull(coordinates()), glyph.center))
    }

    /** Where the stage draws the middle of [id], in the overlay's pixels. */
    private fun ComposeUiTest.centerOf(stage: Stage, id: String): Offset =
        assertNotNull(stage.registry.nodes[id], "the renderer reports $id").stageBounds.center * (density.density * 0.5f)

    private fun ComposeUiTest.dragFrom(from: Offset) {
        onNodeWithTag(OVERLAY).performMouseInput {
            moveTo(from)
            press()
            for (step in 1..5) moveTo(from + Offset(step * 12f, step * 6f))
            release()
        }
        waitForIdle()
    }

    private fun Stage.assertMoved(vararg ids: String) {
        val before = DocumentThemeResolver.flattenNodes(document.slides.single().nodes)
        for (id in ids) {
            val old = before.single { it.id == id }.frame
            assertNotEquals(old?.x, node(id).frame?.x, "$id moves")
            assertEquals(old?.w, node(id).frame?.w, "$id keeps its size")
        }
        // A container holds its children, so compare each other element without them.
        fun NodeSpec.alone() = copy(stack = null, row = null, column = null)
        for (other in before.filter { it.id !in ids }) assertEquals(other.alone(), node(other.id).alone(), "${other.id} stays as it is")
    }

    // ── Marks ────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a click on a mark selects the mark`() = runComposeUiTest {
        val stage = mount()

        onNodeWithTag(OVERLAY).performMouseInput { click(stage.markedWord()) }
        waitForIdle()

        assertEquals(setOf("mark"), stage.controller.selectedNodeIds)
        assertNull(stage.controller.inlineEditingNodeId)
    }

    @Test
    fun `a double-click on a mark edits its text with the word under the pointer selected`() = runComposeUiTest {
        val stage = mount()

        onNodeWithTag(OVERLAY).performMouseInput { doubleClick(stage.markedWord()) }
        waitForIdle()

        assertEquals("title", stage.controller.inlineEditingNodeId)
        assertEquals(setOf("title"), stage.controller.selectedNodeIds)
        val selection = onNodeWithTag("ciacola-doc-inline-text-field").fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
        assertEquals(MARKED, selection)
    }

    @Test
    fun `a drag from a mark moves its text`() = runComposeUiTest {
        val stage = mount()

        dragFrom(stage.markedWord())

        stage.assertMoved("title")
        assertEquals(setOf("title"), stage.controller.selectedNodeIds)
    }

    @Test
    fun `a drag from a mark on a selected text moves the whole selection`() = runComposeUiTest {
        val stage = mount("title", "box")

        dragFrom(stage.markedWord())

        stage.assertMoved("title", "box")
        assertEquals(setOf("title", "box"), stage.controller.selectedNodeIds)
    }

    // ── Containers ───────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a drag from a child of a selected row moves the row`() = runComposeUiTest {
        val stage = mount("row")

        dragFrom(centerOf(stage, "cell1"))

        stage.assertMoved("row")
        assertEquals(setOf("row"), stage.controller.selectedNodeIds)
    }

    @Test
    fun `a drag from a child of a selected stack moves the stack`() = runComposeUiTest {
        val stage = mount("stack")

        dragFrom(centerOf(stage, "inner"))

        stage.assertMoved("stack")
        assertEquals(setOf("stack"), stage.controller.selectedNodeIds)
    }

    @Test
    fun `a drag from a nested child of a selected stack moves the stack`() = runComposeUiTest {
        val stage = mount("stack")

        dragFrom(centerOf(stage, "leaf"))

        stage.assertMoved("stack")
        assertEquals(setOf("stack"), stage.controller.selectedNodeIds)
    }

    @Test
    fun `a drag from a child of a selected container moves the whole selection`() = runComposeUiTest {
        val stage = mount("row", "box")

        dragFrom(centerOf(stage, "cell1"))

        stage.assertMoved("row", "box")
        assertEquals(setOf("row", "box"), stage.controller.selectedNodeIds)
    }

    @Test
    fun `a click on a child of a selected container selects the child`() = runComposeUiTest {
        val stage = mount("row")

        onNodeWithTag(OVERLAY).performMouseInput { click(centerOf(stage, "cell1")) }
        waitForIdle()

        assertEquals(setOf("cell1"), stage.controller.selectedNodeIds)
        stage.assertMoved()
    }

    @Test
    fun `a selected child moves on its own`() = runComposeUiTest {
        val stage = mount("inner")

        dragFrom(centerOf(stage, "inner"))

        stage.assertMoved("inner")
        assertEquals(setOf("inner"), stage.controller.selectedNodeIds)
    }

    @Test
    fun `a child moves on its own when its container is not selected`() = runComposeUiTest {
        val stage = mount("box")

        dragFrom(centerOf(stage, "inner"))

        stage.assertMoved("inner")
        assertEquals(setOf("inner"), stage.controller.selectedNodeIds)
    }

    @Test
    fun `a child of a row that is not selected does not move`() = runComposeUiTest {
        val stage = mount()

        dragFrom(centerOf(stage, "cell1"))

        stage.assertMoved()
    }

    private companion object {
        const val OVERLAY = "ciacola-doc-stage-direct-edit"
        const val TITLE = "Some marked words"

        /** The word "marked" in [TITLE]. */
        val MARKED = TextRange(5, 11)
    }
}

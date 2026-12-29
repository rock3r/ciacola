package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.inspector.element.DocumentStageDirectEditOverlay
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.NumberFieldScrubs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

/**
 * The slide changes (playback, or a slide shortcut) while the button is down on a drag, and the next
 * slide has elements with the same IDs, as a duplicated slide does. The rest of the drag must not
 * edit those elements.
 */
@OptIn(ExperimentalTestApi::class)
class StageDragAcrossSlidesTest {

    /** The slide on stage, as the Studio passes it to its sync effects. */
    private var stageSlide by mutableIntStateOf(0)

    @AfterTest
    fun noScrubLeftOver() {
        NumberFieldScrubs.cancel()
    }

    private fun box(id: String, x: Double, w: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = 200.0, w = w, h = 200.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#4B5563")),
    )

    private fun table(headerRows: Int) = NodeSpec(
        id = "table",
        frame = FrameSpec(x = 200.0, y = 600.0, w = 600.0, h = 300.0),
        table = TablePayload(rows = List(12) { listOf("a", "b") }, headerRows = headerRows),
    )

    private fun doc() = DeckDocument(
        id = "drag-across-slides",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(id = "s1", nodes = listOf(box("box", 200.0, 300.0), box("other", 700.0, 200.0), table(headerRows = 1))),
            SlideSpec(id = "s2", nodes = listOf(box("box", 400.0, 500.0), box("other", 1100.0, 400.0), table(headerRows = 5))),
        ),
    )

    private fun ComposeUiTest.mount(
        select: Set<String>,
        content: @Composable (DocumentElementInspectorController) -> Unit,
    ): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val elements = DocumentElementInspectorController(store)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = elements,
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                StudioWorkspaceSyncEffects(
                    workspace = workspace,
                    activeSlideId = "s${stageSlide + 1}",
                    activeBeatIndex = 0,
                    activeSceneIndex = stageSlide,
                )
                content(elements)
            }
        }
        waitForIdle()
        runOnIdle { elements.selectNodes(select, primaryId = select.first()) }
        waitForIdle()
        return store to elements
    }

    private fun ComposeUiTest.mountStage(vararg select: String) = mount(select.toSet()) { elements ->
        Box(Modifier.size(960.dp, 540.dp)) {
            DocumentStageDirectEditOverlay(controller = elements, stageScale = density.density * 0.5f)
        }
    }

    /** Drags the handle [tag] on slide 1, shows slide 2 with the button down, drags on and releases. */
    private fun ComposeUiTest.dragHandleAcross(
        store: DeckDocumentStore,
        elements: DocumentElementInspectorController,
        tag: String,
    ) {
        val initial = store.document
        val overlay = onNodeWithTag(OVERLAY)
        val from = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center -
            overlay.fetchSemanticsNode().boundsInRoot.topLeft
        overlay.performMouseInput {
            moveTo(from)
            press()
            for (i in 1..4) moveTo(from + Offset(i * 12f, i * 6f))
        }
        waitForIdle()
        assertNotEquals(initial.slides[0], store.document.slides[0], "the drag edits slide 1")

        runOnIdle { stageSlide = 1 }
        waitForIdle()
        assertEquals("s2", elements.activeSlideId)
        overlay.performMouseInput { for (i in 5..8) moveTo(from + Offset(i * 12f, i * 6f)) }
        waitForIdle()
        overlay.performMouseInput { release() }
        waitForIdle()

        assertEquals(initial.slides[1], store.document.slides[1], "slide 2 is unchanged")
        assertEquals(initial.slides[0], store.document.slides[0], "the drag ends with its slide, as a move does")
        assertEquals(emptyList(), store.undoHistoryLabels())
        assertFalse(store.hasOpenTransaction)
    }

    @Test
    fun `a resize does not go on to the element with the same ID on the next slide`() = runComposeUiTest {
        val (store, elements) = mountStage("box")
        dragHandleAcross(store, elements, "ciacola-stage-resize-handle-box-SE")
    }

    @Test
    fun `a resize of several elements does not go on to the next slide`() = runComposeUiTest {
        val (store, elements) = mountStage("box", "other")
        dragHandleAcross(store, elements, "ciacola-stage-resize-handle-selection-SE")
    }

    @Test
    fun `a rotation does not go on to the element with the same ID on the next slide`() = runComposeUiTest {
        val (store, elements) = mountStage("box")
        val overlay = onNodeWithTag(OVERLAY)
        overlay.performKeyInput { keyDown(PrimaryModifierKey) }
        dragHandleAcross(store, elements, "ciacola-stage-resize-handle-box-SE")
        overlay.performKeyInput { keyUp(PrimaryModifierKey) }
    }

    /** Drags the label of the field [tag] on slide 1, shows slide 2 with the button down, drags on and releases. */
    private fun ComposeUiTest.scrubAcross(select: String, tag: String) {
        val (store, elements) = mount(setOf(select)) { elements ->
            Box(Modifier.size(388.dp, 4000.dp)) { DocumentElementInspectorUi(controller = elements) }
        }
        val initial = store.document
        val label = onNodeWithTag("ciacola-scrub-label-$tag", useUnmergedTree = true)
        fun drag(begins: Boolean) = label.performMouseInput {
            if (begins) {
                moveTo(center)
                press()
            }
            repeat(4) {
                moveBy(Offset(10.dp.toPx(), 0f))
                advanceEventTime(30)
            }
        }
        drag(begins = true)
        waitForIdle()
        val scrubbed = store.document.slides[0]
        assertNotEquals(initial.slides[0], scrubbed, "the drag edits slide 1")

        runOnIdle { stageSlide = 1 }
        waitForIdle()
        assertEquals("s2", elements.activeSlideId)
        drag(begins = false)
        waitForIdle()
        label.performMouseInput { release() }
        waitForIdle()

        assertEquals(initial.slides[1], store.document.slides[1], "slide 2 is unchanged")
        assertEquals(scrubbed, store.document.slides[0], "slide 1 keeps the value it had when the slide changed")
        assertEquals(1, store.undoHistoryLabels().size)
        assertFalse(store.hasOpenTransaction)
    }

    @Test
    fun `a drag of the X label does not go on to the next slide`() = runComposeUiTest {
        scrubAcross("box", "ciacola-doc-frame-x")
    }

    @Test
    fun `a drag of the header rows label does not go on to the next slide`() = runComposeUiTest {
        scrubAcross("table", "ciacola-table-headerRows")
    }

    private companion object {
        const val OVERLAY = "ciacola-doc-stage-direct-edit"
    }
}

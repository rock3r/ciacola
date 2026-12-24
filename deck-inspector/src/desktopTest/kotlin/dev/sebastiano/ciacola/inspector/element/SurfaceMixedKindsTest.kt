package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Surface rows edit every selected element that can have a surface, each under its own kind. */
@OptIn(ExperimentalTestApi::class)
class SurfaceMixedKindsTest {

    private val surface = SurfaceSpec(fill = Fill.Solid("accent"), cornerRadius = 4.0, padding = PaddingSpec(10.0))

    /** A text, a code block and a rectangle, which has no surface. The text is the primary one. */
    private fun setup(ids: Set<String> = setOf("text", "code", "rect")): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        fun frame(y: Double) = FrameSpec(x = 100.0, y = y, w = 200.0, h = 100.0)
        val nodes = listOf(
            NodeSpec(id = "text", frame = frame(100.0), text = TextPayload(value = RichTextValue.Plain("words"), surface = surface)),
            NodeSpec(id = "code", frame = frame(300.0), code = CodePayload(value = "val x = 1", surface = surface)),
            NodeSpec(id = "rect", frame = frame(500.0), shape = ShapePayload(geometry = ShapeGeometry.Rect)),
        )
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes)
        val store = DeckDocumentStore(DeckDocument(id = "surfaces", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNodes(ids, primaryId = "text")
        return store to c
    }

    private fun DeckDocumentStore.node(id: String) = document.slides.single().nodes.first { it.id == id }

    private fun DeckDocumentStore.surfaces(beat: Int = 0): List<SurfaceSpec?> =
        listOf("text", "code").map { surfaceOf(JsonMergePatch.resolveNodeAtBeat(node(it), beat)) }

    private fun ComposeUiTest.show(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.type(tag: String, value: String) {
        val field = onNodeWithTag("ciacola-scrub-input-$tag", useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement(value)
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
    }

    private fun ComposeUiTest.pickForegroundFill() {
        onNodeWithTag("ciacola-doc-surface-fill-token-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-surface-fill-token-foreground", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    /** Undoes one step and expects the deck of [before], with nothing more to undo. */
    private fun ComposeUiTest.assertOneUndoStepBackTo(before: DeckDocument, store: DeckDocumentStore) {
        runOnIdle { store.undo() }
        assertEquals(before, store.document)
        assertFalse(store.canUndo, "one undo step")
    }

    @Test
    fun `a fill goes to each kind and adds no second payload`() = runComposeUiTest {
        val (store, c) = setup()
        val before = store.document
        show(c)
        pickForegroundFill()
        val filled = surface.copy(fill = Fill.Solid("foreground"))
        assertEquals(listOf<SurfaceSpec?>(filled, filled), store.surfaces())
        assertEquals(listOf(1, 1, 1), listOf("text", "code", "rect").map { store.node(it).payloadKinds.size })
        assertEquals(before.slides.single().nodes.last(), store.node("rect"), "a rectangle has no surface")
        assertOneUndoStepBackTo(before, store)
    }

    @Test
    fun `a typed radius goes to each kind`() = runComposeUiTest {
        val (store, c) = setup()
        val before = store.document
        show(c)
        type("ciacola-doc-surface-radius", "24")
        assertEquals(listOf<Double?>(24.0, 24.0), store.surfaces().map { it?.cornerRadius })
        assertOneUndoStepBackTo(before, store)
    }

    @Test
    fun `a padding scrub moves each kind in one undo step`() = runComposeUiTest {
        val (store, c) = setup()
        val before = store.document
        show(c)
        onNodeWithTag("ciacola-scrub-label-ciacola-doc-surface-padding", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            repeat(4) {
                moveBy(Offset(10f, 0f))
                advanceEventTime(30)
            }
            release()
        }
        waitForIdle()
        val (text, code) = store.surfaces().map { it?.padding?.left ?: 0.0 }
        assertTrue(text > 10.0, "the scrub changes the padding, now $text")
        assertEquals(text, code)
        assertOneUndoStepBackTo(before, store)
    }

    @Test
    fun `This build writes each kind on that build only and so does reset`() = runComposeUiTest {
        val (store, c) = setup()
        c.selectLocation("s1", 1)
        c.editAllBuilds = false
        show(c)
        type("ciacola-doc-surface-radius", "24")
        assertEquals(listOf<Double?>(4.0, 4.0), store.surfaces(beat = 0).map { it?.cornerRadius }, "the base keeps its radius")
        assertEquals(listOf<Double?>(24.0, 24.0), store.surfaces(beat = 1).map { it?.cornerRadius })
        onNodeWithTag("ciacola-scrub-input-ciacola-doc-surface-radius", useUnmergedTree = true).performMouseInput { rightClick() }
        waitForIdle()
        assertEquals(listOf<Double?>(null, null), store.surfaces(beat = 1).map { it?.cornerRadius }, "reset reaches both elements")
        assertEquals(listOf<Double?>(4.0, 4.0), store.surfaces(beat = 0).map { it?.cornerRadius })
        runOnIdle { store.undo() }
        assertEquals(listOf<Double?>(24.0, 24.0), store.surfaces(beat = 1).map { it?.cornerRadius }, "one undo step")
    }

    @Test
    fun `a single text changes as before`() = runComposeUiTest {
        val (store, c) = setup(ids = setOf("text"))
        show(c)
        pickForegroundFill()
        type("ciacola-doc-surface-radius", "24")
        type("ciacola-doc-surface-padding", "6")
        val edited = SurfaceSpec(fill = Fill.Solid("foreground"), cornerRadius = 24.0, padding = PaddingSpec(6.0))
        assertEquals(listOf<SurfaceSpec?>(edited, surface), store.surfaces(), "only the selected text changes")
    }
}

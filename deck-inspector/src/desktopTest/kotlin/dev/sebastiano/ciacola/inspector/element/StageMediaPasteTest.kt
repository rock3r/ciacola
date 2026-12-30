package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Paste, by command and from the right-click menus, when another app copied media. */
class StageMediaPasteTest {
    private class FakeMedia : StageMediaHost {
        var isCopiedLast = true
        val pastedAt = mutableListOf<Offset?>()

        override fun onElementsCopied() {
            isCopiedLast = false
        }

        override fun isMediaCopiedLast(): Boolean = isCopiedLast

        override fun pasteMedia(targetStagePoint: Offset?): Boolean = pastedAt.add(targetStagePoint)
    }

    private val store = DeckDocumentStore(
        DeckDocument(
            id = "talk",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    nodes = listOf(
                        NodeSpec(
                            id = "title",
                            frame = FrameSpec(100.0, 100.0, 400.0, 80.0),
                            text = TextPayload(value = RichTextValue.Plain("Hello")),
                        ),
                    ),
                ),
                SlideSpec(id = "back", reprise = "s1"),
            ),
        ),
        initialLoad = DeckLoadState.Loaded,
    )
    private val controller = DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
    private val media = FakeMedia()

    @BeforeTest
    fun connect() {
        DocumentElementArrangeOps.clearNodeClipboardForTests()
        DocumentElementArrangeOps.registerHostCallbacks(controller, StageHostCallbacks(media = media))
    }

    @AfterTest
    fun disconnect() {
        DocumentElementArrangeOps.unregisterHostCallbacks(controller)
        DocumentElementArrangeOps.clearNodeClipboardForTests()
    }

    @Test
    fun bothRightClickMenusPasteMediaAtTheClickedPoint() {
        val point = Offset(300f, 200f)
        DocumentElementArrangeOps.buildCanvasContextMenuItems(controller, point).single { it.label == "Paste" }.onClick()
        DocumentElementArrangeOps.buildNodeContextMenuItems(controller, setOf("title"), point).single { it.label == "Paste" }.onClick()
        assertEquals(listOf<Offset?>(point, point), media.pastedAt)

        media.isCopiedLast = false
        val labels = DocumentElementArrangeOps.buildCanvasContextMenuItems(controller, point).map { it.label }
        assertFalse("Paste" in labels, "nothing is copied: $labels")
    }

    @Test
    fun elementsCopiedLastPasteAsElements() {
        controller.selectNode("title")
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(controller))
        assertTrue(DocumentElementArrangeOps.pasteNodes(controller))

        assertEquals(emptyList(), media.pastedAt)
        assertEquals(2, store.document.slides.first().nodes.size)
    }

    @Test
    fun aReturnSlideSaysThatNothingWasPasted() {
        controller.selectLocation("back", 0)
        assertFalse(DocumentElementArrangeOps.canPasteNodes(controller))
        assertFalse(DocumentElementArrangeOps.pasteNodes(controller))

        assertEquals(emptyList(), media.pastedAt)
        assertEquals(HUB_PASTE_NOTICE, controller.pasteNotice?.text)
    }

    @Test
    fun aReadOnlyDeckPastesNoMedia() {
        store.setSyncState(SyncState.ReadOnly("test"))
        assertFalse(DocumentElementArrangeOps.pasteNodes(controller))
        assertEquals(emptyList(), media.pastedAt)
    }
}

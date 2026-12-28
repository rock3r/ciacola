package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** File ▸ Open Recovery Copy… while a text still has typed characters that are not saved yet. */
class OpenRecoveryCopyWhileTypingTest {
    private val dir: Path = createTempDirectory("ciacola-recovery-while-typing")
    private val file: Path = dir.resolve("talk.deck.json")
    private val store = DeckDocumentStore()
    private val sync = DeckFileSync(file, dir.resolve("recovery"), store)
    private val controller = DocumentSyncController(
        store = store,
        fileSync = sync,
        onOpenRecoveryFile = { openRecoveryCopyIntoStore(it, DeckEntry(id = "talk", title = "Talk"), store) },
        ownerContext = Dispatchers.Default,
    )

    @AfterTest
    fun tearDown() {
        controller.close()
        sync.close()
        dir.toFile().deleteRecursively()
    }

    private fun deck(text: String) = DeckDocument(
        id = "talk",
        title = "Talk",
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 80.0),
                        text = TextPayload(value = RichTextValue.Plain(text)),
                    ),
                ),
            ),
        ),
    )

    private fun titleText(): String? =
        store.document.slides.single().nodes.single { it.id == "title" }.text?.value?.plainText

    /** The deck file says "Hello", and one recovery copy says "Older". */
    private suspend fun openDeckWithACopy(): StudioWorkspaceController {
        Files.writeString(file, CanonicalJson.print(deck("Hello")))
        assertEquals(DeckLoadState.Loaded, sync.open())
        assertTrue(store.edit("Older text") { deck("Older") })
        sync.saveRecoveryCopy(label = "close-recovery").getOrThrow()
        assertEquals(DeckLoadState.Loaded, sync.open())
        assertEquals("Hello", titleText())
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store),
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store),
        )
    }

    @Test
    fun `undo after opening a copy brings back the text typed on the stage`() = runBlocking {
        val workspace = openDeckWithACopy()
        val element = workspace.elementController
        element.selectLocation("s1", 0)
        assertTrue(element.startInlineTextEdit("title"))
        assertTrue(element.previewInlineTextEdits(listOf(TextRangeEdit(start = 5, removedLength = 0, insertedText = " world")), "Hello world"))

        assertNotNull(openRecoveryPickerWithTypedText(workspace, controller)).join()
        assertTrue(controller.recoveryPickerOpen)
        controller.openRecoveryEntry(controller.recoveryEntries.single())?.join()

        assertNull(element.inlineEditingNodeId, "no text edit is left open that could write into the copy")
        assertEquals("Older", titleText())
        store.undo()
        assertEquals("Hello world", titleText())
    }

    @Test
    fun `a value typed in a field is saved before the picker opens`() = runBlocking {
        val workspace = openDeckWithACopy()
        val pickerWasOpen = mutableListOf<Boolean>()
        workspace.pendingTextEdits.register(flush = { pickerWasOpen += controller.recoveryPickerOpen })

        assertNull(openRecoveryPickerWithTypedText(workspace, null))
        assertEquals(emptyList(), pickerWasOpen)

        assertNotNull(openRecoveryPickerWithTypedText(workspace, controller)).join()
        assertEquals(listOf(false), pickerWasOpen)
        assertTrue(controller.recoveryPickerOpen)
    }
}

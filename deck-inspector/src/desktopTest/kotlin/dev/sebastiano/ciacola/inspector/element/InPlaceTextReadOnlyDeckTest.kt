package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Another program saves the deck file in a newer format while the author types on a slide, so the deck becomes
 * read-only. The deck file, its sync and its close guard are real.
 */
@OptIn(ExperimentalTestApi::class)
class InPlaceTextReadOnlyDeckTest {
    private val dir: Path = Files.createTempDirectory("ciacola-stage-text-read-only-")
    private val deckFile: Path = dir.resolve("talk.deck.json")
    private val store = DeckDocumentStore()
    private val fileSync = DeckFileSync(targetFile = deckFile, recoveryRootDir = dir.resolve("recovery"), store = store, pollIntervalMs = 60_000L)
    private val sync = DocumentSyncController(store = store, fileSync = fileSync, ownerContext = Dispatchers.Default)
    private lateinit var controller: DocumentElementInspectorController

    private val savedDeck = CanonicalJson.print(
        DeckDocument(
            id = "talk",
            title = "Talk",
            themes = mapOf("dark" to DeckThemeSpec()),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "headline",
                            frame = FrameSpec(x = 120.0, y = 120.0, w = 420.0, h = 80.0),
                            text = TextPayload(value = RichTextValue.Plain("Initial")),
                        ),
                    ),
                ),
                SlideSpec(id = "s2", beats = listOf(BeatSpec())),
            ),
        ),
    )

    @BeforeTest
    fun openDeck() {
        Files.writeString(deckFile, savedDeck)
        runBlocking { assertEquals(DeckLoadState.Loaded, fileSync.open()) }
        controller = DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
    }

    @AfterTest
    fun closeDeck() {
        sync.close()
        fileSync.close()
        dir.toFile().deleteRecursively()
    }

    private fun headline(): String? = store.document.slides.first().nodes.single().text?.value?.plainText

    private fun ComposeUiTest.startEditing() {
        val stageFocus = FocusRequester()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(
                        controller = controller,
                        stageScale = 0.5f,
                        enabled = true,
                        onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } },
                    ) {
                        Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag(STAGE))
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { controller.selectNode("headline") }
        waitForIdle()
        onNodeWithTag(STAGE).requestFocus()
        onNodeWithTag(STAGE).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag(FIELD).assertIsFocused()
    }

    private fun ComposeUiTest.type(text: String) {
        onNodeWithTag(FIELD).performTextInput(text)
        waitForIdle()
    }

    /** What another program does: it puts another file in the place of the deck file, and Studio sees it. */
    private fun ComposeUiTest.replaceDeckFile(text: String) {
        val other = dir.resolve("other.tmp")
        Files.writeString(other, text)
        Files.move(other, deckFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        runOnIdle { runBlocking { fileSync.pollExternalChangesNow() } }
        waitForIdle()
    }

    private fun ComposeUiTest.saveTheDeckFileInANewerFormat() {
        replaceDeckFile(NEWER_FORMAT)
        assertIs<SyncState.ReadOnly>(store.sync, "precondition: the deck is read-only")
    }

    @Test
    fun `Esc keeps the typed text on the slide, and it is saved when the deck can be edited again`() = runComposeUiTest {
        startEditing()
        type(" typed")
        saveTheDeckFileInANewerFormat()
        type(" more")

        onNodeWithTag(FIELD).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()

        assertNull(controller.inlineEditingNodeId, "Esc leaves editing")
        assertEquals("Initial typed more", headline(), "the slide keeps the text")
        assertEquals(NEWER_FORMAT, Files.readString(deckFile), "Studio does not write over the newer file")

        replaceDeckFile(savedDeck)
        runOnIdle { runBlocking { assertEquals(SyncState.Saved, fileSync.flushNow()) } }
        assertTrue("Initial typed more" in Files.readString(deckFile), "the text is in the file")
    }

    @Test
    fun `another slide keeps the typed text`() = runComposeUiTest {
        startEditing()
        type(" typed")
        saveTheDeckFileInANewerFormat()

        runOnIdle { controller.selectLocation("s2", 0) }
        waitForIdle()

        assertEquals("Initial typed", headline())
    }

    @Test
    fun `closing the deck while typing asks about the text`() = runComposeUiTest {
        startEditing()
        type(" typed")
        saveTheDeckFileInANewerFormat()

        var closed = false
        runOnIdle {
            controller.saveOpenTextEdits() // As every way out of the deck does first.
            val result = runBlocking { sync.requestClose(onAllowClose = { closed = true }) }
            assertIs<CloseFlushResult.HeldWriteFailed>(result, "Studio asks, and offers a recovery copy")
        }

        assertFalse(closed)
        assertEquals("Initial typed", headline())
    }

    @Test
    fun `an editor without typed text closes, because the slide would not show new text`() = runComposeUiTest {
        startEditing()

        saveTheDeckFileInANewerFormat()

        assertNull(controller.inlineEditingNodeId)
        onNodeWithTag(STAGE).assertIsFocused()
        assertEquals("Initial", headline())
        assertFalse(store.isDirty)
    }

    private companion object {
        const val STAGE = "test-stage-root"
        const val FIELD = "ciacola-doc-inline-text-field"
        const val NEWER_FORMAT = """{"format": 99, "id": "talk"}"""
    }
}

package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/**
 * A clean reload of the deck file (for example, a coding agent saving it) is an ordinary step in
 * Studio's undo history: `Ctrl+Z` / `⌘Z` puts Studio's previous version back and writes it to
 * disk, and redo re-applies the disk version. Local edits made after a reload are undone first.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalPathApi::class)
class StudioUndoExternalReloadTest {
    private class Scene(val store: DeckDocumentStore, val sync: DeckFileSync, val file: Path)

    private fun writeAtomically(target: Path, doc: DeckDocument) {
        val tmp = target.parent.resolve(".ext-${System.nanoTime()}.tmp")
        Files.writeString(tmp, CanonicalJson.print(doc))
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun ComposeUiTest.showStudio(dir: Path): Scene {
        val specimens = AllDocumentDecks.foundation.specimens
        val file = dir.resolve("talk.deck.json")
        writeAtomically(file, loadFoundationTestDocument().copy(title = "Studio Title"))
        val store = DeckDocumentStore()
        val sync = DeckFileSync(file, dir.resolve("recovery"), store, specimenRegistry = specimens)
        runBlocking { assertEquals(DeckLoadState.Loaded, sync.open()) }
        setContent {
            val workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = DocumentTimelineController(store = store, specimens = specimens),
                    elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                    keymap = StudioKeymap(isMac = false),
                )
            }
            Box(Modifier.size(800.dp, 500.dp).studioKeyTestHost(workspace)) {
                Box(Modifier.size(600.dp, 300.dp).focusable().testTag("stage"))
            }
        }
        waitForIdle()
        onNodeWithTag("stage").requestFocus()
        waitForIdle()
        return Scene(store, sync, file)
    }

    private fun Scene.reloadExternal(title: String) = runBlocking {
        writeAtomically(file, store.document.copy(title = title))
        sync.pollExternalChangesNow()
    }

    /** Presses `Ctrl+Z` (undo), or `Ctrl+Shift+Z` (redo) with [shift], on the stage (Linux keymap). */
    private fun ComposeUiTest.pressUndo(shift: Boolean = false) {
        onNodeWithTag("stage").performKeyInput {
            withKeyDown(Key.CtrlLeft) {
                if (shift) withKeyDown(Key.ShiftLeft) { pressKey(Key.Z) } else pressKey(Key.Z)
            }
        }
        waitForIdle()
    }

    @Test
    fun undoShortcutRestoresStudioVersionAfterAReloadAndRedoReappliesTheDiskVersion() = runComposeUiTest {
        val dir = Files.createTempDirectory("ciacola-reload-undo-")
        try {
            val scene = showStudio(dir)
            scene.reloadExternal("Agent Title")
            waitForIdle()
            assertEquals("Agent Title", scene.store.document.title)
            assertEquals(1L, scene.sync.externalReloadCount)

            pressUndo()
            assertEquals("Studio Title", scene.store.document.title, "Ctrl+Z undoes the reload")
            assertEquals(SyncState.Saved, runBlocking { scene.sync.flushNow() })
            runBlocking { scene.sync.pollExternalChangesNow() }
            assertEquals("Studio Title", scene.store.document.title, "Studio's own save is not a new reload")
            assertEquals(1L, scene.sync.externalReloadCount)
            assertEquals(CanonicalJson.print(scene.store.document), Files.readString(scene.file), "Studio's version is saved back")

            pressUndo(shift = true)
            assertEquals("Agent Title", scene.store.document.title, "redo re-applies the disk version")
            assertEquals(SyncState.Saved, runBlocking { scene.sync.flushNow() })
            assertEquals(CanonicalJson.print(scene.store.document), Files.readString(scene.file))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun undoShortcutAfterALocalEditUndoesTheEditBeforeTheReload() = runComposeUiTest {
        val dir = Files.createTempDirectory("ciacola-reload-undo-edit-")
        try {
            val scene = showStudio(dir)
            scene.reloadExternal("Agent Title")
            runOnIdle { scene.store.edit("Rename") { it.copy(title = "Local Title") } }
            waitForIdle()

            pressUndo()
            assertEquals("Agent Title", scene.store.document.title, "the local edit is undone, the reload stays")

            pressUndo(shift = true)
            assertEquals("Local Title", scene.store.document.title, "the local edit is not lost")
        } finally {
            dir.deleteRecursively()
        }
    }
}

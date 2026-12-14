package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * The actions that the recovery picker, the close guard and the load-state gate start run in the
 * sync controller's own scope (#238). They keep running when the UI that started them leaves
 * composition, and closing the controller cancels them.
 */
@OptIn(ExperimentalTestApi::class)
class SyncDialogActionsOutliveDialogsTest {

    private fun deck(title: String): DeckDocument = DeckDocument(
        id = "outlive-dialogs-deck",
        title = title,
        slides = listOf(SlideSpec(id = "slide-1", title = "Title")),
    )

    private fun writeDeck(path: Path, doc: DeckDocument) {
        Files.createDirectories(path.parent)
        Files.writeString(path, CanonicalJson.print(doc), StandardCharsets.UTF_8)
    }

    /** A deck in an unresolved `Unwritten` conflict: Studio edited it, and so did another app. */
    private class Fixture(
        val tempDir: Path,
        val deckFile: Path,
        val store: DeckDocumentStore,
        val sync: DeckFileSync,
        val io: GatedDispatcher,
    )

    /** The file sync runs its disk work on [GatedDispatcher], so a test can hold an action mid-way. */
    private fun fileSync(deckFile: Path, tempDir: Path, store: DeckDocumentStore, io: GatedDispatcher) =
        DeckFileSync(deckFile, tempDir.resolve("recovery"), store, ioDispatcher = io.dispatcher)

    private suspend fun openConflict(): Fixture {
        val tempDir = Files.createTempDirectory("ciacola-sync-dialogs-outlive-")
        val deckFile = tempDir.resolve("outlive.deck.json")
        writeDeck(deckFile, deck("Original"))
        val store = DeckDocumentStore()
        val io = GatedDispatcher(startHeld = false)
        val sync = fileSync(deckFile, tempDir, store, io)
        sync.open()
        store.edit("Local") { it.copy(title = "Local") }
        writeDeck(deckFile, deck("External"))
        sync.flushNow()
        assertIs<SyncState.Conflict>(store.sync)
        return Fixture(tempDir, deckFile, store, sync, io)
    }

    /** A deck whose file on disk is not valid JSON, so the load-state gate shows its invalid screen. */
    private suspend fun openInvalid(): Fixture {
        val tempDir = Files.createTempDirectory("ciacola-sync-gate-outlive-")
        val deckFile = tempDir.resolve("invalid.deck.json")
        Files.writeString(deckFile, "{ not json", StandardCharsets.UTF_8)
        val store = DeckDocumentStore()
        val io = GatedDispatcher(startHeld = false)
        val sync = fileSync(deckFile, tempDir, store, io)
        sync.open()
        assertIs<DeckLoadState.Invalid>(store.load)
        return Fixture(tempDir, deckFile, store, sync, io)
    }

    /**
     * A deck whose sync folder had a stray temporary file when it opened, so the quarantine holds an
     * `Unknown` copy that the recovery picker can dismiss. The picker is open.
     */
    private suspend fun openWithDismissibleQuarantineEntry(
        controller: (Fixture) -> DocumentSyncController,
    ): Pair<Fixture, DocumentSyncController> {
        val tempDir = Files.createTempDirectory("ciacola-sync-picker-outlive-")
        val deckFile = tempDir.resolve("picker.deck.json")
        writeDeck(deckFile, deck("Original"))
        val syncDir = Files.createDirectories(tempDir.resolve(".picker.deck.json.sync"))
        Files.writeString(syncDir.resolve("stray-transaction.tmp"), "stray", StandardCharsets.UTF_8)
        val store = DeckDocumentStore()
        val io = GatedDispatcher(startHeld = false)
        val sync = fileSync(deckFile, tempDir, store, io)
        sync.open()
        val fixture = Fixture(tempDir, deckFile, store, sync, io)
        val c = controller(fixture)
        c.openRecoveryPicker()
        assertTrue(c.recoveryEntries.any { it.canDismiss }, "Expected a dismissible entry in ${c.recoveryEntries}")
        return fixture to c
    }

    /**
     * Shows [ui], holds the file sync's disk work, and clicks [click]. The UI then leaves composition
     * before the action can finish, and only after that are the action ([owner]) and its disk work
     * ([io]) released. An action that the UI's own scope started is cancelled at that point.
     */
    private fun ComposeUiTest.clickThenLeaveComposition(
        owner: GatedDispatcher,
        io: GatedDispatcher,
        click: ComposeUiTest.() -> Unit,
        ui: @Composable () -> Unit,
    ) {
        var shown by mutableStateOf(true)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box { if (shown) ui() }
            }
        }
        waitForIdle()
        io.hold()
        click()
        waitForIdle()

        // The UI leaves composition before the action finishes.
        shown = false
        waitForIdle()

        owner.release()
        io.release()
    }

    private fun Fixture.cleanUp(controller: DocumentSyncController, gated: GatedDispatcher) {
        controller.close()
        gated.close()
        io.close()
        sync.close()
        tempDir.toFile().deleteRecursively()
    }

    @Test
    fun saveRecoveryCopyAndCloseKeepsRunningAfterTheCloseGuardLeavesComposition() = runComposeUiTest {
        val fixture = runBlocking { openConflict() }
        val gated = GatedDispatcher()
        val controller = DocumentSyncController(fixture.store, fixture.sync, ownerContext = gated.dispatcher)
        var allowedClose = false
        try {
            val held = runBlocking { controller.requestClose(onAllowClose = { allowedClose = true }) }
            assertIs<CloseFlushResult.HeldConflict>(held)

            clickThenLeaveComposition(
                gated,
                fixture.io,
                click = { onNodeWithTag(SyncUiTestTags.BTN_SAVE_RECOVERY_AND_CLOSE).performClick() },
            ) {
                DocumentCloseGuardDialog(controller = controller, onAllowClose = { allowedClose = true })
            }

            waitUntil(timeoutMillis = 10_000) { allowedClose && !controller.isBusy }
            assertEquals(CloseGuardState.Idle, controller.closeGuard)
        } finally {
            fixture.cleanUp(controller, gated)
        }
    }

    @Test
    fun dismissQuarantineEntryKeepsRunningAfterTheRecoveryPickerLeavesComposition() = runComposeUiTest {
        val gated = GatedDispatcher()
        val (fixture, controller) = runBlocking {
            openWithDismissibleQuarantineEntry {
                DocumentSyncController(it.store, it.sync, ownerContext = gated.dispatcher)
            }
        }
        try {
            // Only quarantine copies have a Dismiss button, so the first one belongs to this entry.
            val dismissed = controller.recoveryEntries.first { it.canDismiss }

            clickThenLeaveComposition(
                gated,
                fixture.io,
                click = { onAllNodesWithText("Dismiss")[0].performClick() },
            ) {
                DocumentRecoveryPickerPanel(controller = controller)
            }

            waitUntil(timeoutMillis = 10_000) { controller.recoveryEntries.none { it.path == dismissed.path } }
        } finally {
            fixture.cleanUp(controller, gated)
        }
    }

    @Test
    fun reReadFileKeepsRunningAfterTheLoadStateGateLeavesComposition() = runComposeUiTest {
        val fixture = runBlocking { openInvalid() }
        val gated = GatedDispatcher()
        val controller = DocumentSyncController(fixture.store, fixture.sync, ownerContext = gated.dispatcher)
        try {
            writeDeck(fixture.deckFile, deck("Fixed"))

            clickThenLeaveComposition(
                gated,
                fixture.io,
                click = { onNodeWithText("Re-read File").performClick() },
            ) {
                DocumentLoadStateGate(store = fixture.store, controller = controller, onAllowClose = {}) {}
            }

            waitUntil(timeoutMillis = 10_000) { fixture.store.load == DeckLoadState.Loaded }
            assertEquals("Fixed", fixture.store.document.title)
        } finally {
            fixture.cleanUp(controller, gated)
        }
    }

    @Test
    fun openRecoveryCopyKeepsRunningAfterTheLoadStateGateLeavesComposition() = runComposeUiTest {
        val fixture = runBlocking { openInvalid() }
        val gated = GatedDispatcher()
        val controller = DocumentSyncController(fixture.store, fixture.sync, ownerContext = gated.dispatcher)
        try {
            clickThenLeaveComposition(
                gated,
                fixture.io,
                click = { onNodeWithText("Open Recovery Copy…").performClick() },
            ) {
                DocumentLoadStateGate(store = fixture.store, controller = controller, onAllowClose = {}) {}
            }

            waitUntil(timeoutMillis = 10_000) { controller.recoveryPickerOpen }
        } finally {
            fixture.cleanUp(controller, gated)
        }
    }

    @Test
    fun closingTheControllerCancelsItsDialogAndGateActions() {
        runBlocking {
            // Save Recovery Copy and Close.
            run {
                val fixture = openConflict()
                val gated = GatedDispatcher()
                val controller = DocumentSyncController(fixture.store, fixture.sync, ownerContext = gated.dispatcher)
                var allowedClose = false
                try {
                    controller.requestClose(onAllowClose = { allowedClose = true })
                    val job = controller.startSaveRecoveryCopyAndClose(onAllowClose = { allowedClose = true })
                    assertCancelledByClose(controller, gated, job)
                    assertFalse(allowedClose, "a cancelled save does not allow the close")
                    assertIs<CloseGuardState.Confirming>(controller.closeGuard)
                } finally {
                    fixture.cleanUp(controller, gated)
                }
            }

            // Dismiss a quarantine entry.
            run {
                val gated = GatedDispatcher()
                val (fixture, controller) = openWithDismissibleQuarantineEntry {
                    DocumentSyncController(it.store, it.sync, ownerContext = gated.dispatcher)
                }
                try {
                    val entry = controller.recoveryEntries.first { it.canDismiss }
                    val job = controller.startDismissQuarantineEntry(entry)
                    assertCancelledByClose(controller, gated, job)
                    assertTrue(Files.exists(entry.path), "a cancelled dismiss leaves the quarantine copy")
                } finally {
                    fixture.cleanUp(controller, gated)
                }
            }

            // The load-state gate's Re-read File and Open Recovery Copy.
            run {
                val fixture = openInvalid()
                val gated = GatedDispatcher()
                val controller = DocumentSyncController(fixture.store, fixture.sync, ownerContext = gated.dispatcher)
                try {
                    writeDeck(fixture.deckFile, deck("Fixed"))
                    val reload = controller.startPollNow()
                    val openPicker = controller.startOpenRecoveryPicker()
                    controller.close()
                    gated.release()
                    withTimeout(5_000) {
                        reload.join()
                        openPicker.join()
                    }
                    assertTrue(reload.isCancelled && openPicker.isCancelled, "close() cancels the gate's actions")
                    assertIs<DeckLoadState.Invalid>(fixture.store.load)
                    assertFalse(controller.recoveryPickerOpen)
                } finally {
                    fixture.cleanUp(controller, gated)
                }
            }
        }
    }

    private suspend fun assertCancelledByClose(controller: DocumentSyncController, gated: GatedDispatcher, job: Job) {
        controller.close()
        gated.release()
        withTimeout(5_000) { job.join() }
        assertTrue(job.isCancelled, "close() cancels the action")
    }
}

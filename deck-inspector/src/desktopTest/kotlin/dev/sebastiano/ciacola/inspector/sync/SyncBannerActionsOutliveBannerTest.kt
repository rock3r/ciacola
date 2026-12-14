package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * The actions that the sticky sync banner starts run in the sync controller's own scope (#238). They
 * keep running when the banner leaves composition, and closing the controller cancels them.
 */
@OptIn(ExperimentalTestApi::class)
class SyncBannerActionsOutliveBannerTest {

    private fun deck(title: String): DeckDocument = DeckDocument(
        id = "outlive-banner-deck",
        title = title,
        slides = listOf(SlideSpec(id = "slide-1", title = "Title")),
    )

    private fun writeDeck(path: Path, doc: DeckDocument) {
        Files.createDirectories(path.parent)
        Files.writeString(path, CanonicalJson.print(doc), StandardCharsets.UTF_8)
    }

    /**
     * A one-thread dispatcher that runs nothing until [release]. A job started on it stays queued,
     * so a test can change the UI before the job runs.
     */
    private class GatedDispatcher : AutoCloseable {
        private val gate = CountDownLatch(1)
        private val executor: ExecutorService = Executors.newSingleThreadExecutor().also { ex ->
            ex.execute { gate.await() }
        }
        val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()

        fun release() = gate.countDown()

        override fun close() {
            release()
            executor.shutdown()
        }
    }

    /** Opens a deck in an unresolved `Unwritten` conflict: Studio edited it, and so did another app. */
    private suspend fun openConflict(tempDir: Path): Pair<DeckDocumentStore, DeckFileSync> {
        val deckFile = tempDir.resolve("outlive.deck.json")
        writeDeck(deckFile, deck("Original"))
        val store = DeckDocumentStore()
        val sync = DeckFileSync(deckFile, tempDir.resolve("recovery"), store)
        sync.open()
        store.edit("Local") { it.copy(title = "Local") }
        writeDeck(deckFile, deck("External"))
        sync.flushNow()
        assertIs<SyncState.Conflict>(store.sync)
        return store to sync
    }

    @Test
    fun keepStudioVersionKeepsRunningAfterTheBannerLeavesComposition() = runComposeUiTest {
        val tempDir = Files.createTempDirectory("ciacola-sync-outlive-")
        val (store, sync) = runBlocking { openConflict(tempDir) }
        val gated = GatedDispatcher()
        val controller = DocumentSyncController(store, sync, ownerContext = gated.dispatcher)
        var shown by mutableStateOf(true)
        try {
            setContent {
                CiacolaJewelTheme(isDark = true) {
                    if (shown) DocumentSyncStatusBanner(controller = controller)
                }
            }
            waitForIdle()
            onNodeWithText(SyncBannerLabels.KEEP_STUDIO_VERSION, useUnmergedTree = true).performClick()
            waitForIdle()

            // The banner leaves composition before the action runs.
            shown = false
            waitForIdle()
            onNodeWithTag(SyncUiTestTags.STICKY_BANNER, useUnmergedTree = true).assertDoesNotExist()

            gated.release()
            waitUntil(timeoutMillis = 10_000) { store.sync == SyncState.Saved && !controller.isBusy }
            assertEquals("Local", store.document.title)
        } finally {
            controller.close()
            gated.close()
            sync.close()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun closingTheControllerCancelsItsBannerAction() {
        runBlocking { closeCancelsAction() }
    }

    private suspend fun closeCancelsAction() {
        val tempDir = Files.createTempDirectory("ciacola-sync-close-")
        val (store, sync) = openConflict(tempDir)
        val gated = GatedDispatcher()
        val controller = DocumentSyncController(store, sync, ownerContext = gated.dispatcher)
        try {
            val job = controller.startKeepMine()

            controller.close()
            gated.release()
            withTimeout(5_000) { job.join() }

            assertTrue(job.isCancelled, "close() cancels the action")
            assertIs<SyncState.Conflict>(store.sync, "a cancelled Keep Studio Version leaves the conflict open")
        } finally {
            gated.close()
            sync.close()
            tempDir.toFile().deleteRecursively()
        }
    }
}

package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.AtomicExchangeResult
import dev.sebastiano.ciacola.document.AtomicFileOps
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.NativeAtomicFileOps
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncClock
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.inspector.insights.TestFoldersRule
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** The banner of a failed save asks for no choice, and it goes away by itself when a later save works. */
@OptIn(ExperimentalTestApi::class)
class FailedSaveBannerTest {
    @get:Rule
    val folders = TestFoldersRule()

    private class ManualClock : SyncClock {
        val mono = AtomicLong(0L)
        override fun wallTimeMillis(): Long = System.currentTimeMillis()
        override fun monotonicTimeMillis(): Long = mono.get()
    }

    private class FullDisk : AtomicFileOps by NativeAtomicFileOps {
        @Volatile
        var isFull = true
        val attempts = AtomicInteger()

        override fun exchange(pathA: Path, pathB: Path): AtomicExchangeResult {
            attempts.incrementAndGet()
            if (isFull) throw IOException("No space left on device")
            return NativeAtomicFileOps.exchange(pathA, pathB)
        }
    }

    @Test
    fun theBannerStaysWhileTheDiskIsFullAndThenGoesAwayByItself() {
        val root = Files.createTempDirectory("failed-save-banner").also(folders::deleteAfterTest)
        val deckFile = root.resolve("talk.deck.json")
        val deck = DeckDocument(id = "failed-save", title = "Original", slides = listOf(SlideSpec(id = "slide-1", title = "Title")))
        Files.writeString(deckFile, CanonicalJson.print(deck))
        val store = DeckDocumentStore()
        val clock = ManualClock()
        val disk = FullDisk()
        val sync = DeckFileSync(deckFile, root.resolve("recovery"), store, fileOps = disk, clock = clock, pollIntervalMs = 5L)
        val controller = DocumentSyncController(store, sync, ownerContext = Dispatchers.Unconfined)
        val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            runBlocking {
                sync.open()
                store.edit("Local") { it.copy(title = "Local") }
                assertIs<SyncState.WriteFailed>(sync.flushNow())
            }
            sync.startBackgroundSync(background)
            runComposeUiTest {
                setKeymapContent { CiacolaJewelTheme(isDark = true) { DocumentSyncStatusBanner(controller) } }
                // A few attempts fail.
                waitUntil(timeoutMillis = 10_000) {
                    clock.mono.addAndGet(1_000L)
                    disk.attempts.get() >= 3
                }
                waitForIdle()
                onNodeWithTag(SyncUiTestTags.STICKY_BANNER).assertExists()
                onNodeWithText("The disk is full. Free some space. Studio keeps trying.", substring = true, useUnmergedTree = true).assertExists()
                onNodeWithText("Retry", useUnmergedTree = true).assertDoesNotExist()

                disk.isFull = false
                waitUntil(timeoutMillis = 10_000) {
                    clock.mono.addAndGet(1_000L)
                    store.sync == SyncState.Saved
                }
                // The save runs in the background, so the banner goes away a moment after the state changes.
                waitUntil(timeoutMillis = 10_000) {
                    onAllNodesWithTag(SyncUiTestTags.STICKY_BANNER).fetchSemanticsNodes().isEmpty()
                }
                assertTrue("Local" in Files.readString(deckFile))
            }
        } finally {
            background.cancel()
            controller.close()
            sync.close()
        }
    }
}

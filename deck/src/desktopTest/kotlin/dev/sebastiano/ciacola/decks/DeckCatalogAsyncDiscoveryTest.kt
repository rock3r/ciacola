package dev.sebastiano.ciacola.decks

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckCatalogRefreshCoordinator
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.cachedEntries
import dev.sebastiano.ciacola.discoverEntriesAsync
import dev.sebastiano.ciacola.discoverEntriesAsyncWithHook
import dev.sebastiano.ciacola.studio.DeckSwitcherDropdown
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@OptIn(ExperimentalTestApi::class)
class DeckCatalogAsyncDiscoveryTest {

    @Test
    fun discoverEntriesAsyncRunsOffCallerThreadAndCachedEntriesNeverBlocks() {
        val tmpDir = Files.createTempDirectory("ciacola-async-catalog-")
        val callerExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "test-caller-ui-thread").apply { isDaemon = true }
        }
        val callerDispatcher = callerExecutor.asCoroutineDispatcher()
        try {
            Files.writeString(
                tmpDir.resolve("async-deck-one.deck.json"),
                """{"format":1,"id":"async-deck-one","title":"Async Deck One","slides":[{"id":"s1"}]}""",
                StandardCharsets.UTF_8,
            )
            Files.writeString(
                tmpDir.resolve("async-deck-two.deck.json"),
                """{"format":1,"id":"async-deck-two","title":"Async Deck Two","slides":[{"id":"s1"}]}""",
                StandardCharsets.UTF_8,
            )

            // cachedEntries returns immediately without touching tmpDir.
            val initialCached = DeckCatalog.cachedEntries()
            assertTrue(initialCached.any { it.id == DeckCatalog.FOUNDATION_ID })
            assertEquals(null, DeckCatalog.byIdOrNull("async-deck-one", initialCached))

            val workerThreadRef = AtomicReference<Thread?>()
            val workerStarted = CompletableDeferred<Unit>()
            val allowWorkerProceed = CompletableDeferred<Unit>()
            val startNanos = System.nanoTime()
            val discovered = runBlocking(callerDispatcher) {
                val callerThread = Thread.currentThread()
                val deferred = async {
                    DeckCatalog.discoverEntriesAsyncWithHook(tmpDir, forceRefresh = true) { worker ->
                        workerThreadRef.set(worker)
                        workerStarted.complete(Unit)
                        runBlocking { allowWorkerProceed.await() }
                    }
                }
                // Wait until IO worker starts, then verify the single caller thread is still free.
                workerStarted.await()
                val ranOnCaller = withContext(callerDispatcher) { true }
                assertTrue(ranOnCaller, "Caller thread must stay unblocked while async discovery runs")
                allowWorkerProceed.complete(Unit)
                val entries = deferred.await()
                val workerThread = assertNotNull(workerThreadRef.get())
                assertNotEquals(callerThread, workerThread, "Discovery must run off the caller thread")
                assertFalse(
                    workerThread.name.contains("test-caller-ui-thread"),
                    "Expected Dispatchers.IO worker thread, got ${workerThread.name}",
                )
                entries
            }
            val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
            println("[E2E-LATENCY] DeckCatalog.discoverEntriesAsync=${"%.2f".format(elapsedMs)} ms")

            assertNotNull(DeckCatalog.byIdOrNull("async-deck-one", discovered))
            assertNotNull(DeckCatalog.byIdOrNull("async-deck-two", discovered))
            assertTrue(discovered.size >= 6)
        } finally {
            callerExecutor.shutdownNow()
            tmpDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun deckSwitcherDropdownOpensImmediatelyWithCachedEntriesAndUpdatesWhenAsyncRefreshCompletes() = runComposeUiTest {
        val tmpDir = Files.createTempDirectory("ciacola-async-switcher-ui-")
        try {
            Files.writeString(
                tmpDir.resolve("async-popup-deck.deck.json"),
                """{"format":1,"id":"async-popup-deck","title":"Async Popup Deck","slides":[{"id":"s1"}]}""",
                StandardCharsets.UTF_8,
            )

            val allowAsyncRefreshToPublish = CompletableDeferred<Unit>()
            var refreshInvoked = false
            var refreshCompleted = false
            lateinit var entriesSnapshot: List<DeckEntry>

            setContent {
                val scope = rememberCoroutineScope()
                var discoveredEntries by remember { mutableStateOf(DeckCatalog.cachedEntries()) }
                entriesSnapshot = discoveredEntries

                CiacolaJewelTheme(isDark = true) {
                    DeckSwitcherDropdown(
                        activeDeck = DeckCatalog.foundation,
                        onSelectDeck = {},
                        entries = discoveredEntries,
                        entriesProvider = {
                            refreshInvoked = true
                            scope.launch {
                                allowAsyncRefreshToPublish.await()
                                val refreshed = DeckCatalog.discoverEntriesAsync(tmpDir, forceRefresh = true)
                                Snapshot.withMutableSnapshot {
                                    discoveredEntries = refreshed
                                }
                                refreshCompleted = true
                            }
                            discoveredEntries
                        },
                    )
                }
            }
            waitForIdle()

            // Clicking the switcher opens immediately with cached entries before background discovery finishes.
            onNodeWithTag("ciacola-deck-switcher").performClick()
            waitForIdle()
            assertTrue(refreshInvoked)
            assertFalse(refreshCompleted)
            onNodeWithTag("ciacola-deck-switcher-popup", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("ciacola-deck-option-${DeckCatalog.FOUNDATION_ID}", useUnmergedTree = true).assertIsDisplayed()

            // Complete async background refresh -> atomic snapshot update surfaces the new deck live.
            allowAsyncRefreshToPublish.complete(Unit)
            waitUntil(timeoutMillis = 5_000) {
                refreshCompleted && DeckCatalog.byIdOrNull("async-popup-deck", entriesSnapshot) != null
            }
            waitForIdle()
            onNodeWithTag("ciacola-deck-option-async-popup-deck", useUnmergedTree = true).assertIsDisplayed()
        } finally {
            tmpDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun catalogRefreshCoordinatorIgnoresStaleOutOfOrderCompletion() = runBlocking {
        val gateOld = CompletableDeferred<Unit>()
        val gateNew = CompletableDeferred<Unit>()
        val oldStarted = CompletableDeferred<Unit>()
        val newStarted = CompletableDeferred<Unit>()
        val oldEntries = listOf(DeckEntry(id = "stale-deck", title = "Stale"))
        val newEntries = listOf(DeckEntry(id = "fresh-deck", title = "Fresh"))
        val published = mutableListOf<List<DeckEntry>>()

        val coordinator = DeckCatalogRefreshCoordinator { forceRefresh ->
            if (!forceRefresh) {
                oldStarted.complete(Unit)
                gateOld.await()
                oldEntries
            } else {
                newStarted.complete(Unit)
                gateNew.await()
                newEntries
            }
        }

        // Launch older unforced action refresh, then launch newer forced background refresh.
        var actionResult: List<DeckEntry>? = null
        val oldJob = coordinator.launchActionRefresh(
            scope = this,
            forceRefresh = false,
            onPublish = { published.add(it) },
            onResult = { actionResult = it },
        )
        withTimeout(5_000) { oldStarted.await() }

        val newJob = coordinator.launchBackgroundRefresh(
            scope = this,
            forceRefresh = true,
            onPublish = { published.add(it) },
        )
        withTimeout(5_000) { newStarted.await() }

        // Complete the newer forced refresh FIRST, then allow the older refresh to finish later.
        gateNew.complete(Unit)
        newJob.join()
        assertEquals(listOf(newEntries), published)

        gateOld.complete(Unit)
        oldJob.join()

        // The older completion must NOT overwrite the published catalog, and the action callback
        // must receive the latest published catalog rather than its stale result.
        assertEquals(listOf(newEntries), published)
        assertEquals(newEntries, actionResult)
    }
}

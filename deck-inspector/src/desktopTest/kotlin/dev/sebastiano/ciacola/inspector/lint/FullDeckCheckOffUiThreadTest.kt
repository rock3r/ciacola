package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.runtime.snapshots.Snapshot
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * The full-deck check ([DocumentDeckLintController.startFullDeckAudit]) runs its engine work off the
 * caller's thread, on a snapshot of the document. An edit while it runs makes that snapshot stale: the
 * check starts again on the edited document, and a stale result is never published.
 */
class FullDeckCheckOffUiThreadTest {

    // Dark text on the dark stage background: a low-contrast finding on every slide.
    private fun deck(): DeckDocument = DeckDocument(
        id = "full-deck-off-ui-thread",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = (0 until 4).map { s ->
            SlideSpec(
                id = "s$s",
                title = "Slide $s",
                nodes = listOf(
                    NodeSpec(
                        id = "s$s-dim",
                        frame = FrameSpec(x = 120.0, y = 120.0, w = 1200.0, h = 90.0),
                        text = TextPayload(RichTextValue.Plain("Dim line on slide $s"), color = "#121212"),
                    ),
                ),
            )
        },
    )

    private fun DeckDocument.withColor(nodeId: String, color: String): DeckDocument = copy(
        slides = slides.map { s ->
            s.copy(nodes = s.nodes.map { n -> if (n.id == nodeId) n.copy(text = n.text!!.copy(color = color)) else n })
        },
    )

    private fun DocumentDeckLintController.flagged(nodeId: String): Boolean = allIssues.any { it.nodeId == nodeId }

    private fun edit(store: DeckDocumentStore, transform: (DeckDocument) -> DeckDocument) {
        assertTrue(store.edit("Recolor", transform), "the edit applies")
        Snapshot.sendApplyNotifications()
    }

    /** What the engine finds on [document] when it runs on the caller's thread, the way Studio used to run it. */
    private suspend fun directFindings(document: DeckDocument): List<DocumentLintIssue> =
        DocumentDeckLintEngine().use { engine ->
            engine.lintFullDeck(
                document = document,
                themeNames = listOf("dark"),
                ignoreStore = dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore.readOnly(warn = {}),
            ).issues
        }

    private suspend fun awaitLatch(latch: CountDownLatch) = withContext(Dispatchers.IO) {
        assertTrue(latch.await(10, TimeUnit.SECONDS), "the check reaches the hook")
    }

    @Test
    fun theEngineWorkRunsOffTheCallersThreadAndPublishesTheSameFindings() = runBlocking {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        val caller = Thread.currentThread()
        var checkThread: Thread? = null
        controller.fullDeckCheckProgressHook = { checkThread = Thread.currentThread() }

        controller.startFullDeckAudit(scope = this, themeNames = listOf("dark")).join()

        val thread = checkNotNull(checkThread) { "the check reported progress" }
        assertNotEquals(caller, thread, "the engine work does not run on the caller's thread")
        assertTrue(thread.name.startsWith("ciacola-deck-check-"), "it runs on the deck-check thread: ${thread.name}")
        assertEquals(java.lang.Thread.MIN_PRIORITY, thread.priority, "the deck-check thread has low priority")
        assertEquals(directFindings(store.document), controller.allIssues, "same findings, same order")
        assertEquals(LintAuditScope.Deck, controller.auditScope)
        assertFalse(controller.isAuditing)
        assertEquals(1f, controller.progress)
        controller.close()
    }

    @Test
    fun anEditWhileTheCheckRunsRestartsItOnTheEditedDocument() = runBlocking {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        val reached = CountDownLatch(1)
        val edited = CountDownLatch(1)
        val firstSlideChecks = AtomicInteger()
        val blockOnce = AtomicBoolean(true)
        controller.fullDeckCheckProgressHook = { p ->
            if (p <= 0.25f) firstSlideChecks.incrementAndGet()
            if (blockOnce.getAndSet(false)) {
                reached.countDown()
                edited.await(10, TimeUnit.SECONDS)
            }
        }

        val job = controller.startFullDeckAudit(scope = this, themeNames = listOf("dark"))
        awaitLatch(reached)
        edit(store) { it.withColor("s2-dim", "#FFFFFF") }
        edited.countDown()
        job.join()

        assertEquals(2, firstSlideChecks.get(), "the stale run stopped and a new run started")
        assertFalse(controller.flagged("s2-dim"), "the published findings are the edited document's: ${controller.allIssues}")
        assertTrue(controller.flagged("s0-dim") && controller.flagged("s3-dim"))
        assertEquals(directFindings(store.document), controller.allIssues, "same findings as a direct check of the edited deck")
        assertFalse(controller.isAuditing)
        controller.close()
    }

    @Test
    fun anEditAfterTheEngineFinishesStillDropsTheStaleResult() = runBlocking {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        val engineRuns = AtomicInteger()
        controller.beforeFullDeckPublish = {
            // The first result is ready but not yet published when the edit lands.
            if (engineRuns.incrementAndGet() == 1) edit(store) { it.withColor("s1-dim", "#FFFFFF") }
        }

        controller.startFullDeckAudit(scope = this, themeNames = listOf("dark")).join()

        assertEquals(2, engineRuns.get(), "the stale result was dropped and the check ran again")
        assertFalse(controller.flagged("s1-dim"), "the stale finding is never published: ${controller.allIssues}")
        assertEquals(directFindings(store.document), controller.allIssues)
        controller.close()
    }

    @Test
    fun aStaleRunNeverReplacesTheFindingsOfANewerSlideCheck() = runBlocking {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blockOnce = AtomicBoolean(true)
        controller.fullDeckCheckProgressHook = {
            if (blockOnce.getAndSet(false)) {
                reached.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        // Every list the full-deck check is about to publish is recorded, so a stale list fails the test.
        val published = mutableListOf<List<DocumentLintIssue>>()
        controller.beforeFullDeckPublish = { published += controller.allIssues }

        val audit = controller.startFullDeckAudit(scope = this, themeNames = listOf("dark"))
        awaitLatch(reached)
        edit(store) { it.withColor("s1-dim", "#FFFFFF") }
        val slideCheck = launch { controller.lintSlideNow(slideIndex = 1, themeNames = listOf("dark")) }
        release.countDown()
        slideCheck.join()
        audit.join()
        published += controller.allIssues

        assertFalse(controller.flagged("s1-dim"), "the fixed line stays fixed: ${controller.allIssues}")
        assertTrue(controller.flagged("s0-dim") && controller.flagged("s2-dim") && controller.flagged("s3-dim"))
        assertTrue(
            published.none { list -> list.any { it.nodeId == "s1-dim" } },
            "no list the check saw or left ever showed the stale finding: $published",
        )
        assertEquals(directFindings(store.document), controller.allIssues)
        controller.close()
    }

    @Test
    fun cancellingTheCheckStopsItWithoutPublishing() = runBlocking {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blockOnce = AtomicBoolean(true)
        controller.fullDeckCheckProgressHook = {
            if (blockOnce.getAndSet(false)) {
                reached.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }

        val audit = controller.startFullDeckAudit(scope = this, themeNames = listOf("dark"))
        awaitLatch(reached)
        controller.cancelAudit()
        release.countDown()
        audit.join()

        assertTrue(audit.isCancelled)
        assertEquals(emptyList(), controller.allIssues, "a cancelled check publishes nothing")
        assertEquals(LintAuditScope.None, controller.auditScope)
        assertFalse(controller.isAuditing)
        controller.close()
    }
}

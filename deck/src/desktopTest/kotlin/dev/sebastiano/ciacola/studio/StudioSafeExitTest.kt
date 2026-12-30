package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.welcome.StalledDispatcher
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import dev.sebastiano.ciacola.document.StudioSessionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

/**
 * The app-level save before exit: it writes pending deck and review edits before the exit runs, and
 * it never exits silently when the deck cannot be saved.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalPathApi::class)
class StudioSafeExitTest {
    private val dir: Path = Files.createTempDirectory("ciacola-safe-exit-")
    private val deckDir: Path = Files.createDirectories(dir.resolve("deck"))
    private val opened = mutableListOf<AutoCloseable>()

    @AfterTest
    fun cleanUp() {
        deckDir.toFile().setWritable(true)
        opened.forEach { runCatching { it.close() } }
        dir.deleteRecursively()
    }

    private fun openSession(): ActiveDeckSession {
        val file = deckDir.resolve("talk.deck.json")
        Files.writeString(file, CanonicalJson.print(loadFoundationTestDocument().copy(title = "talk v1")))
        val store = DeckDocumentStore()
        val sync = DeckFileSync(
            targetFile = file,
            recoveryRootDir = dir.resolve("recovery"),
            store = store,
            pollIntervalMs = 60_000L,
            specimenRegistry = AllDocumentDecks.foundation.specimens,
        )
        runBlocking { assertEquals(DeckLoadState.Loaded, sync.open()) }
        opened += sync
        return ActiveDeckSession(
            entry = DeckEntry(id = "talk", title = "talk", externalFilePath = file.toString()),
            source = DeckSource.File(file, assetsDir = null),
            store = store,
            fileSync = sync,
            loadToken = 0,
        )
    }

    @Test
    fun restartWritesUnsavedEditsAndCommittedDraftsBeforeTheExitRuns() {
        val session = openSession()
        val safeExit = StudioSafeExit(StudioDeckSessionHolder(session, closeSync = {}))
        session.store.edit { it.copy(title = "talk v2") }
        // What leaving the deck does with an open draft: it commits it to the store.
        safeExit.prepareToLeave = { session.store.edit { it.copy(title = "talk v3") } }

        var onDiskAtExit: String? = null
        runBlocking {
            safeExit.saveThenExit(this, restart = true) { onDiskAtExit = Files.readString(session.fileSync!!.targetFile) }
        }

        assertTrue(requireNotNull(onDiskAtExit).contains("talk v3"), "the exit runs only after the edits are on disk")
        assertFalse(session.store.isDirty)
        assertNull(safeExit.saveFailure)
    }

    @Test
    fun exitWritesTheSlidePositionThatIsStillWaitingToBeSaved() {
        val session = openSession()
        val saved = mutableListOf<DeckSessionPosition>()
        val navigation = DeckSessionNavigationController(loadSession = { StudioSessionState() }, savePosition = { saved += it })
        val safeExit = StudioSafeExit(StudioDeckSessionHolder(session, closeSync = {}), sessionNavigation = navigation)
        runBlocking {
            // The position waits for its debounce while the user quits.
            val job = launch { navigation.persist(flowOf(DeckSessionPosition("talk", "s2", 1)).onCompletion { awaitCancellation() }) }
            yield()
            assertEquals(emptyList(), saved)
            val savedAtExit = CompletableDeferred<List<DeckSessionPosition>>()
            safeExit.saveThenExit(this, restart = false) { savedAtExit.complete(saved.toList()) }
            assertEquals(listOf(DeckSessionPosition("talk", "s2", 1)), savedAtExit.await(), "saved before the exit runs")
            job.cancelAndJoin()
        }
        assertEquals(1, saved.size, "a flushed position is not written again")
    }

    @Test
    fun aFailingWriteKeepsTheAppOpenAndOffersAnExplicitRestartWithoutSaving() = runComposeUiTest {
        val session = openSession()
        val safeExit = StudioSafeExit(StudioDeckSessionHolder(session, closeSync = {}))
        session.store.edit { it.copy(title = "talk v2") }
        assertTrue(deckDir.toFile().setWritable(false), "the test needs a folder it cannot write to")

        var exits = 0
        runBlocking { safeExit.saveThenExit(this, restart = true) { exits++ } }

        assertEquals(0, exits, "a deck that was not saved must not exit")
        val reason = assertNotNull(safeExit.saveFailure)
        assertTrue(reason.startsWith("Studio could not save the deck file."), reason)
        assertTrue(safeExit.heldExitIsRestart)
        assertTrue(session.store.isDirty, "the unsaved edits stay in memory")

        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(900.dp, 300.dp)) { UnsavedDeckNotice(safeExit, reason, onSaveCopy = {}) }
            }
        }
        waitForIdle()
        onNodeWithText("The deck could not be saved, so Studio did not restart.").assertIsDisplayed()
        onNodeWithText(reason).assertIsDisplayed()
        onNodeWithText("Restart Without Saving").performClick()
        waitForIdle()
        assertEquals(1, exits, "only the explicit action exits without saving")
        assertNull(safeExit.saveFailure)
    }

    @Test
    fun aFailedSaveCanStillExitAfterSavingARecoveryCopy() {
        val session = openSession()
        val safeExit = StudioSafeExit(StudioDeckSessionHolder(session, closeSync = {}))
        session.store.edit { it.copy(title = "talk v2") }
        deckDir.toFile().setWritable(false)
        var exits = 0
        runBlocking { safeExit.saveThenExit(this, restart = false) { exits++ } }
        assertNotNull(safeExit.saveFailure)
        assertFalse(safeExit.heldExitIsRestart)

        runBlocking { safeExit.saveCopyThenExit(this) }

        assertEquals(1, exits)
        val copies = Files.walk(dir.resolve("recovery")).use { paths -> paths.filter { Files.isRegularFile(it) }.toList() }
        assertTrue(copies.any { Files.readString(it).contains("talk v2") }, "the recovery copy holds the unsaved edits")
    }

    @Test
    fun queuedReviewCommentWritesFinishBeforeTheExitRuns() {
        val session = openSession()
        val reviews = ReviewCommentStore(storyboardDir = dir.resolve(".storyboard"), workspaceRoot = dir)
        opened += reviews
        val safeExit = StudioSafeExit(StudioDeckSessionHolder(session, closeSync = {}))
        safeExit.reviewStore = reviews
        runBlocking {
            reviews.awaitReady()
            reviews.submitComment(comment("c1"), dispatchImmediate = false)
            reviews.submitComment(comment("c2"), dispatchImmediate = false)
        }
        reviews.deleteComment("c1") // Queued on the store's own I/O scope; nothing waits for it.

        var onDiskAtExit: String? = null
        runBlocking { safeExit.saveThenExit(this, restart = true) { onDiskAtExit = Files.readString(reviews.commentsFile) } }

        val saved = requireNotNull(onDiskAtExit)
        assertFalse(saved.contains("\"c1\""), "the queued delete is on disk before the exit")
        assertTrue(saved.contains("\"c2\""))
    }

    @Test
    fun anEditWhileTheExitWaitsForACommentIsSaved() {
        val session = openSession()
        val commentDisk = StalledDispatcher().apply { answers = true }
        val reviews = ReviewCommentStore(storyboardDir = dir.resolve(".storyboard"), workspaceRoot = dir, ioDispatcher = commentDisk)
        opened += reviews
        val safeExit = StudioSafeExit(StudioDeckSessionHolder(session, closeSync = {}), reviewFlushTimeoutMs = 30_000)
        safeExit.reviewStore = reviews
        val deckFile = session.fileSync!!.targetFile

        var onDiskAtExit: String? = null
        runBlocking {
            reviews.awaitReady()
            commentDisk.answers = false
            val send = launch(Dispatchers.Default) {
                reviews.submitComment(comment("c1"), dispatchImmediate = false, pngBytes = byteArrayOf(1))
            }
            withTimeout(10_000) { while (!commentDisk.isWaiting) delay(10) }
            session.store.edit { it.copy(title = "talk v2") }
            safeExit.saveThenExit(this, restart = true) { onDiskAtExit = Files.readString(deckFile) }
            withTimeout(10_000) { while (session.store.isDirty) delay(10) }
            assertNull(onDiskAtExit, "the exit waits for the comment")

            session.store.edit { it.copy(title = "talk v3") }
            commentDisk.answers = true
            commentDisk.runAll()
            send.join()
        }

        assertTrue(requireNotNull(onDiskAtExit).contains("talk v3"), "the exit runs only after the late edit is on disk")
        assertTrue(Files.readString(reviews.commentsFile).contains("\"c1\""))
        assertNull(safeExit.saveFailure)
    }

    @Test
    fun aSendThatIsStillRunningAtTheExitDoesNotLookSent() = sendIsMarkedAtTheExit(switchDeck = false)

    @Test
    fun aSendOfTheDeckThatWasOpenBeforeDoesNotLookSentAfterTheExit() = sendIsMarkedAtTheExit(switchDeck = true)

    private fun sendIsMarkedAtTheExit(switchDeck: Boolean) {
        val session = openSession()
        val started = dir.resolve("started")
        val agent = dir.resolve("fake-agent.sh")
        Files.writeString(agent, "#!/bin/sh\ntouch '$started'\nsleep 2\n")
        agent.toFile().setExecutable(true)
        val env = mapOf("CIACOLA_AGENTAPI_BIN" to agent.toString(), "CIACOLA_CONVERSATION_ID" to "conversation")
        val reviews = ReviewCommentStore(
            storyboardDir = dir.resolve(".storyboard"),
            workspaceRoot = dir,
            envProvider = { env[it] },
            systemPropertyProvider = { null },
        )
        opened += reviews
        val safeExit = StudioSafeExit(StudioDeckSessionHolder(session, closeSync = {}), reviewFlushTimeoutMs = 50)
        safeExit.reviewStore = reviews
        val nextDeck = ReviewCommentStore(storyboardDir = dir.resolve(".storyboard-next"), workspaceRoot = dir)
        opened += nextDeck

        var onDiskAtExit: String? = null
        runBlocking {
            nextDeck.awaitReady()
            val send = launch(Dispatchers.Default) { reviews.submitComment(comment("c1"), dispatchImmediate = true) }
            withTimeout(10_000) { while (!Files.exists(started)) delay(10) }
            if (switchDeck) {
                safeExit.reviewStore = nextDeck
                reviews.close()
            }
            safeExit.saveThenExit(this, restart = true) { onDiskAtExit = Files.readString(reviews.commentsFile) }
            send.join()
        }

        assertTrue(requireNotNull(onDiskAtExit).contains("\"failed\""), onDiskAtExit)
    }

    private fun comment(id: String) = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        sceneTitle = "Slide 1",
        sceneHeader = "Slide 1",
        themePreset = "StageDark",
        stageX = 120f,
        stageY = 140f,
        target = ReviewTargetHit(kind = "Text", label = "Title", textSnippet = "Title"),
        note = "Note",
        status = ReviewCommentStatus.Queued,
        createdAt = "2026-11-30T00:00:00Z",
    )
}

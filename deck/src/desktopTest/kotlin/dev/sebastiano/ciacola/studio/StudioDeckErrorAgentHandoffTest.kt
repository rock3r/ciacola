package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.inspector.sync.DeckErrorHandoffResult
import dev.sebastiano.ciacola.review.ReviewAgentHeartbeat
import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewStoreLeakRule
import dev.sebastiano.ciacola.review.agentHeartbeatFile
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** The invalid-deck Details popup hands its report to a listening agent, or to the clipboard. */
@OptIn(ExperimentalPathApi::class)
class StudioDeckErrorAgentHandoffTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val now: Instant = Instant.parse("2026-12-04T10:00:00Z")

    private val document = DeckDocument(
        id = "error-handoff",
        title = "Error hand-off",
        slides = listOf(
            SlideSpec(id = "intro", title = "Intro"),
            SlideSpec(id = "hidden", title = "Hidden", skipped = true),
            SlideSpec(id = "chips", title = "Chips"),
        ),
    )

    private fun withStore(block: suspend (ReviewCommentStore, Path) -> Unit) {
        val root = Files.createTempDirectory("deck-error-handoff-")
        val store = reviewStores.track(ReviewCommentStore(
            storyboardDir = root.resolve(".storyboard").also(Files::createDirectories),
            workspaceRoot = root,
            defaultDeckId = "error-handoff",
            defaultDeckFilePath = root.resolve("error-handoff.deck.json").toString(),
            envProvider = { null },
            systemPropertyProvider = { null },
        ))
        try {
            runBlocking { block(store, root) }
        } finally {
            reviewStores.closeAll()
            root.deleteRecursively()
        }
    }

    @Test
    fun aListeningAgentGetsTheReportAsAReviewRequestOnTheErrorSlide() = withStore { store, _ ->
        val copied = mutableListOf<String>()
        val handoff = ReviewQueueDeckErrorAgentHandoff(
            store = store,
            documentProvider = { document },
            copyText = { copied += it; true },
            clock = { now },
        )
        assertFalse(handoff.isAgentConnected, "no heartbeat yet")

        ReviewAgentHeartbeat.write(store.agentHeartbeatFile, now.minusSeconds(5), listening = true)
        handoff.refreshPresence()
        assertTrue(handoff.isAgentConnected)

        val result = handoff.send("Fix the deck file.", slideId = "chips")

        assertEquals(DeckErrorHandoffResult.SentToAgent, result)
        assertTrue(copied.isEmpty(), "nothing goes to the clipboard when the agent has it")
        val request = store.comments.single()
        assertEquals("Fix the deck file.", request.note)
        assertEquals(ReviewCommentStatus.Queued, request.status)
        assertEquals("chips", request.slideId)
        // Skipped slides are not scenes, so "chips" is the second scene of two.
        assertEquals(1, request.sceneIndex)
        assertEquals(2, request.sceneCount)
        assertEquals("Chips", request.sceneHeader, "a slide number in it would be wrong after slides move")
        assertEquals("Whole slide", request.target.label)
        assertEquals("error-handoff", request.deckId)
        assertTrue(Files.readString(store.commentsFile).contains("Fix the deck file."), "the agent reads it from disk")
    }

    @Test
    fun anErrorOutsideAnyKnownSlideTargetsTheWholeDeck() = withStore { store, _ ->
        val handoff = ReviewQueueDeckErrorAgentHandoff(store, documentProvider = { document }, clock = { now })
        val request = handoff.deckErrorReviewComment("Broken JSON.", slideId = null)
        assertEquals("Whole deck", request.target.label)
        assertEquals(null, request.slideId)
        assertEquals(0, request.sceneIndex)
    }

    @Test
    fun theRequestNamesTheStageOfTheDeck() = withStore { store, _ ->
        val small = document.copy(stage = StageSize(width = 1280, height = 720))
        val handoff = ReviewQueueDeckErrorAgentHandoff(store, documentProvider = { small }, clock = { now })
        val message = store.formatAgentMessage(listOf(handoff.deckErrorReviewComment("Broken JSON.", slideId = "chips")))
        assertTrue("Stage position (1280x720): (640, 360)" in message, message)
    }

    @Test
    fun withoutAListeningAgentTheReportGoesToTheClipboard() = withStore { store, _ ->
        val copied = mutableListOf<String>()
        val handoff = ReviewQueueDeckErrorAgentHandoff(
            store = store,
            documentProvider = { document },
            copyText = { copied += it; true },
            clock = { now },
        )
        // A beat older than the freshness window means the waiter is gone.
        ReviewAgentHeartbeat.write(store.agentHeartbeatFile, now.minusSeconds(120), listening = true)
        handoff.refreshPresence()
        assertFalse(handoff.isAgentConnected)

        val result = handoff.send("Fix the deck file.", slideId = "chips")

        assertEquals(DeckErrorHandoffResult.Copied, result)
        assertEquals(listOf("Fix the deck file."), copied)
        assertTrue(store.comments.isEmpty(), "no request is queued")
    }
}

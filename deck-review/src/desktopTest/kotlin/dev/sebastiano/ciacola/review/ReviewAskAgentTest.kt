package dev.sebastiano.ciacola.review

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** "Ask Agent…" opens the existing comment composer aimed at an element, from any mode. */
class ReviewAskAgentTest {

    private fun coordinator() = ReviewStageCoordinator().apply {
        stageFormatSize = IntSize(1920, 1080)
        semanticsHitsSource = { emptyList() }
        fallbackNodeBoundsResolver = { id -> if (id == "s1:title") Rect(100f, 100f, 500f, 200f) else null }
    }

    @Test
    fun opensTheComposerAimedAtTheElement() {
        val coordinator = coordinator()
        runBlocking { assertTrue(coordinator.openComposerForElement(this, "s1:title")) }

        val pending = assertNotNull(coordinator.pendingSelection)
        assertEquals("s1:title", pending.target.nodeId)
        assertEquals(300f, pending.stageX)
        assertEquals(150f, pending.stageY)
    }

    @Test
    fun aHiddenElementKeepsItsIdAndPinsAtTheSlideCentre() {
        // A hidden or fully transparent element has no bounds; another element covers the slide.
        val coordinator = coordinator().apply {
            semanticsHitsSource = {
                listOf(
                    ReviewTargetHit(
                        kind = "Text",
                        label = "Other",
                        bounds = StageRectDto.fromRect(Rect(0f, 0f, 1920f, 1080f)),
                        nodeId = "s1:other",
                    ),
                )
            }
        }
        runBlocking { assertTrue(coordinator.openComposerForElement(this, "s1:hidden")) }

        val pending = assertNotNull(coordinator.pendingSelection)
        assertEquals("s1:hidden", pending.target.nodeId, "the request targets the element asked about")
        assertEquals(960f, pending.stageX)
        assertEquals(540f, pending.stageY)
    }

    @Test
    fun askingWithNoElementTargetsTheWholeSlide() {
        // A populated slide: an element covers the point the popup is placed at.
        val coordinator = coordinator().apply {
            semanticsHitsSource = {
                listOf(
                    ReviewTargetHit(
                        kind = "Text",
                        label = "Other",
                        bounds = StageRectDto.fromRect(Rect(0f, 0f, 1920f, 1080f)),
                        nodeId = "s1:other",
                    ),
                )
            }
        }
        runBlocking { assertTrue(coordinator.openComposerForElement(this, null)) }

        val pending = assertNotNull(coordinator.pendingSelection)
        assertNull(pending.target.nodeId, "the request targets the slide, not the element under the popup")
        assertEquals("Stage", pending.target.kind)
        assertNull(pending.target.bounds)
        assertNull(pending.selectionBounds)
    }

    @Test
    fun anOpenPinPopupGivesWayButAnOpenComposerKeepsItsDraft() {
        val coordinator = coordinator()
        coordinator.selectedPinCommentId = "rc-1"
        runBlocking { assertTrue(coordinator.openComposerForElement(this, "s1:title")) }
        assertEquals(null, coordinator.selectedPinCommentId)

        val open = coordinator.pendingSelection
        runBlocking { assertFalse(coordinator.openComposerForElement(this, null)) }
        assertTrue(open === coordinator.pendingSelection, "the composer already open is left alone")
    }

    @Test
    fun presentingNeverOpensIt() {
        val coordinator = coordinator().apply { isAudiencePresentingProvider = { true } }
        runBlocking { assertFalse(coordinator.openComposerForElement(this, "s1:title")) }
        assertEquals(null, coordinator.pendingSelection)
    }

    @Test
    fun itOpensWhileATextFieldHasTheKeyboard() {
        val coordinator = coordinator().apply { isExternalTextInputActiveProvider = { true } }
        runBlocking { assertTrue(coordinator.openComposerForElement(this, "s1:title")) }
        assertEquals("s1:title", assertNotNull(coordinator.pendingSelection).target.nodeId)
    }

    /** A guard: the pin key is a bare letter, so it must stay with the field. */
    @Test
    fun thePinKeyStillWaitsWhileATextFieldHasTheKeyboard() {
        val coordinator = coordinator().apply {
            isExternalTextInputActiveProvider = { true }
            preferredTargetNodeId = "s1:title"
        }
        runBlocking { assertFalse(coordinator.pinCommentAtCurrentTarget(this)) }
        assertNull(coordinator.pendingSelection)
    }

    @Test
    fun theStoreReadsTheAgentStatusFromTheHeartbeat() {
        val dir = Files.createTempDirectory("review-agent-status")
        val store = ReviewCommentStore(storyboardDir = dir, workspaceRoot = dir, useWatchService = false)
        try {
            val now = Instant.parse("2026-12-04T10:00:00Z")
            assertEquals(ReviewAgentStatus.NotSeen, store.readAgentStatus(now), "missing heartbeat")

            ReviewAgentHeartbeat.write(store.agentHeartbeatFile, now.minusSeconds(5), listening = true)
            assertEquals(ReviewAgentStatus.Listening(now.minusSeconds(5)), store.readAgentStatus(now), "fresh heartbeat")

            assertEquals(
                ReviewAgentStatus.Away(now.minusSeconds(5)),
                store.readAgentStatus(now.plus(Duration.ofMinutes(5))),
                "stale heartbeat",
            )
        } finally {
            store.close()
        }
    }

    @Test
    fun onlyClaimsOnOpenRequestsCountAsWork() {
        fun comment(id: String, status: ReviewCommentStatus) = SlideReviewComment(
            id = id,
            sceneIndex = 0,
            frameIndex = 0,
            sceneCount = 1,
            frameCount = 1,
            sceneTitle = "",
            stageX = 0f,
            stageY = 0f,
            target = ReviewTargetHit(kind = "Text", label = "x"),
            note = "n",
            status = status,
            createdAt = "2026-12-04T10:00:00Z",
        )
        val claims = listOf(ReviewClaim("open"), ReviewClaim("pushed"), ReviewClaim("done"), ReviewClaim("gone"))
        val comments = listOf(
            comment("open", ReviewCommentStatus.Queued),
            comment("pushed", ReviewCommentStatus.Applying),
            comment("done", ReviewCommentStatus.Applied),
        )
        assertEquals(listOf("open", "pushed"), activeAgentClaims(claims, comments).map { it.id })
    }

    @Test
    fun theSetupPromptNamesTheDeckAndTheWaitCommand() {
        val dir = Files.createTempDirectory("review-agent-prompt")
        val copied = mutableListOf<String>()
        val store = ReviewCommentStore(
            storyboardDir = dir,
            workspaceRoot = dir,
            defaultDeckId = "my talk",
            clipboardWriter = { copied += it },
            useWatchService = false,
        )
        try {
            store.copyAgentSetupPrompt()
            val prompt = copied.single()
            assertTrue("In `${dir.toAbsolutePath()}`, run `scripts/ciacola-cli review-wait --deck='my talk' --timeout=30m`." in prompt, prompt)
            assertTrue("`scripts/ciacola-cli review-resolve <commentId> --deck='my talk' --resolution=" in prompt, prompt)
        } finally {
            store.close()
        }
    }
}

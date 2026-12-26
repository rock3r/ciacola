package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.ui.DesktopClipboard
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.inspector.lint.lintSlideTitle
import dev.sebastiano.ciacola.inspector.sync.DeckErrorAgentHandoff
import dev.sebastiano.ciacola.inspector.sync.DeckErrorHandoffResult
import dev.sebastiano.ciacola.inspector.sync.copyDeckErrorReport
import dev.sebastiano.ciacola.review.ReviewAgentStatus
import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.review.generateReviewCommentId
import dev.sebastiano.ciacola.review.readAgentStatus
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Studio's [DeckErrorAgentHandoff]: while a coding agent is listening for this deck's review
 * requests, "Send to Agent" queues the error report as a review request, which the agent picks
 * up with `:deck:reviewWait` like any other request. Otherwise the report goes to the clipboard.
 *
 * The request targets the slide the error is on when the last valid document has it, and the
 * whole deck otherwise. Sending never opens the comment composer.
 */
@Stable
class ReviewQueueDeckErrorAgentHandoff(
    private val store: ReviewCommentStore,
    private val documentProvider: () -> DeckDocument?,
    private val copyText: (String) -> Boolean = DesktopClipboard::copyText,
    private val clock: () -> Instant = Instant::now,
    private val refreshMillis: Long = 5_000L,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DeckErrorAgentHandoff {

    /** The agent's status as last read from the heartbeat and the claims. */
    var agentStatus: ReviewAgentStatus by mutableStateOf(ReviewAgentStatus.NotSeen)
        private set

    /**
     * True while an agent is waiting for requests or working on one. A working agent picks the
     * queued report up on its next `reviewWait`; an agent that is away would not.
     */
    override val isAgentConnected: Boolean
        get() = agentStatus.let { it is ReviewAgentStatus.Listening || it is ReviewAgentStatus.Working }

    /** Re-reads the agent's presence from disk. */
    suspend fun refreshPresence() {
        val now = clock()
        val status = withContext(ioDispatcher) { runCatching { store.readAgentStatus(now) }.getOrNull() }
        if (status != null) agentStatus = status
    }

    @Composable
    override fun TrackPresence() {
        // Polled like the App Bar dot: "listening" expires with the clock, with no file changing.
        LaunchedEffect(this, refreshMillis) {
            while (true) {
                refreshPresence()
                delay(refreshMillis)
            }
        }
    }

    override suspend fun send(errorReport: String, slideId: String?): DeckErrorHandoffResult {
        if (!isAgentConnected) return copyDeckErrorReport(errorReport, copyText)
        val queued = try {
            store.submitComment(deckErrorReviewComment(errorReport, slideId), dispatchImmediate = false)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        // A busy queue or a failed write leaves the report on the clipboard, so it is not lost.
        return if (queued != null) DeckErrorHandoffResult.SentToAgent else copyDeckErrorReport(errorReport, copyText)
    }

    /** A review request carrying [errorReport], aimed at [slideId] or at the whole deck. */
    internal fun deckErrorReviewComment(errorReport: String, slideId: String?): SlideReviewComment {
        val document = documentProvider()
        val nonSkipped = document?.slides?.filterNot { it.skipped }.orEmpty()
        val sceneIndex = slideId?.let { id -> nonSkipped.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
        val slide = sceneIndex?.let(nonSkipped::get)
        val sceneCount = nonSkipped.size.coerceAtLeast(1)
        val frameCount = slide?.beats?.size?.coerceAtLeast(1) ?: 1
        val title = slide?.let(::lintSlideTitle).orEmpty()
        return SlideReviewComment(
            id = generateReviewCommentId(),
            sceneIndex = sceneIndex ?: 0,
            frameIndex = 0,
            sceneCount = sceneCount,
            frameCount = frameCount,
            sceneTitle = title,
            sceneHeader = if (slide != null) {
                formatStudioBreadcrumb(sceneIndex, sceneCount, title, beatIndex = 0, beatCount = frameCount)
            } else {
                ""
            },
            stageX = (document?.stage?.width ?: 0) / 2f,
            stageY = (document?.stage?.height ?: 0) / 2f,
            target = ReviewTargetHit(kind = "Stage", label = if (slide != null) "Whole slide" else "Whole deck"),
            note = errorReport,
            status = ReviewCommentStatus.Queued,
            createdAt = clock().toString(),
            deckId = store.defaultDeckId,
            deckFilePath = store.defaultDeckFilePath,
            slideId = slide?.id,
            stageWidth = document?.stage?.width,
            stageHeight = document?.stage?.height,
        )
    }
}

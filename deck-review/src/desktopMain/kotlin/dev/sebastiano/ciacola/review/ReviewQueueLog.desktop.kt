package dev.sebastiano.ciacola.review

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import java.util.Collections
import java.util.WeakHashMap

/**
 * App-log lines for the review queue and the agent hand-off: one line per request event or agent
 * status change. Only request ids, slide ids, statuses and counts are logged, never the note, the
 * resolution, or an agent's error output, which can quote the note.
 */
internal object ReviewQueueLog {
    private val log = CiacolaLoggers.Review

    /** The last agent status kind logged per store, so a poll that changes nothing logs nothing. */
    private val lastAgentStatus: MutableMap<ReviewCommentStore, String> =
        Collections.synchronizedMap(WeakHashMap())

    fun requestSaved(comment: SlideReviewComment, sendNow: Boolean) {
        log.info(
            "Review request {} saved for deck {}, slide {} ({})",
            comment.id,
            comment.deckId ?: "unknown",
            comment.slideId ?: "#${comment.sceneIndex + 1}",
            if (sendNow) "sending to the agent now" else "queued for an agent",
        )
    }

    fun sending(ids: List<String>) {
        log.info("Sending {} review requests to the agent conversation: {}", ids.size, ids)
    }

    fun sendSkippedNoConversation(ids: List<String>) {
        log.info("Review requests {} stay queued: no agent conversation is configured", ids)
    }

    fun sent(ids: List<String>, durationMs: Long) {
        log.info("Sent review requests {} to the agent conversation in {} ms", ids, durationMs)
    }

    /** [cause] is summarised to the text before its first colon, which leaves out agent output. */
    fun sendFailed(ids: List<String>, durationMs: Long, cause: Throwable?, noAgentInstalled: Boolean) {
        val reason = cause?.message?.substringBefore(':')?.take(120) ?: cause?.let { it::class.simpleName }
        if (noAgentInstalled) {
            log.info("Review requests {} stay queued: no agent command is installed ({} ms)", ids, durationMs)
        } else {
            log.warn(
                "Sending review requests {} failed after {} ms: {} ({})",
                ids,
                durationMs,
                reason ?: "unknown error",
                cause?.let { it::class.qualifiedName } ?: "no exception",
            )
        }
    }

    fun claimReleased(commentId: String) {
        log.info("Review request {} handed back to the queue by the author", commentId)
    }

    /** A queue action changed nothing. Only the type of [cause] is logged: its text can name files. */
    fun queueActionFailed(cause: Throwable) {
        log.warn("A review action could not use the review files ({})", cause::class.qualifiedName)
    }

    /** The queue was saved, but the claims file was not, so an agent still seems to hold [ids]. */
    fun claimsNotReleased(ids: Collection<String>, cause: Throwable) {
        log.warn("Could not release the claims on review requests {} ({})", ids, cause::class.qualifiedName)
    }

    /** Logs requests that changed status on disk, for example after an agent resolved them. */
    fun queueChanged(before: List<SlideReviewComment>, after: List<SlideReviewComment>) {
        if (before.isEmpty()) {
            if (after.isNotEmpty()) log.info("Review queue loaded: {}", countsByStatus(after))
            return
        }
        val previous = before.associateBy { it.id }
        for (comment in after) {
            val old = previous[comment.id] ?: continue
            if (old.status == comment.status) continue
            val line = "Review request {} for slide {} changed from {} to {}"
            val slide = comment.slideId ?: "#${comment.sceneIndex + 1}"
            if (comment.status == ReviewCommentStatus.Failed) {
                log.warn(line, comment.id, slide, old.status, comment.status)
            } else {
                log.info(line, comment.id, slide, old.status, comment.status)
            }
        }
        val afterIds = after.map { it.id }.toSet()
        val added = after.count { it.id !in previous }
        val removed = before.count { it.id !in afterIds }
        if (added > 0 || removed > 0) {
            log.info("Review queue now has {} ({} added, {} removed)", countsByStatus(after), added, removed)
        }
    }

    /** Logs requests an agent took or let go of, as seen in the claims file. */
    fun claimsChanged(before: Collection<String>, after: Collection<String>) {
        val taken = after.toSet() - before.toSet()
        val dropped = before.toSet() - after.toSet()
        if (taken.isNotEmpty()) log.info("Agent claimed review requests {}", taken.sorted())
        if (dropped.isNotEmpty()) log.info("Claims released on review requests {}", dropped.sorted())
    }

    fun agentStatus(store: ReviewCommentStore, status: ReviewAgentStatus) {
        val kind = when (status) {
            ReviewAgentStatus.NotSeen -> "NotSeen"
            is ReviewAgentStatus.Listening -> "Listening"
            is ReviewAgentStatus.Working -> "Working"
            is ReviewAgentStatus.Away -> "Away"
        }
        val previous = lastAgentStatus.put(store, kind)
        if (previous == kind) return
        val detail = when (status) {
            ReviewAgentStatus.NotSeen -> "no heartbeat or claim"
            is ReviewAgentStatus.Listening -> "last seen ${status.lastSeen}"
            is ReviewAgentStatus.Working -> "${status.requestCount} requests, since ${status.since ?: "unknown"}"
            is ReviewAgentStatus.Away -> "last seen ${status.lastSeen}, holding ${status.heldCount} requests"
        }
        log.info("Agent status changed from {} to {} ({})", previous ?: "unknown", kind, detail)
    }

    private fun countsByStatus(comments: List<SlideReviewComment>): String =
        ReviewCommentStatus.entries.joinToString(", ") { status ->
            "${comments.count { it.status == status }} ${status.name.lowercase()}"
        }
}

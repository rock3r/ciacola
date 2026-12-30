package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.review.ClearAppliedOutcome
import dev.sebastiano.ciacola.review.ReviewAgentHeartbeat
import dev.sebastiano.ciacola.review.ReviewClaims
import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewQueueFile
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.review.allNodeIds
import dev.sebastiano.ciacola.review.isMultiElement
import java.nio.file.Path
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Agent-facing half of the deck review loop.
 *
 * The deck pushes nothing: an agent runs `--review-wait` and blocks until the author queues a
 * comment, so the notes surface in whichever conversation made the call. That inversion is the
 * whole point — a session cannot be pushed into from outside, but it can wait.
 *
 * `--review-resolve` closes the loop from the other end. Writing `review-comments.json` while the
 * deck is running is safe: `ReviewWindow` polls `ReviewCommentStore.reloadFromDisk()` every 250 ms,
 * which reloads on an mtime or size change, so a resolved comment turns green in the open deck
 * without anyone clicking anything. Writes still go through a temporary file and an atomic move, so
 * that poll can never observe a half-written queue.
 *
 * What an agent has *taken* is a different question from what the author has *resolved*. Taking
 * lives in a sidecar beside the queue, which both halves read: the deck shows a taken comment as
 * being with an agent and will not push it again, so neither half dispatches what the other holds.
 */
internal object DeckReviewCli {

    const val EXIT_OK = 0
    const val EXIT_TIMEOUT = 3
    const val EXIT_NOT_FOUND = 4
    const val EXIT_UNREADABLE = 5
    const val EXIT_IO = 6

    const val COMMENTS_FILE_NAME = "review-comments.json"
    const val TAKEN_FILE_NAME = ReviewClaims.FILE_NAME
    const val HEARTBEAT_FILE_NAME = ReviewAgentHeartbeat.FILE_NAME

    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    /**
     * Reads the deck's queued comments.
     *
     * No file at all is an empty queue: an agent may legitimately start waiting before the author
     * has written anything. A file that exists and will not parse is an error, not an empty queue
     * — collapsing the two turns a corrupt file into a wait that never returns, an export that
     * prints `[]`, and a resolve that blames the agent for an id the file still contains.
     */
    fun readComments(commentsFile: Path): List<SlideReviewComment> {
        val text = ReviewQueueFile.readTextOrNull(commentsFile) ?: return emptyList()
        // A zero-byte file is a truncated write, not an empty queue: an empty queue is "[]".
        // Reading it as "no comments" is how a half-finished write becomes a silent data loss.
        if (text.isBlank()) throw ReviewQueueFile.Unreadable(commentsFile, null)
        return try {
            lenientJson.decodeFromString<List<SlideReviewComment>>(text)
        } catch (e: SerializationException) {
            throw ReviewQueueFile.Unreadable(commentsFile, e)
        }
    }

    /**
     * This agent's claims, in the format [ReviewClaims] defines.
     *
     * The deck reads the same file, so the format cannot live here: both halves dispatch, and a
     * claim only prevents double delivery if both of them understand it.
     */
    fun readTaken(takenFile: Path, warn: (String) -> Unit = System.err::println): Set<String> =
        ReviewClaims.readIds(takenFile, warn)

    /** Records [ids] as claimed, stamped now, keeping any claims already held. */
    fun claim(takenFile: Path, ids: Collection<String>, now: Instant = Instant.now()) {
        val existing = ReviewClaims.read(takenFile) {}
        ReviewClaims.write(takenFile, ReviewClaims.claiming(existing, ids, now))
    }

    fun release(takenFile: Path, ids: Collection<String>) {
        val existing = ReviewClaims.read(takenFile) {}
        ReviewClaims.write(takenFile, ReviewClaims.releasing(existing, ids))
    }

    /**
     * Comments the author is still waiting on that this agent has not taken yet, in file order.
     *
     * [ReviewCommentStatus.Failed] counts as pending: it means a live push could not be delivered,
     * not that the author changed their mind, and the note is still open in the UI with a Retry
     * Send button. Leaving those out strands a comment whenever Send is pressed without a backend
     * that can reach anyone — which is the normal case for an agent that only polls.
     *
     * [ReviewCommentStatus.Applying] is excluded because another agent already has it, and
     * [ReviewCommentStatus.Applied] is done. Taken IDs are recorded, so a failed comment is handed
     * over once rather than on every call.
     */
    fun pendingComments(
        comments: List<SlideReviewComment>,
        taken: Set<String>,
    ): List<SlideReviewComment> =
        comments.filter { isPendingStatus(it.status) && it.id !in taken }

    /**
     * Flattens a value onto one line.
     *
     * [formatComments] joins with newlines and the output is parsed a line at a time, so a note
     * written across two lines would otherwise arrive as two comments, the second of them
     * nonsense.
     */
    private fun singleLine(value: String): String =
        value.replace(Regex("\\R+"), " ").trim()

    /**
     * One line per comment, enough for an agent to act without opening the file. Steps count from 0,
     * as in the deck file and in the `--beat` and `--beats` flags.
     */
    fun formatComment(comment: SlideReviewComment): String {
        val slide = comment.slideId?.takeIf { it.isNotBlank() }
            ?: comment.sceneTitle.takeIf { it.isNotBlank() }
            ?: "?"
        val node = comment.nodeId?.takeIf { it.isNotBlank() }
        val target = comment.target.textSnippet.takeIf { it.isNotBlank() }
        return buildString {
            append(comment.id)
            append(" | slide=").append(slide)
            append(" beatIndex=").append(comment.frameIndex)
            if (node != null) append(" node=").append(node)
            // A comment about several selected elements names all of them, primary first.
            val nodes = comment.allNodeIds
            if (comment.isMultiElement && nodes.size > 1) append(" nodes=").append(nodes.joinToString(","))
            if (target != null) append(" | target=").append(singleLine(target.take(80)))
            comment.animation?.let { animation ->
                append(" | animation=").append(animation.deckPath)
                append(" startsOnBeatIndex=").append(animation.beat)
                if (animation.summary.isNotBlank()) append(" (").append(singleLine(animation.summary)).append(")")
            }
            append(" | note=").append(singleLine(comment.note))
            comment.screenshotPath?.takeIf { it.isNotBlank() }?.let { append(" | capture=").append(it) }
        }
    }

    fun formatComments(comments: List<SlideReviewComment>): String =
        comments.joinToString("\n") { formatComment(it) }

    fun encodeComments(comments: List<SlideReviewComment>): String =
        prettyJson.encodeToString(comments)

    /**
     * Blocks until at least one untaken queued comment exists, prints them and records them taken.
     *
     * Returns [EXIT_TIMEOUT] when the deadline passes with nothing queued, so a caller can simply
     * run it again — the same contract `cav review wait` uses.
     *
     * While it polls it keeps [heartbeatFile] fresh (see [ReviewAgentHeartbeat]), so the deck can
     * tell the author an agent is listening, and marks it not listening when it returns.
     *
     * [nowMillis] and [sleep] are injected so tests drive the clock instead of waiting.
     */
    fun runWait(
        commentsFile: Path,
        takenFile: Path,
        timeoutMillis: Long,
        pollMillis: Long = 1_000L,
        out: (String) -> Unit = ::println,
        // PrintStream swallows a broken pipe and only records it, so a batch can look delivered
        // when the consumer has gone. Asked separately, after the write.
        outputFailed: () -> Boolean = { System.out.checkError() },
        nowMillis: () -> Long = System::currentTimeMillis,
        sleep: (Long) -> Unit = { Thread.sleep(it) },
        heartbeatFile: Path? = null,
        heartbeatIntervalMillis: Long = ReviewAgentHeartbeat.WRITE_INTERVAL.toMillis(),
    ): Int {
        var lastBeatMillis: Long? = null
        fun beat(listening: Boolean, idle: Boolean = false) {
            if (heartbeatFile == null) return
            val now = nowMillis()
            ReviewAgentHeartbeat.write(heartbeatFile, Instant.ofEpochMilli(now), listening, idle)
            lastBeatMillis = now
        }
        var exit: Int? = null
        try {
            exit = waitLoop(commentsFile, takenFile, timeoutMillis, pollMillis, out, outputFailed, nowMillis, sleep) {
                val last = lastBeatMillis
                if (last == null || nowMillis() - last >= heartbeatIntervalMillis) beat(listening = true)
            }
            return exit
        } finally {
            // However the wait ends (a batch, a timeout, a broken pipe or an error), this agent
            // is no longer waiting. Saying so at once beats letting the deck find out from a stale
            // beat 45 seconds later. Without a batch it has no new work either.
            beat(listening = false, idle = exit != EXIT_OK)
        }
    }

    private fun waitLoop(
        commentsFile: Path,
        takenFile: Path,
        timeoutMillis: Long,
        pollMillis: Long,
        out: (String) -> Unit,
        outputFailed: () -> Boolean,
        nowMillis: () -> Long,
        sleep: (Long) -> Unit,
        onPoll: () -> Unit,
    ): Int {
        val dir = commentsFile.toAbsolutePath().parent
        // Capped: a sum that overflows lands in the past, and the loop would then never look again.
        val start = nowMillis()
        val deadline = start + minOf(timeoutMillis, Long.MAX_VALUE - start)
        var first = true
        while (true) {
            onPoll()
            // Reading the claims, choosing what is pending and recording the claim is one
            // transaction: two waiters that interleave here both hand the author's note to their
            // own conversation, and the author gets two agents editing the same slide.
            if (first || nowMillis() < deadline) {
                val claimed = ReviewQueueFile.withLock(dir) {
                    // Re-check inside the lock: acquiring it can itself take a while, and a
                    // waiter past its deadline must not take work it is about to abandon.
                    if (!first && nowMillis() >= deadline) {
                        null
                    } else {
                        val taken = readTaken(takenFile)
                        val all = readComments(commentsFile)
                        val pending = pendingComments(all, taken)
                        if (pending.isEmpty()) {
                            null
                        } else {
                            claim(takenFile, pending.map { it.id })
                            requeueClaimedFailures(commentsFile, all, pending)
                        }
                    }
                }
                if (claimed != null) {
                    // Printing happens outside the lock, deliberately. stdout is a pipe this
                    // process does not control; writing to one nobody is draining blocks, and the
                    // deck takes this same lock on its UI thread to queue or delete a comment. A
                    // slow consumer would freeze the author's running deck.
                    out(formatComments(claimed))
                    if (outputFailed()) {
                        // The consumer never got the batch, so the claim is a lie. Hand it back,
                        // or these comments are skipped by every later wait and nobody is told.
                        ReviewQueueFile.withLock(dir) {
                            release(takenFile, claimed.map { it.id })
                        }
                        return EXIT_IO
                    }
                    return EXIT_OK
                }
            }
            first = false
            val remaining = deadline - nowMillis()
            if (remaining <= 0) return EXIT_TIMEOUT
            // Never sleep past the deadline: --timeout=100ms must not block for a whole poll.
            sleep(minOf(pollMillis, remaining))
        }
    }

    /**
     * Clears a stale push failure off the comments this wait just claimed.
     *
     * A [ReviewCommentStatus.Failed] comment is handed over deliberately: it means a live push
     * could not be delivered, not that the author changed their mind. But leaving the status
     * behind means the deck shows a comment an agent is actively working on as needing the
     * author's attention, with a Release button inviting them to hand it to a second agent.
     * Reset inside the claiming transaction, `Failed` and claimed can only mean one thing: the
     * agent tried and said it could not.
     *
     * Returns the comments as the caller should report them.
     */
    private fun requeueClaimedFailures(
        commentsFile: Path,
        all: List<SlideReviewComment>,
        claimed: List<SlideReviewComment>,
    ): List<SlideReviewComment> {
        val failedIds = claimed.filter { it.status == ReviewCommentStatus.Failed }.map { it.id }.toSet()
        if (failedIds.isEmpty()) return claimed
        fun requeue(comment: SlideReviewComment) =
            comment.copy(status = ReviewCommentStatus.Queued, deliveryError = null)
        val updated = all.map { if (it.id in failedIds) requeue(it) else it }
        ReviewQueueFile.writeAtomically(commentsFile, encodeComments(updated) + "\n")
        return claimed.map { if (it.id in failedIds) requeue(it) else it }
    }

    /**
     * Writes a verdict back onto one comment, so the pin closes in the open deck.
     *
     * Returns [EXIT_NOT_FOUND] when no comment carries [commentId], rather than silently writing
     * the file back unchanged — an agent resolving an ID that does not exist has misread something
     * and should hear about it.
     */
    fun runResolve(
        commentsFile: Path,
        commentId: String,
        resolution: String,
        status: ReviewCommentStatus = ReviewCommentStatus.Applied,
        takenFile: Path? = null,
        out: (String) -> Unit = ::println,
        heartbeatFile: Path? = null,
        now: () -> Instant = Instant::now,
    ): Int {
        val dir = commentsFile.toAbsolutePath().parent
        // Read and replace under the lock. Outside it, a comment the author queues between the
        // read and the write is erased by this stale copy, and nothing anywhere reports it.
        val found = ReviewQueueFile.withLock(dir) {
            val comments = readComments(commentsFile)
            if (comments.none { it.id == commentId }) {
                false
            } else {
                val updated = comments.map { comment ->
                    if (comment.id != commentId) {
                        comment
                    } else {
                        comment.copy(
                            status = status,
                            resolution = resolution,
                            // The old failure is no longer the comment's state; leaving it behind
                            // would keep showing the author a stale error next to a resolved pin,
                            // or next to one an agent has just put back in the queue. Only a
                            // fresh failure keeps its own message.
                            deliveryError = if (status == ReviewCommentStatus.Failed) {
                                comment.deliveryError
                            } else {
                                null
                            },
                        )
                    }
                }
                // Hand the claim back before the status, not after. Killed between the two
                // writes, this order leaves a resolved comment unclaimed, so an agent sees it
                // again; the other order leaves it queued and claimed, which is stranded for ever.
                //
                // Requeued or resolved, the comment is no longer with this agent: holding the
                // claim past an Applied verdict leaves the deck's HUD counting it as in progress
                // for ever.
                //
                // Failure is the other way round, and takes a claim rather than releasing one.
                // Only a wait records claims, so an agent that got the comment from Send or from
                // a copied prompt has none, and the status alone would read as a push that never
                // arrived: Retry Send and the next wait would both hand it straight back out.
                // Claiming says who holds it, which is what tells "the agent could not do this"
                // apart from "this never reached anybody". An existing claim keeps its original
                // time.
                if (takenFile != null) {
                    if (status == ReviewCommentStatus.Failed) {
                        claim(takenFile, listOf(commentId))
                    } else {
                        release(takenFile, listOf(commentId))
                    }
                }
                ReviewQueueFile.writeAtomically(commentsFile, encodeComments(updated) + "\n")
                true
            }
        }
        if (!found) {
            out("No review comment with id '$commentId' in ${commentsFile.toAbsolutePath()}")
            return EXIT_NOT_FOUND
        }
        // An agent that just closed a request is alive, though not waiting yet: the deck shows it
        // as seen just now until its next wait marks it listening again.
        heartbeatFile?.let { ReviewAgentHeartbeat.write(it, now(), listening = false) }
        out("$commentId -> ${status.name.lowercase()}${if (resolution.isBlank()) "" else ": $resolution"}")
        return EXIT_OK
    }

    /** Statuses [pendingComments] hands to an agent, and so the ones a claim must not outlive. */
    fun isPendingStatus(status: ReviewCommentStatus): Boolean =
        status == ReviewCommentStatus.Queued || status == ReviewCommentStatus.Failed

    /**
     * Deletes every applied comment from the queue in [reviewDir], the same way the Review
     * window's Clear applied button does, and prints only how many it deleted.
     *
     * It goes through [ReviewCommentStore.clearAppliedCommentsAsync] rather than editing the file
     * here, so it takes the same queue lock, merges onto whatever is on disk at that moment and
     * drops the same claims as the button. A running deck picks the change up on its next poll.
     */
    fun runClearApplied(
        reviewDir: Path,
        out: (String) -> Unit = ::println,
    ): Int {
        val commentsFile = reviewDir.resolve(COMMENTS_FILE_NAME)
        // No queue, nothing to clear. Like --review-export, a mistyped deck id must not leave a
        // directory and a lock file behind.
        if (!java.nio.file.Files.exists(commentsFile)) {
            out(clearedMessage(0))
            return EXIT_OK
        }
        // The store keeps a backup and carries on when the queue will not parse, which is right
        // for a deck that must keep running. A command line has nobody to show that notice to,
        // so it refuses up front instead: this throws ReviewQueueFile.Unreadable.
        readComments(commentsFile)
        val store = ReviewCommentStore(storyboardDir = reviewDir)
        return try {
            val outcome = runBlocking {
                store.awaitReady()
                store.clearAppliedCommentsAsync()
            }
            when (outcome) {
                is ClearAppliedOutcome.Cleared -> {
                    out(clearedMessage(outcome.count))
                    EXIT_OK
                }
                ClearAppliedOutcome.QueueBusy -> {
                    out("The review queue in $reviewDir is locked by another process. Run this task again.")
                    EXIT_IO
                }
                ClearAppliedOutcome.WriteFailed -> {
                    out("Could not write the review queue in $reviewDir. Nothing was cleared.")
                    EXIT_IO
                }
            }
        } finally {
            runBlocking { store.closeAndAwait() }
        }
    }

    private fun clearedMessage(count: Int): String =
        "Cleared $count applied ${if (count == 1) "comment" else "comments"}"

    /**
     * Prints the queued comments without blocking and without recording them taken.
     *
     * An agent reading its requests this way is alive, so it touches [heartbeatFile] (see
     * [ReviewAgentHeartbeat.touch]) and the deck shows it as seen just now.
     */
    fun runExport(
        commentsFile: Path,
        takenFile: Path,
        includeTaken: Boolean,
        jsonOutput: Boolean,
        out: (String) -> Unit = ::println,
        heartbeatFile: Path? = null,
        now: () -> Instant = Instant::now,
    ): Int {
        // Nothing to read, so nothing to lock: a read-only command on a mistyped deck id should
        // not leave a directory and a lock file behind to prove it was mistyped.
        if (!java.nio.file.Files.exists(commentsFile)) {
            out(if (jsonOutput) encodeComments(emptyList()) else "")
            return EXIT_OK
        }
        heartbeatFile?.let { ReviewAgentHeartbeat.touch(it, now()) }
        val dir = commentsFile.toAbsolutePath().parent
        val selected = ReviewQueueFile.withLock(dir) {
            val comments = readComments(commentsFile)
            if (includeTaken) {
                comments.filter { isPendingStatus(it.status) }
            } else {
                pendingComments(comments, readTaken(takenFile))
            }
        }
        out(if (jsonOutput) encodeComments(selected) else formatComments(selected))
        return EXIT_OK
    }
}

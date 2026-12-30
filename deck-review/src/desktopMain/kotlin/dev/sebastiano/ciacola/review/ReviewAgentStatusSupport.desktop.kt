package dev.sebastiano.ciacola.review

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** How many of the author's requests are in each state, counted the way the stage HUD counts them. */
@Immutable
data class ReviewRequestCounts(
    /** Saved and waiting for an agent (a failed send that nobody holds waits again). */
    val waiting: Int = 0,
    /** Taken by an agent, or delivered to an agent conversation, with no answer yet. */
    val withAgent: Int = 0,
    /** Being pushed to the agent right now. */
    val sending: Int = 0,
    /** An agent took it and reported that it could not do it. */
    val needsAttention: Int = 0,
)

/** Counts [comments] by state; [claimedIds] are taken by an agent, [deliveringIds] mid-push. */
internal fun reviewRequestCounts(
    comments: List<SlideReviewComment>,
    claimedIds: Collection<String>,
    deliveringIds: Collection<String>,
): ReviewRequestCounts {
    val claimed = claimedIds.toSet()
    return ReviewRequestCounts(
        waiting = comments.count {
            (it.status == ReviewCommentStatus.Queued || it.status == ReviewCommentStatus.Failed) &&
                it.id !in claimed
        },
        withAgent = comments.count {
            it.status == ReviewCommentStatus.Applying ||
                (it.status == ReviewCommentStatus.Queued && it.id in claimed)
        },
        sending = deliveringIds.toSet().size,
        needsAttention = comments.count { it.status == ReviewCommentStatus.Failed && it.id in claimed },
    )
}

/**
 * [status] as worked out at [checkedAt], so labels such as "seen 4 min ago" read the same clock,
 * together with the author's [requests].
 */
@Immutable
data class ReviewAgentSnapshot(
    val status: ReviewAgentStatus,
    val checkedAt: Instant,
    val requests: ReviewRequestCounts = ReviewRequestCounts(),
)

private fun requestsText(count: Int) = if (count == 1) "1 request" else "$count requests"

/**
 * The one short line the App Bar shows: who is there, and what they hold. For example
 * "Agent working on 1 request", "Agent listening, 2 waiting", "No agent, 1 waiting".
 */
fun ReviewAgentSnapshot.label(): String {
    val base = when {
        requests.sending > 0 -> "Sending to agent…"
        status is ReviewAgentStatus.Working ->
            "Agent working on ${requestsText(maxOf(status.requestCount, requests.withAgent))}"
        // An agent last seen long ago holds requests too; saying it "has" them would sound live.
        status is ReviewAgentStatus.Away -> status.shortLabel(checkedAt)
        requests.withAgent > 0 -> "Agent has ${requestsText(requests.withAgent)}"
        else -> status.shortLabel(checkedAt)
    }
    val suffix = when {
        requests.needsAttention > 0 ->
            if (requests.needsAttention == 1) ", 1 needs attention" else ", ${requests.needsAttention} need attention"
        requests.waiting > 0 -> ", ${requests.waiting} waiting"
        else -> ""
    }
    return base + suffix
}

/** [ReviewAgentStatus.explanation], plus what the counts in [label] mean. */
fun ReviewAgentSnapshot.explanation(): String = buildString {
    append(status.explanation(checkedAt))
    if (requests.waiting > 0) {
        append(" ${requestsText(requests.waiting).replaceFirstChar(Char::uppercase)} ")
        append(if (requests.waiting == 1) "is" else "are")
        append(" waiting.")
    }
    if (requests.needsAttention > 0) {
        append(" The agent could not do ${requestsText(requests.needsAttention)}; open the pin to see why.")
    }
}

/** Where the agent writes its heartbeat for this deck (see [ReviewAgentHeartbeat]). */
val ReviewCommentStore.agentHeartbeatFile: Path
    get() = storyboardDir.resolve(ReviewAgentHeartbeat.FILE_NAME)

/**
 * Claims on requests that are still open. A claim left behind on a resolved request says nothing
 * about the agent now, and counting it would show the agent as busy for ever.
 */
internal fun activeAgentClaims(
    claims: List<ReviewClaim>,
    comments: List<SlideReviewComment>,
): List<ReviewClaim> {
    val open = comments
        .filter { it.status == ReviewCommentStatus.Queued || it.status == ReviewCommentStatus.Applying }
        .map { it.id }
        .toSet()
    return claims.filter { it.id in open }
}

/**
 * Open requests the deck pushed to the agent's conversation: `Applying`, held by no claim, and no
 * longer mid-push. A push records no claim, so without counting these an agent that got its
 * requests by Send would read as gone while it works on them.
 */
internal fun pushedToAgentCount(
    comments: List<SlideReviewComment>,
    claimedIds: Set<String>,
    deliveringIds: Set<String>,
): Int = comments.count {
    it.status == ReviewCommentStatus.Applying && it.id !in claimedIds && it.id !in deliveringIds
}

/** Whether the author made this comment within the time that an agent counts as working on it. */
private fun SlideReviewComment.isRecent(now: Instant): Boolean {
    val madeAt = runCatching { Instant.parse(createdAt) }.getOrNull() ?: return false
    return Duration.between(madeAt, now) <= ReviewAgentStatus.WORKING_FOR
}

/** Reads the heartbeat and the claims from disk and works out the agent's status at [now]. */
fun ReviewCommentStore.readAgentStatus(now: Instant = Instant.now()): ReviewAgentStatus {
    val heartbeat = ReviewAgentHeartbeat.read(agentHeartbeatFile)
    val claims = ReviewClaims.read(claimsFile) {}
    // One immutable copy: this runs off the UI thread while a reload may swap the live list.
    val comments = comments.toList()
    val claimed = claims.map { it.id }.toSet()
    val delivering = deliveringIds.toSet()
    val pushed = pushedToAgentCount(comments, claimed, delivering)
    val recentlyPushed = pushedToAgentCount(comments.filter { it.isRecent(now) }, claimed, delivering)
    return reviewAgentStatus(heartbeat, activeAgentClaims(claims, comments), now, pushedCount = pushed, recentPushedCount = recentlyPushed)
}

/**
 * The agent's status for [store], re-read every [refreshMillis].
 *
 * Polls instead of watching: "listening" turns into "seen a minute ago" with no file changing at
 * all, so the clock alone has to move it. Two tiny reads every few seconds, and only while the
 * caller is composed (the App Bar is not, while presenting).
 */
@Composable
fun rememberReviewAgentSnapshot(
    store: ReviewCommentStore,
    refreshMillis: Long = 5_000L,
    clock: () -> Instant = Instant::now,
): ReviewAgentSnapshot {
    var snapshot by remember(store) { mutableStateOf(ReviewAgentSnapshot(ReviewAgentStatus.NotSeen, clock())) }
    LaunchedEffect(store, refreshMillis) {
        while (true) {
            val now = clock()
            val status = withContext(Dispatchers.IO) { runCatching { store.readAgentStatus(now) }.getOrNull() }
            if (status != null) {
                ReviewQueueLog.agentStatus(store, status)
                snapshot = ReviewAgentSnapshot(status, now)
            }
            delay(refreshMillis)
        }
    }
    // Counted in composition, not polled: the comments and the claims are observable state, so a
    // pin changing state updates the count at once.
    val requests = reviewRequestCounts(store.comments, store.claimedIds, store.deliveringIds)
    return snapshot.copy(requests = requests)
}

/**
 * A prompt the author pastes into their coding agent so it starts listening for this deck's
 * requests. Spelled out for the agent, which is why it may name commands: the author only copies
 * it, Studio never shows it.
 */
fun ReviewCommentStore.agentSetupPrompt(): String {
    val deckId = defaultDeckId?.trim()?.takeIf(String::isNotEmpty) ?: "<deckId>"
    val deckArg = reviewCommandDeckArg()
    val deck = command.option("deck", deckArg)
    val whyReadOnly = promptDeckOf().whyReadOnly
    val wait = command.line("review-wait $deck --timeout=30m")
    return buildString {
        appendLine("Please watch for my slide requests from Ciacola Studio for the deck `$deckId`.")
        appendLine()
        // The script of a checkout has a relative path. A package names its program with the full path.
        append(if (command.isPackaged) "Run " else "In `${workspaceRoot.toAbsolutePath()}`, run ")
        appendLine("`$wait`.")
        appendLine("It waits until I send a request, prints it and marks it as yours.")
        if (whyReadOnly != null) {
            appendLine(whyReadOnly)
        } else if (command.isPackaged) {
            appendLine("Edit the deck file for each request, and check it with `${command.line("lint $deck")}`.")
            appendLine("The ciacola-basics skill of the Ciacola plugin explains the deck format, if you have it.")
        } else {
            appendLine("Act on each request as the ciacola-deck-authoring skill describes under \"Handling `Ctrl+Click` Review Comments\".")
        }
        if (whyReadOnly == null) documentRule(deckArg)?.let { appendLine(it) }
        appendLine("Close each request with `${resolveCommand(nothingCanChange = whyReadOnly != null)}`, then run the first command again to keep listening.")
        append("If the wait times out (exit code 3), run it again. While it runs, Studio shows you as listening.")
        command.shellNote?.let { append("\n").append(it) }
    }
}

/** Puts [agentSetupPrompt] on the clipboard. */
fun ReviewCommentStore.copyAgentSetupPrompt() {
    // The deck file can be gone since the last prompt.
    warmAgentMessagePathCacheInternal(emptyList())
    clipboardWriter(agentSetupPrompt())
}

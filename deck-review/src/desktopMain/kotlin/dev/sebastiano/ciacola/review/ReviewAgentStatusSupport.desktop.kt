package dev.sebastiano.ciacola.review

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.nio.file.Path
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** [status] as worked out at [checkedAt], so labels such as "seen 4 min ago" read the same clock. */
@Immutable
data class ReviewAgentSnapshot(val status: ReviewAgentStatus, val checkedAt: Instant)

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

/** Reads the heartbeat and the claims from disk and works out the agent's status at [now]. */
fun ReviewCommentStore.readAgentStatus(now: Instant = Instant.now()): ReviewAgentStatus {
    val heartbeat = ReviewAgentHeartbeat.read(agentHeartbeatFile)
    val claims = ReviewClaims.read(claimsFile) {}
    // One immutable copy: this runs off the UI thread while a reload may swap the live list.
    val comments = comments.toList()
    return reviewAgentStatus(heartbeat, activeAgentClaims(claims, comments), now)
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
            if (status != null) snapshot = ReviewAgentSnapshot(status, now)
            delay(refreshMillis)
        }
    }
    return snapshot
}

/**
 * A prompt the author pastes into their coding agent so it starts listening for this deck's
 * requests. Spelled out for the agent, which is why it may name commands: the author only copies
 * it, Studio never shows it.
 */
fun ReviewCommentStore.agentSetupPrompt(): String {
    val deckId = defaultDeckId?.trim()?.takeIf(String::isNotEmpty) ?: "<deckId>"
    val workspace = workspaceRoot.toAbsolutePath()
    return buildString {
        appendLine("Please watch for my slide requests from Ciacola Studio for the deck `$deckId`.")
        appendLine()
        appendLine("In `$workspace`, run `./gradlew :deck:reviewWait -Pciacola.deck=$deckId -Pciacola.timeout=30m`.")
        appendLine("It waits until I send a request, prints it and marks it as yours.")
        appendLine("Act on each request as the ciacola-deck-authoring skill describes under \"Handling `Ctrl+Click` Review Comments\",")
        appendLine("close it with `:deck:reviewResolve`, then run `:deck:reviewWait` again to keep listening.")
        append("If the wait times out, run it again. While it runs, Studio shows you as listening.")
    }
}

/** Puts [agentSetupPrompt] on the clipboard. */
fun ReviewCommentStore.copyAgentSetupPrompt() {
    clipboardWriter(agentSetupPrompt())
}

package dev.sebastiano.ciacola.review

import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The agent's half of "is anybody there?".
 *
 * The review protocol is pull-based: an agent runs `:deck:reviewWait`, which polls the queue until
 * the author asks for something. Nothing in the queue or the claims says whether such a waiter is
 * running *now*, so the deck could not tell an author whether their request will be picked up.
 *
 * A waiter therefore rewrites this small sidecar every [WRITE_INTERVAL] while it polls, with
 * `listening = true`, and once more with `listening = false` when it returns. `:deck:reviewResolve`
 * also writes it (`listening = false`): an agent that just closed a request is alive, even though
 * it is not waiting yet. A beat older than [FRESH_FOR] means the waiter is gone, whatever its
 * `listening` flag says — a killed process cannot clear its own flag.
 *
 * Every other way a request reaches an agent records a sign of life too, through [touch]:
 * `:deck:reviewExport`, and the deck itself when the agent's conversation accepts a pushed request
 * (Send). Without that, an agent that got its requests by push read as "not listening" while it
 * was working on them.
 *
 * Agents and the deck write this file; only the deck reads it. It is advisory: losing it, or
 * reading a half-written copy, only makes the deck say "not seen" for a few seconds, so it takes
 * no lock.
 */
object ReviewAgentHeartbeat {

    const val FILE_NAME = "review-agent-heartbeat.json"

    /** How often a running waiter rewrites the beat. */
    val WRITE_INTERVAL: Duration = Duration.ofSeconds(15)

    /** A listening beat younger than this means a waiter is running: three missed writes is gone. */
    val FRESH_FOR: Duration = Duration.ofSeconds(45)

    /**
     * [seenAt] is an ISO-8601 instant. [listening] is true while a `reviewWait` is polling for new
     * requests, false once it has returned or after another agent command. [idle] is true when a wait
     * returned without a request: the agent was waiting, so requests it took earlier are not its work now.
     */
    @Serializable
    data class Beat(val seenAt: String, val listening: Boolean = false, val idle: Boolean = false) {
        fun seenAtInstant(): Instant? = runCatching { Instant.parse(seenAt) }.getOrNull()
    }

    private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }
    private val pretty = Json { prettyPrint = true; encodeDefaults = true }

    /** The last beat, or null when there is none or it cannot be read. Never throws. */
    fun read(file: Path): Beat? {
        val text = runCatching { ReviewQueueFile.readTextOrNull(file) }.getOrNull() ?: return null
        if (text.isBlank()) return null
        return runCatching { lenient.decodeFromString<Beat>(text) }.getOrNull()
    }

    /**
     * Records a beat. Returns false instead of throwing when the file cannot be written: a missing
     * heartbeat only makes the deck say the agent is not connected, and must never fail the
     * command that is actually serving the author.
     */
    fun write(file: Path, now: Instant, listening: Boolean, idle: Boolean = false): Boolean = runCatching {
        ReviewQueueFile.writeAtomically(file, pretty.encodeToString(Beat(now.toString(), listening, idle)) + "\n")
    }.isSuccess

    /**
     * Records a sign of life at [now] that is not a wait: a request was delivered some other way.
     *
     * Keeps `listening = true` only when the current beat is a fresh listening one, so a delivery
     * never hides a waiter that is still running. A stale listening beat is a waiter that is gone,
     * and turns into `listening = false`.
     */
    fun touch(file: Path, now: Instant, freshFor: Duration = FRESH_FOR): Boolean {
        val current = read(file)
        val currentAt = current?.seenAtInstant()
        val stillListening = current?.listening == true && currentAt != null &&
            Duration.between(currentAt, now) <= freshFor
        return write(file, now, listening = stillListening)
    }
}

/** What the deck can honestly say about the author's coding agent. */
sealed interface ReviewAgentStatus {

    /** No agent has ever written a heartbeat or taken a request for this deck. */
    data object NotSeen : ReviewAgentStatus

    /** A waiter wrote a listening beat within [ReviewAgentHeartbeat.FRESH_FOR]. */
    data class Listening(val lastSeen: Instant) : ReviewAgentStatus

    /**
     * An agent took [requestCount] open requests and has shown a sign of life within
     * [WORKING_FOR]. [since] is when it last took one, or null for claims written before claims
     * carried a time.
     */
    data class Working(val requestCount: Int, val since: Instant?) : ReviewAgentStatus

    /**
     * An agent was here at [lastSeen] but is not waiting now. [heldCount] requests it took are
     * still open: when it has stopped for good, the author can hand them back from the panel.
     */
    data class Away(val lastSeen: Instant, val heldCount: Int = 0) : ReviewAgentStatus

    companion object {
        /**
         * How long a taken request counts as "being worked on" after the agent's last sign of life.
         * Claims never expire, so without a bound an agent that crashed mid-request would read as
         * busy for ever.
         */
        val WORKING_FOR: Duration = Duration.ofMinutes(30)
    }
}

/**
 * Works out [ReviewAgentStatus] from the signals the protocol provides: the [heartbeat] a waiter
 * writes, the [activeClaims] an agent holds on requests that are still open, and [pushedCount],
 * the open requests the deck pushed to the agent's conversation, which carry no claim.
 *
 * Callers pass only claims on open requests (queued or being applied): a claim left on a request
 * that is already resolved says nothing about the agent now.
 *
 * A pushed request counts as work while the last sign of life is within [workingFor]. A
 * successful push records that sign ([ReviewAgentHeartbeat.touch]), so an agent that got its
 * requests by push reads as working on them, not as gone. A waiter that runs keeps writing beats, and
 * they are no sign that somebody works on an old push. So while one runs, only [recentPushedCount]
 * counts: the pushed requests that the author made within [workingFor].
 *
 * An agent can take several requests at once and need longer than [workingFor] for all of them. Each
 * one it closes is a sign of life, so it still works on the others. A wait is not such a sign.
 */
fun reviewAgentStatus(
    heartbeat: ReviewAgentHeartbeat.Beat?,
    activeClaims: List<ReviewClaim>,
    now: Instant,
    pushedCount: Int = 0,
    recentPushedCount: Int = pushedCount,
    freshFor: Duration = ReviewAgentHeartbeat.FRESH_FOR,
    workingFor: Duration = ReviewAgentStatus.WORKING_FOR,
): ReviewAgentStatus {
    val beatAt = heartbeat?.seenAtInstant()
    // A beat stamped slightly in the future is a clock quirk, not a stale beat.
    val listeningNow = heartbeat?.listening == true && beatAt != null &&
        Duration.between(beatAt, now) <= freshFor
    val latestClaimAt = activeClaims.mapNotNull { it.claimedAtInstant() }.maxOrNull()
    val lastSign = listOfNotNull(beatAt, latestClaimAt).maxOrNull()
    val beatRecent = beatAt != null && Duration.between(beatAt, now) <= workingFor
    val currentPushes = if (listeningNow) recentPushedCount else pushedCount
    val pushedRecent = currentPushes > 0 && beatRecent
    // The agent closed or failed a request, or got a batch. A listening beat that is not fresh is a
    // waiter that was stopped, and an idle one is a wait in vain: neither is work.
    val busyRecent = beatRecent && heartbeat?.listening == false && !heartbeat.idle

    if (activeClaims.isNotEmpty()) {
        // Claims with no time at all predate timestamps; there is nothing to age them by, so
        // report them as work in progress, which is what the review panel already says.
        val claimsRecent = latestClaimAt == null || Duration.between(latestClaimAt, now) <= workingFor
        if (claimsRecent) return ReviewAgentStatus.Working(activeClaims.size + pushedCount, latestClaimAt)
        // Old claims are an earlier session's leftovers; a fresh push is the agent's current work.
        if (pushedRecent) return ReviewAgentStatus.Working(currentPushes, beatAt)
        // Old claims and a waiter running again: the agent is back for more, and the old
        // requests are somebody's leftovers rather than its current work.
        if (listeningNow) return ReviewAgentStatus.Listening(beatAt!!)
        // It took them long ago, but gave a sign of work since.
        if (busyRecent) return ReviewAgentStatus.Working(activeClaims.size, latestClaimAt)
        return ReviewAgentStatus.Away(lastSign!!, heldCount = activeClaims.size)
    }
    if (pushedRecent) return ReviewAgentStatus.Working(currentPushes, beatAt)
    if (listeningNow) return ReviewAgentStatus.Listening(beatAt!!)
    if (lastSign != null) return ReviewAgentStatus.Away(lastSign)
    return ReviewAgentStatus.NotSeen
}

private fun ReviewClaim.claimedAtInstant(): Instant? =
    claimedAt?.let { runCatching { Instant.parse(it) }.getOrNull() }

/** Short App Bar label for [status], read at [now]. Plain words: no protocol terms. */
fun ReviewAgentStatus.shortLabel(now: Instant): String = when (this) {
    ReviewAgentStatus.NotSeen -> "No agent"
    is ReviewAgentStatus.Listening -> "Agent listening"
    is ReviewAgentStatus.Working -> "Agent working"
    is ReviewAgentStatus.Away -> "Agent seen ${relativeAge(lastSeen, now)}"
}

/** One or two sentences explaining [status], for the tooltip and the status popup. */
fun ReviewAgentStatus.explanation(now: Instant): String = when (this) {
    ReviewAgentStatus.NotSeen ->
        "No coding agent has connected to this deck yet. Requests you send wait in Studio until one does."
    is ReviewAgentStatus.Listening ->
        "Your coding agent is connected and waiting. It picks up a request as soon as you send it."
    is ReviewAgentStatus.Working -> {
        val requests = if (requestCount == 1) "1 request" else "$requestCount requests"
        "Your coding agent is working on $requests. It picks up new requests when it finishes."
    }
    is ReviewAgentStatus.Away -> buildString {
        append("Your coding agent was last seen ${relativeAge(lastSeen, now)} and is not listening now. ")
        append("Requests you send wait in Studio until it comes back.")
        if (heldCount > 0) {
            val requests = if (heldCount == 1) "1 request it took is" else "$heldCount requests it took are"
            append(" $requests still open; you can hand them back from the review panel.")
        }
    }
}

/** How to get an agent listening, for the agent status menu when none is. */
const val REVIEW_AGENT_CONNECT_HINT: String =
    "To connect one, choose Copy Agent Setup Prompt below and paste it into your coding agent's chat."

/** "just now", "4 min ago", "2 h ago", "3 days ago". */
fun relativeAge(then: Instant, now: Instant): String {
    val seconds = Duration.between(then, now).seconds.coerceAtLeast(0)
    return when {
        seconds < 60 -> "just now"
        seconds < 3_600 -> "${seconds / 60} min ago"
        seconds < 86_400 -> "${seconds / 3_600} h ago"
        else -> {
            val days = seconds / 86_400
            if (days == 1L) "1 day ago" else "$days days ago"
        }
    }
}

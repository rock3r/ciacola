package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import dev.sebastiano.ciacola.inspector.element.copyTextToSystemClipboard

/** What happened to an error report handed to a [DeckErrorAgentHandoff]. */
enum class DeckErrorHandoffResult {
    /** The connected agent has the report as a review request. */
    SentToAgent,

    /** The report is on the clipboard. */
    Copied,

    /** Neither worked. */
    Failed,
}

/**
 * Where the invalid-JSON Details popup hands the full error report.
 *
 * When [isAgentConnected] is true, the popup offers "Send to Agent" and [send] asks the connected
 * agent to fix the file. Otherwise the popup offers a copy button and [send] puts the report on
 * the clipboard. [isAgentConnected] must be snapshot-observable, so the popup switches buttons
 * while it is open.
 */
@Stable
interface DeckErrorAgentHandoff {
    val isAgentConnected: Boolean

    /**
     * Hands [errorReport] off. [slideId] is the slide the first error is on, when known, so an
     * agent request can point at it.
     */
    suspend fun send(errorReport: String, slideId: String?): DeckErrorHandoffResult

    /**
     * Composed only while a deck error is on screen, so an implementation that polls for the
     * agent's presence does so only then.
     */
    @Composable
    fun TrackPresence() = Unit
}

/** Copies [errorReport] with [copyText], reporting the outcome as a [DeckErrorHandoffResult]. */
fun copyDeckErrorReport(errorReport: String, copyText: (String) -> Boolean): DeckErrorHandoffResult =
    if (runCatching { copyText(errorReport) }.getOrDefault(false)) {
        DeckErrorHandoffResult.Copied
    } else {
        DeckErrorHandoffResult.Failed
    }

/** Default hand-off: no agent is connected, so the report goes to the system clipboard. */
class ClipboardDeckErrorAgentHandoff(
    private val copyText: (String) -> Boolean = ::copyTextToSystemClipboard,
) : DeckErrorAgentHandoff {
    override val isAgentConnected: Boolean get() = false

    override suspend fun send(errorReport: String, slideId: String?): DeckErrorHandoffResult =
        copyDeckErrorReport(errorReport, copyText)
}

/** Provides the [DeckErrorAgentHandoff] used by the deck-error Details popup. */
val LocalDeckErrorAgentHandoff = staticCompositionLocalOf<DeckErrorAgentHandoff> { ClipboardDeckErrorAgentHandoff() }

package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import dev.sebastiano.ciacola.inspector.element.copyTextToSystemClipboard

/**
 * Where the invalid-JSON Details popup hands the full error report.
 *
 * When [isAgentConnected] is true, the popup offers "Send to Agent" and [send] asks the connected
 * agent to fix the file. Otherwise the popup offers a copy button and [send] puts the report on
 * the clipboard. Implementations backed by live connection state must make [isAgentConnected]
 * snapshot-observable so the popup recomposes when the agent connects or disconnects.
 */
@Stable
interface DeckErrorAgentHandoff {
    val isAgentConnected: Boolean

    /** Hands [errorReport] off. Returns true when it was sent (or copied) successfully. */
    fun send(errorReport: String): Boolean
}

/** Default hand-off: no agent is connected, so the report goes to the system clipboard. */
class ClipboardDeckErrorAgentHandoff(
    private val copyText: (String) -> Boolean = ::copyTextToSystemClipboard,
) : DeckErrorAgentHandoff {
    override val isAgentConnected: Boolean get() = false

    override fun send(errorReport: String): Boolean = copyText(errorReport)
}

/** Provides the [DeckErrorAgentHandoff] used by the deck-error Details popup. */
val LocalDeckErrorAgentHandoff = staticCompositionLocalOf<DeckErrorAgentHandoff> { ClipboardDeckErrorAgentHandoff() }

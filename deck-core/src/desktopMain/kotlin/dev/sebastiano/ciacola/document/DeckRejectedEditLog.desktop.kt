package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers

/**
 * One WARN line per refused edit, with its error codes only. Issue messages, addresses and edit
 * labels are left out, because they can quote slide text and node ids.
 */
internal actual fun logRejectedEdit(errors: List<DocumentIssue>) {
    CiacolaLoggers.Deck.warn(
        "Studio refused an edit because the result would not load ({})",
        errors.map { it.code }.distinct().joinToString(", "),
    )
}

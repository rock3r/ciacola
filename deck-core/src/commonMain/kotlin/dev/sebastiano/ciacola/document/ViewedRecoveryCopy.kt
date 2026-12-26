package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable

/** A recovery copy that a read-only deck shows instead of its file. It keeps what [DeckDocumentStore] showed before. */
@Immutable
class ViewedRecoveryCopy internal constructor(
    val fileName: String,
    internal val loadBefore: DeckLoadState,
    internal val documentBefore: DeckDocument,
    internal val lintIssuesBefore: List<DocumentIssue>,
)

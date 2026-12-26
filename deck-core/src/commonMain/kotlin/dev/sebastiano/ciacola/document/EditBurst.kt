package dev.sebastiano.ciacola.document

/**
 * Joins the edits that a control makes through its host's callbacks into one undo step. The control does not
 * know the [DeckDocumentStore] or how the host writes to it, so it can't pass a merge key itself.
 *
 * It is for the UI thread, and for edits that the callback makes before it returns.
 */
object EditBurst {
    internal var currentKey: Any? = null
        private set

    /**
     * Runs [edits]. An edit in it without a merge key of its own takes [key]: it joins the edit before it
     * when that one has the same key and nothing changed the document since, as in [DeckDocumentStore.edit].
     * With a `null` [key], the edits take no key from an outer call.
     */
    fun <T> join(key: Any?, edits: () -> T): T {
        val outer = currentKey
        currentKey = key
        return try {
            edits()
        } finally {
            currentKey = outer
        }
    }
}

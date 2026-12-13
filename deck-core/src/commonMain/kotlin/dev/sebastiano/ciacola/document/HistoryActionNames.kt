package dev.sebastiano.ciacola.document

/**
 * Turns the label of an undo history entry into the short action name that the Edit menu and the
 * App Bar tooltips show, for example `Undo Move slide` or `Redo Delete “Title”`.
 *
 * Every edit passes a plain sentence-case label to [DeckDocumentStore.edit] or
 * [DeckDocumentStore.begin]. A few labels name a document property path (`Edit zoom.scale`); this
 * reads it as plain words (`Edit zoom scale`). Long element names are cut at a word, so the menu
 * item stays short.
 */
object HistoryActionNames {
    /** The longest action name, in characters, before it is cut with an ellipsis. */
    const val MAX_LENGTH: Int = 40

    const val UNDO: String = "Undo"
    const val REDO: String = "Redo"

    private val PropertyPath = Regex("""\b([a-z][A-Za-z0-9]*)((?:\.[a-z][A-Za-z0-9]*)+)\b""")
    private val CamelHump = Regex("""(?<=[a-z0-9])(?=[A-Z])""")
    private val Whitespace = Regex("""\s+""")

    /** `Undo <action>` for the entry [label], or plain `Undo` when there is nothing to undo. */
    fun undoTitle(label: String?): String = title(UNDO, label)

    /** `Redo <action>` for the entry [label], or plain `Redo` when there is nothing to redo. */
    fun redoTitle(label: String?): String = title(REDO, label)

    /** The short display name for a history entry [label], or `null` when the label is blank. */
    fun actionName(label: String?): String? {
        val collapsed = label?.replace(Whitespace, " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val plain = collapsed.replace(PropertyPath) { match ->
            match.value.split('.').joinToString(" ") { part -> part.split(CamelHump).joinToString(" ") { it.lowercase() } }
        }
        return shorten(plain).replaceFirstChar { it.uppercaseChar() }
    }

    private fun title(verb: String, label: String?): String = actionName(label)?.let { "$verb $it" } ?: verb

    private fun shorten(text: String): String {
        if (text.length <= MAX_LENGTH) return text
        val cut = text.substring(0, MAX_LENGTH - 1)
        val atWord = cut.substringBeforeLast(' ').takeIf { it.length >= MAX_LENGTH / 2 } ?: cut
        val shortened = atWord.trimEnd(' ', ',', '·', '-') + "…"
        // A name cut inside its quotes keeps the closing quote: `Move “A long title…”`.
        return if (shortened.count { it == '“' } > shortened.count { it == '”' }) "$shortened”" else shortened
    }
}

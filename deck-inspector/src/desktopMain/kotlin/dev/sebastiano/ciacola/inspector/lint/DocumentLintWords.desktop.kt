package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDisplayNames

/** Quoted text, such as an id, a value or a file name. An apostrophe inside a word does not start or end a quote. */
private val QUOTED_TEXT = Regex("""(?<!\w)'[^']+'(?!\w)|"[^"]*"|\u201C[^\u201D]*\u201D""")
private val BEAT_OUT_OF_RANGE = Regex("""\b(?:Build|Track) beat (\d+) out of range 0\.\.(\d+)""")
private val BEAT_NUMBER = Regex("""\b[Bb]eat[ -](\d+)\b""")

/** Words of the file format with the word that Studio's controls use. A longer match comes first. */
private val STUDIO_WORDS: List<Pair<Regex, String>> = listOf(
    "a build" to "an animation",
    "A build" to "An animation",
    "builds" to "animations",
    "Builds" to "Animations",
    "build" to "animation",
    "Build" to "Animation",
    "beats" to "Build Steps",
    "beat" to "Build Step",
    "a node" to "an element",
    "A node" to "An element",
    "nodes" to "elements",
    "Nodes" to "Elements",
    "node" to "element",
    "Node" to "Element",
).map { (word, shown) ->
    // Not in an address or a field name, such as `s1/n1#builds[0]` or `frame.node`, and not in "Build Step".
    Regex("""(?<![\w/#.@-])$word(?![\w\[/#@]| Step)""") to shown
}

/**
 * The [message] of a deck check in the words of Studio: a beat of the file is a `Build Step`, counted from
 * 1 as everywhere in Studio, a build is an animation, and a node is an element. Quoted text stays as it is.
 * The messages keep the words of the file format for the command line and for coding agents.
 */
internal fun studioLintWords(message: String): String {
    val result = StringBuilder()
    var end = 0
    for (quote in QUOTED_TEXT.findAll(message)) {
        result.append(unquotedStudioWords(message.substring(end, quote.range.first))).append(quote.value)
        end = quote.range.last + 1
    }
    return result.append(unquotedStudioWords(message.substring(end))).toString()
}

private fun unquotedStudioWords(text: String): String {
    val ranged = BEAT_OUT_OF_RANGE.replace(text) { match ->
        val (beat, last) = match.destructured
        val count = last.toInt() + 1
        "An animation is on ${DeckDisplayNames.beatDisplayName(beat.toInt())}, but the slide has only $count " +
            if (count == 1) "Build Step" else "Build Steps"
    }
    val numbered = BEAT_NUMBER.replace(ranged) { DeckDisplayNames.beatDisplayName(it.groupValues[1].toInt()) }
    return STUDIO_WORDS.fold(numbered) { words, (word, shown) -> word.replace(words, shown) }
}

/**
 * The detail of this issue without the address of its place in the file. Only a finding made from a
 * [dev.sebastiano.ciacola.document.DocumentIssue] starts with one, so only that prefix goes. Any other colon
 * belongs to the sentence.
 */
internal fun DocumentLintIssue.detailWithoutAddress(): String {
    val start = "$DOCUMENT_ISSUE_ID_PREFIX$code:"
    if (!id.startsWith(start)) return detail.trim()
    // The id is `doc:<code>:<address>:<hash>`, see [DocumentDeckLintAssets.mapDocumentIssue].
    val address = id.removePrefix(start).substringBeforeLast(':')
    return detail.removePrefix("$address: ").trim()
}

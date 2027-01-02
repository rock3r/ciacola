package dev.sebastiano.ciacola.document

/** Such as `Use 'isLenient = true' in 'Json {}' builder to accept non-compliant JSON.` */
private val PARSER_ADVICE = Regex("""\s*Use '[^'\n]+ = true' in 'Json \{}' builder[^\n]*""")
private val OFFSET = Regex("""offset \d+""")

/**
 * The part of a parser [message] that helps the author of the file. Drops the library's advice for
 * programmers and its copy of the file content, and gives the place as line and column when
 * [text] is the parsed file.
 */
fun plainParserMessage(message: String, text: String? = null): String {
    val plain = message.substringBefore("\nJSON input:").replace(PARSER_ADVICE, "").trim()
    val (line, column) = if (text == null) null to null else DeckJsonScanner.extractLineColumn(plain, text)
    return if (line == null) plain else plain.replaceFirst(OFFSET, "line $line, column $column")
}

package dev.sebastiano.ciacola.inspector.sync

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.inspector.lint.lintNodeName

/** The one-line text of the edge-to-edge banner shown while the deck file on disk is not valid. */
const val INVALID_JSON_BANNER_TEXT: String =
    "The deck file has invalid JSON, so saving is paused. Showing the last valid version."

private val JSON_PATH = Regex("""at (?:path|element): (\$[^\s]*)""")
private val PATH_PROPERTY = Regex("""\.([A-Za-z_][A-Za-z0-9_]*)""")
private val KIND_MISMATCH =
    Regex("""Expected (?:class )?(?:[\w.]+\.)?(Json\w+)(?: \([^)]*\))?, but had (?:class )?(?:[\w.]+\.)?(Json\w+)""")
private val TOKEN_MISMATCH = Regex("""Expected (?:start of the )?(array|object|quotation mark|numeric literal|string literal|boolean literal)[^,]*,? but had '([^']*)'""")
private val NULL_FOR_STRING = Regex("""Expected string literal but 'null' literal was found""")
private val MISSING_FIELDS = Regex("""Fields? \[?'?([\w, ]+?)'?]? (?:is|are) required""")
private val UNKNOWN_KEY = Regex("""(?:unknown key|Unknown key) '([^']+)'""")
private val UNKNOWN_ENUM = Regex("""does not contain element with name '([^']*)'""")
private val NUMBER_PARSE = Regex("""Failed to parse type '(\w+)' for input '([^']*)'""")

private fun kindPhrase(kind: String): String = when (kind) {
    "JsonArray" -> "a list"
    "JsonObject" -> "a single object"
    "JsonNull" -> "null"
    else -> "a single value"
}

private fun tokenPhrase(token: String): String = when {
    token.startsWith("[") -> "a list"
    token.startsWith("{") -> "a single object"
    token.startsWith("\"") -> "text"
    token == "null" || token.startsWith("n") -> "null"
    token.startsWith("t") || token.startsWith("f") -> "true or false"
    token.firstOrNull()?.let { it.isDigit() || it == '-' } == true -> "a number"
    else -> "something else"
}

private fun expectedPhrase(expected: String): String = when (expected) {
    "array" -> "a list"
    "object" -> "a single object"
    "quotation mark", "string literal" -> "text"
    "numeric literal" -> "a number"
    "boolean literal" -> "true or false"
    else -> expected
}

/** The field the parser complained about, from its JSON path or from the issue address. */
private fun fieldName(issue: DocumentIssue): String? {
    JSON_PATH.find(issue.message)?.groupValues?.get(1)?.let { path ->
        PATH_PROPERTY.findAll(path).lastOrNull()?.groupValues?.get(1)?.let { return it }
    }
    val tail = issue.address.substringAfterLast('/', missingDelimiterValue = "")
    return tail.takeIf { it.isNotBlank() && '#' !in it && ':' !in it && '[' !in it && it != "<root>" }
}

/**
 * Translates a decoder or parser [issue] into one plain sentence. The raw message stays in the
 * issue itself, so Details can still show it.
 *
 * `Expected JsonArray, but had JsonObject … at path: $.builds` becomes
 * `builds should be a list, but it is a single object.`
 */
fun plainDeckErrorMessage(issue: DocumentIssue): String {
    val message = issue.message
    val field = fieldName(issue)
    val subject = field ?: "A value"
    KIND_MISMATCH.find(message)?.let { m ->
        return "$subject should be ${kindPhrase(m.groupValues[1])}, but it is ${kindPhrase(m.groupValues[2])}."
    }
    if (NULL_FOR_STRING.containsMatchIn(message)) return "$subject should be text, but it is null."
    TOKEN_MISMATCH.find(message)?.let { m ->
        if (issue.code != "MALFORMED_JSON") {
            return "$subject should be ${expectedPhrase(m.groupValues[1])}, but it is ${tokenPhrase(m.groupValues[2])}."
        }
    }
    MISSING_FIELDS.find(message)?.let { m ->
        val names = m.groupValues[1].split(',').map { it.trim().trim('\'') }.filter { it.isNotEmpty() }
        return if (names.size == 1) {
            "The required field ${names.single()} is missing."
        } else {
            "The required fields ${names.joinToString(", ")} are missing."
        }
    }
    UNKNOWN_KEY.find(message)?.let { m -> return "${m.groupValues[1]} is not a field that Ciacola knows." }
    UNKNOWN_ENUM.find(message)?.let { m ->
        return "“${m.groupValues[1]}” is not an allowed value for ${field ?: "this field"}."
    }
    NUMBER_PARSE.find(message)?.let { m -> return "$subject should be a number, but it is “${m.groupValues[2]}”." }
    return when (issue.code) {
        "DUPLICATE_JSON_KEY" -> "The same field appears twice in one object."
        "MALFORMED_JSON" -> "The JSON syntax is broken, for example a missing comma, bracket, or quote."
        "ROOT_NOT_OBJECT" -> "The file must contain one JSON object."
        else -> message.substringBefore(" at path:").substringBefore(" at element:").substringBefore('\n').trim()
            .ifEmpty { "The file could not be read." }
    }
}

/**
 * Plain location of [issue]: slide number, element name, and field, never internal ids, e.g.
 * `Slide 68 · “Chip font” · builds`. Uses the last valid [document] to resolve names. The number is
 * the slide's position among the slides that play, as in the timeline; a skipped slide has none.
 */
fun plainDeckErrorLocation(issue: DocumentIssue?, document: DeckDocument?): String {
    if (issue == null) return "Unknown location"
    val lineColumn = issue.line?.let { "line $it, column ${issue.column ?: 1}" }
    val segments = issue.address.split('/').filter { it.isNotBlank() }
    val first = segments.firstOrNull()
    if (first == null || first == "<root>") {
        val field = segments.drop(1).joinToString(" › ")
        return when {
            lineColumn != null -> lineColumn.replaceFirstChar { it.uppercase() }
            field.isNotEmpty() -> "Deck settings · $field"
            else -> "Deck file"
        }
    }
    val parts = mutableListOf<String>()
    val fileIndex = Regex("""slide\[(\d+)]""").matchEntire(first)?.groupValues?.get(1)?.toIntOrNull()
    val slides = document?.slides.orEmpty()
    val slide = slides.firstOrNull { it.id == first } ?: fileIndex?.let(slides::getOrNull)
    parts += when {
        slide == null -> fileIndex?.let { "Slide ${it + 1}" } ?: "A new slide"
        slide.skipped -> slide.title?.takeIf { it.isNotBlank() }?.let { "Skipped slide “$it”" } ?: "A skipped slide"
        else -> "Slide ${slides.filter { !it.skipped }.indexOf(slide) + 1}"
    }
    val nodeSegment = segments.getOrNull(1)
    var rest = segments.drop(2)
    if (nodeSegment != null) {
        val nodeId = nodeSegment.substringBefore('#')
        val buildRef = nodeSegment.substringAfter('#', missingDelimiterValue = "")
        val looksLikeNode = ':' in nodeId || '#' in nodeSegment || nodeId.startsWith("node[") ||
            document?.slides?.firstOrNull { it.id == first }?.nodes?.any { it.id == nodeId } == true
        if (looksLikeNode) {
            parts += "“${lintNodeName(document, first, nodeId)}”"
            if (buildRef.isNotEmpty()) parts += "animation"
        } else {
            rest = segments.drop(1)
        }
    }
    if (rest.isNotEmpty()) parts += rest.joinToString(" › ")
    lineColumn?.let { parts += it }
    return parts.joinToString(" · ")
}

/**
 * Where [issue] is in a deck file that could not be opened: a line and column when the parser gave one,
 * and "Deck file" for a problem with the whole file, whose address is a path.
 */
fun unopenedDeckErrorLocation(issue: DocumentIssue): String = when {
    issue.line != null -> "Line ${issue.line}, column ${issue.column ?: 1}"
    issue.address.isBlank() || issue.address == "<root>" || issue.address.startsWith("/") || ":\\" in issue.address -> "Deck file"
    else -> plainDeckErrorLocation(issue, null)
}

/**
 * The id of the slide that [issue] is on, so an agent request can point at that slide. Uses the
 * last valid [document] to resolve a `slide[N]` address. Returns null for deck-level errors and
 * for slides that the last valid version does not have.
 */
fun deckErrorSlideId(issue: DocumentIssue?, document: DeckDocument?): String? {
    val first = issue?.address?.split('/')?.firstOrNull { it.isNotBlank() } ?: return null
    if (first == "<root>") return null
    val slides = document?.slides ?: return null
    Regex("""slide\[(\d+)]""").matchEntire(first)?.let { match ->
        return match.groupValues[1].toIntOrNull()?.let { slides.getOrNull(it)?.id }
    }
    return first.takeIf { id -> slides.any { it.id == id } }
}

/**
 * Formats invalid-JSON errors as a self-contained fix request for an agent: the file path, every
 * error in plain words with its location, the raw parser message, and the reload contract.
 */
fun formatInvalidJsonAgentReport(
    filePath: String,
    errors: List<DocumentIssue>,
    document: DeckDocument? = null,
): String = buildString {
    appendLine("The Ciacola deck file `$filePath` is not valid, so the Studio is still showing the last valid version and has paused saving.")
    appendLine()
    appendLine("Fix ${if (errors.size == 1) "this error" else "these ${errors.size} errors"} in that file and save it; the Studio reloads it automatically:")
    if (errors.isEmpty()) {
        appendLine("- The file could not be parsed.")
    }
    for (err in errors) {
        appendLine("- ${plainDeckErrorLocation(err, document)}: ${plainDeckErrorMessage(err)}")
        val where = buildList {
            if (err.line != null) add("line ${err.line}, column ${err.column ?: 1}")
            if (err.address.isNotBlank()) add("address ${err.address}")
        }.joinToString(", ")
        appendLine("  Parser (${err.code}${if (where.isNotEmpty()) ", $where" else ""}): ${err.message}")
    }
    appendLine()
    append("Keep the `.deck.json` v1 structure intact and change only what is needed to fix the errors.")
}

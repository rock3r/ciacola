package dev.sebastiano.ciacola.inspector.element

/** Whether pasted [text] can hold more than one cell: spreadsheets put tabs between cells and line breaks between rows. */
internal fun hasCellBreaks(text: String): Boolean = text.any { it == '\t' || it == '\n' || it == '\r' }

/**
 * The cells in [text], as spreadsheets copy them: a tab ends a cell and a line break ends a row. One
 * line break at the end adds no row. Spreadsheets put quotes around a cell that has a tab, a line break
 * or a quote in it, and write its quotes twice. Quotes that do not follow this rule are part of the text.
 */
internal fun parsePastedCells(text: String): List<List<String>> {
    val source = text.replace("\r\n", "\n").replace('\r', '\n').removeSuffix("\n")
    val rows = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    var position = 0
    while (true) {
        val quoted = quotedCell(source, position)
        val end = quoted?.second ?: source.indexOfAny(charArrayOf('\t', '\n'), position).let { if (it < 0) source.length else it }
        row.add(quoted?.first ?: source.substring(position, end))
        if (end == source.length || source[end] == '\n') {
            rows.add(row)
            row = mutableListOf()
        }
        if (end == source.length) return rows
        position = end + 1
    }
}

/** The text of the quoted cell that starts at [start] and the position after it, or `null` when it is not a quoted cell. */
private fun quotedCell(source: String, start: Int): Pair<String, Int>? {
    if (source.getOrNull(start) != '"') return null
    val cell = StringBuilder()
    var neededQuotes = false
    var position = start + 1
    while (position < source.length) {
        val char = source[position]
        if (char != '"') {
            if (char == '\t' || char == '\n') neededQuotes = true
            cell.append(char)
            position++
        } else if (source.getOrNull(position + 1) == '"') {
            neededQuotes = true
            cell.append('"')
            position += 2
        } else {
            val end = position + 1
            val endsCell = end == source.length || source[end] == '\t' || source[end] == '\n'
            return if (endsCell && neededQuotes) cell.toString() to end else null
        }
    }
    return null
}

package dev.sebastiano.ciacola.document

import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonObject

/**
 * Lint for `table` nodes, on the table as authored and as each `change` build that sets `table`
 * leaves it. A build that sets only the frame's height is checked for the height of the rows.
 * Every code is a warning: the table still loads and draws. See `docs/TABLES.md`.
 *
 * - `TABLE_EMPTY`: no rows, or no cells; nothing is drawn.
 * - `TABLE_RAGGED`: a row has fewer cells than the widest row; the missing cells draw empty.
 * - `TABLE_COLUMNS_LENGTH`: `columnWidths` or `columnAlign` does not have one entry per column.
 * - `TABLE_BAD_WIDTH`: a column width that is zero, negative or not finite; the column uses `1`.
 * - `TABLE_HEADER_RANGE`: `headerRows` or `headerColumns` is negative or larger than the table.
 * - `TABLE_BAD_TEXT_SIZE`: `textSize` is zero, negative or not finite; the table uses the default.
 * - `TABLE_BAD_COLOR`: a colour field that is neither hex nor a theme token; the default is used.
 * - `TABLE_ROWS_TOO_TIGHT`: the frame gives each row less height than one line of text.
 */
internal object DeckTableValidation {

    private val COLOR_TOKEN: Regex = Regex("^@?[A-Za-z][A-Za-z0-9._-]*$")
    private val SHORT_HEX: Regex = Regex("^#(?:[0-9A-Fa-f]{3}|[0-9A-Fa-f]{4})$")
    private val FUNCTIONAL: Regex = Regex("^rgba?\\(.*\\)$")

    fun validate(node: NodeSpec, table: TablePayload, address: String, issues: MutableList<DocumentIssue>) {
        check(table, node.frame?.h, "$address/table", issues)
        for ((index, build) in node.builds.withIndex()) {
            if (build !is Build.Change) continue
            val setsHeight = (build.set["frame"] as? JsonObject)?.containsKey("h") == true
            if (!setsHeight && !build.set.containsKey("table")) continue
            // A patch that does not decode is reported as SET_INVALID_PATCH by the build checks.
            val resolved = runCatching { JsonMergePatch.resolveNodeAfterBuild(node, index) }.getOrNull() ?: continue
            val after = resolved.table ?: continue
            if (after != table && build.set.containsKey("table")) {
                check(after, resolved.frame?.h, "$address/builds[$index]/set/table", issues)
            } else if (setsHeight) {
                checkRowHeight(after, resolved.frame?.h, "$address/builds[$index]/set/frame", issues)
            }
        }
    }

    private fun check(table: TablePayload, frameHeight: Double?, address: String, issues: MutableList<DocumentIssue>) {
        val columns = table.columnCount
        if (table.rows.isEmpty() || columns == 0) {
            issues += warning("TABLE_EMPTY", address, "The table has no ${if (table.rows.isEmpty()) "rows" else "cells"}, so nothing is drawn.")
            return
        }
        for ((i, row) in table.rows.withIndex()) {
            if (row.size < columns) {
                issues += warning(
                    "TABLE_RAGGED",
                    "$address/rows[$i]",
                    "Row ${i + 1} has ${row.size} of $columns cells; the missing cells are drawn empty.",
                )
            }
        }
        for ((field, size) in listOf("columnWidths" to table.columnWidths.size, "columnAlign" to table.columnAlign.size)) {
            if (size != 0 && size != columns) {
                issues += warning(
                    "TABLE_COLUMNS_LENGTH",
                    "$address/$field",
                    "'$field' has $size entries for $columns columns; extra entries are ignored and missing ones use the default.",
                )
            }
        }
        for ((i, width) in table.columnWidths.withIndex()) {
            if (!width.isFinite() || width <= 0.0) {
                issues += warning("TABLE_BAD_WIDTH", "$address/columnWidths[$i]", "Column width $width is not a positive number; the column uses width 1.")
            }
        }
        if (table.headerRows !in 0..table.rows.size) {
            issues += warning("TABLE_HEADER_RANGE", "$address/headerRows", "'headerRows' is ${table.headerRows}, but the table has ${table.rows.size} rows.")
        }
        if (table.headerColumns !in 0..columns) {
            issues += warning("TABLE_HEADER_RANGE", "$address/headerColumns", "'headerColumns' is ${table.headerColumns}, but the table has $columns columns.")
        }
        val textSize = table.textSize
        if (textSize != null && (!textSize.isFinite() || textSize <= 0.0)) {
            issues += warning(
                "TABLE_BAD_TEXT_SIZE",
                "$address/textSize",
                "Text size $textSize is not a positive number; the table uses ${TablePayload.DEFAULT_TEXT_SIZE}.",
            )
        }
        for ((field, value) in listOf(
            "textColor" to table.textColor,
            "headerFill" to table.headerFill,
            "bandFill" to table.bandFill,
            "lineColor" to table.lineColor,
        )) {
            if (value != null && !isColor(value.trim())) {
                issues += warning("TABLE_BAD_COLOR", "$address/$field", "'$value' is not a colour: use #RRGGBB, #AARRGGBB or a theme token.")
            }
        }
        checkRowHeight(table, frameHeight, address, issues)
    }

    private fun checkRowHeight(table: TablePayload, frameHeight: Double?, address: String, issues: MutableList<DocumentIssue>) {
        if (table.rows.isEmpty() || table.columnCount == 0) return
        val size = table.textSize?.takeIf { it.isFinite() && it > 0.0 } ?: TablePayload.DEFAULT_TEXT_SIZE
        if (frameHeight != null && frameHeight / table.rows.size < size * TablePayload.LINE_HEIGHT_FACTOR) {
            issues += warning(
                "TABLE_ROWS_TOO_TIGHT",
                address,
                "Each of the ${table.rows.size} rows gets ${(frameHeight / table.rows.size).roundToInt()} units of height, " +
                    "less than one line of ${size.roundToInt()}-unit text; make the frame taller or the text smaller.",
            )
        }
    }

    private fun isColor(value: String): Boolean =
        DeckJsonScanner.isValidHexColor(value) || SHORT_HEX.matches(value) || FUNCTIONAL.matches(value) || COLOR_TOKEN.matches(value)

    private fun warning(code: String, address: String, message: String) = DocumentIssue(IssueSeverity.LintWarning, code, address, message)
}

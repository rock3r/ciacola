package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Sizes shared by [InspectorFieldGrid] cells. */
object InspectorFieldGridDefaults {
    /** Space between two columns. */
    val ColumnGap: Dp = 8.dp

    /** Space between two rows. */
    val RowGap: Dp = 4.dp

    /**
     * A field for a duration such as `28350 ms`: five digits and the unit, with Jewel's text field
     * padding (`InspectorFieldGridTest` and `InspectorNumberFieldNameAndScrubTest` measure it).
     */
    val TimeFieldWidth: Dp = 78.dp

    /** A field for a short decimal such as `-0.25`. */
    val DecimalFieldWidth: Dp = MIN_FIELD_WIDTH

    /** The label column of a cell with a word label, such as `Delay` or `Duration`. */
    val WordLabelWidth: Dp = 52.dp

    /** The label column of a cell with a short label, such as `x1` or `y2`. */
    val ShortLabelWidth: Dp = 16.dp

    /**
     * The width of one cell whose label column is [labelWidth] and whose field is [fieldWidth].
     * An [InspectorNumberField] with `leading = null` and `Modifier.width(cellWidth(...))` fills it
     * exactly, because the field puts [InspectorRowDefaults.Gap] between its label and its box.
     */
    fun cellWidth(labelWidth: Dp, fieldWidth: Dp): Dp = labelWidth + InspectorRowDefaults.Gap + fieldWidth
}

/**
 * How many columns an [InspectorFieldGrid] of [cellCount] cells uses in [availableWidth].
 *
 * Four or more cells use four columns when four cells fit side by side, otherwise two, so pairs
 * such as `x1 y1` / `x2 y2` stay together. The grid never uses three columns, so it never wraps
 * raggedly. Two or three cells use one row when they fit. When even two cells do not fit, the grid
 * uses one column.
 */
fun inspectorFieldGridColumns(
    availableWidth: Dp,
    cellCount: Int,
    cellWidth: Dp,
    gap: Dp = InspectorFieldGridDefaults.ColumnGap,
): Int {
    fun fits(columns: Int) = cellWidth * columns + gap * (columns - 1) <= availableWidth
    return when {
        cellCount <= 1 -> 1
        cellCount >= 4 -> when {
            fits(4) -> 4
            fits(2) -> 2
            else -> 1
        }
        fits(cellCount) -> cellCount
        else -> 1
    }
}

/**
 * A regular grid of small labelled fields, for values that belong together: a delay and a
 * duration, or a curve's four control points.
 *
 * Every column has the same width, and each cell keeps its field at the size of its content
 * ([cellWidth]), so labels and fields line up across rows. The column count follows the width; see
 * [inspectorFieldGridColumns]. The grid starts at [InspectorRowDefaults.LabelInset], so its first
 * label lines up with the labels of the rows around it.
 *
 * [cell] draws one cell, usually an [InspectorNumberField] with `leading = null` and
 * `Modifier.width(cellWidth)`. Its index is the cell's place in reading order.
 */
@Composable
fun InspectorFieldGrid(
    cellCount: Int,
    cellWidth: Dp,
    modifier: Modifier = Modifier,
    tag: String = "ciacola-field-grid",
    cell: @Composable (index: Int) -> Unit,
) {
    val gap = InspectorFieldGridDefaults.ColumnGap
    BoxWithConstraints(modifier.fillMaxWidth().padding(start = InspectorRowDefaults.LabelInset)) {
        val columns = inspectorFieldGridColumns(maxWidth, cellCount, cellWidth, gap)
        val columnWidth = if (columns <= 1) maxWidth else ((maxWidth - gap * (columns - 1)) / columns).coerceAtLeast(cellWidth)
        Column(
            verticalArrangement = Arrangement.spacedBy(InspectorFieldGridDefaults.RowGap),
            modifier = Modifier.testTag("$tag-$columns-columns"),
        ) {
            for (rowStart in 0 until cellCount step columns) {
                Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
                    for (index in rowStart until minOf(rowStart + columns, cellCount)) {
                        Row(Modifier.width(columnWidth)) { cell(index) }
                    }
                }
            }
        }
    }
}

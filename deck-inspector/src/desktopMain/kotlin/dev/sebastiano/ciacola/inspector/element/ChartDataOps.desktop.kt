package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.NodeSpec
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The data of this chart as the rows of a spreadsheet: the first row has the names of the series, and each
 * other row has a category and its values. Row 0, column 0 is the empty corner. A value that a series does
 * not have is an empty text. Values after the last category are left out, as in the drawing.
 */
internal fun ChartPayload.dataRows(): List<List<String>> =
    listOf(listOf("") + series.map { it.name }) + categories.mapIndexed { index, category ->
        listOf(category) + series.map { one -> one.values.getOrNull(index)?.let(::chartNumberText).orEmpty() }
    }

/**
 * Whether [text] can go into the cell at [row], [column] of [dataRows]: any text for a name, and a number for
 * a value. A series cannot have a gap between two values, so only its last value can be emptied.
 */
internal fun ChartPayload.acceptsCell(row: Int, column: Int, text: String): Boolean {
    if (row == 0 || column == 0) return true
    if (text.isNotBlank()) return parseChartNumber(text) != null
    val values = series.getOrNull(column - 1)?.values ?: return true
    return row - 1 >= values.lastIndex
}

/**
 * This chart with [text] in the cell at [row], [column] of [dataRows]. A text that [acceptsCell] refuses
 * changes nothing. An emptied last value makes the series shorter. A value after the end of a short series
 * puts 0 in the places between.
 */
internal fun ChartPayload.withCell(row: Int, column: Int, text: String): ChartPayload = when {
    row !in 0..categories.size || column !in 0..series.size || !acceptsCell(row, column, text) -> this
    row == 0 && column == 0 -> this
    row == 0 -> copy(series = series.replacing(column - 1) { it.copy(name = text) })
    column == 0 -> copy(categories = categories.replacing(row - 1) { text })
    else -> copy(series = series.replacing(column - 1) { it.copy(values = it.values.withValue(row - 1, parseChartNumber(text))) })
}

/** These values with [value] at [index], or without the last one when [value] is `null`. */
private fun List<Double>.withValue(index: Int, value: Double?): List<Double> = when {
    value != null -> filledTo(index + 1).replacing(index) { value }
    index == lastIndex -> dropLast(1)
    else -> this
}

/** This chart with a first category and a first series, where it has none. Values without a category get one each. */
internal fun ChartPayload.withFirstData(): ChartPayload {
    val count = (series.maxOfOrNull { it.values.size } ?: 0).coerceAtLeast(1)
    val chart = if (categories.isEmpty()) copy(categories = List(count) { "Category ${it + 1}" }) else this
    return if (series.isEmpty()) chart.withSeriesInserted(0) else chart
}

/**
 * This chart with a new category at [index]. Each series that goes on up to there gets the value 0. One that
 * ends before stays short. Values after the last category move on by one, so they still do not show.
 */
internal fun ChartPayload.withCategoryInserted(index: Int): ChartPayload {
    val count = categories.size
    if (index !in 0..count) return this
    return copy(
        categories = categories.inserting(index, newName("Category", categories)),
        series = series.map { if (it.values.size > index || it.values.size >= count) it.copy(values = it.values.inserting(index, 0.0)) else it },
        colors = if (type == ChartType.Pie) colors.withColorInserted(index, count) else colors,
    )
}

/** This chart without the category at [index] and its values. The last category stays. */
internal fun ChartPayload.withCategoryDeleted(index: Int): ChartPayload {
    val count = categories.size
    if (index !in categories.indices || count == 1) return this
    return copy(
        categories = categories.removing(index),
        series = series.map { it.copy(values = it.values.removing(index)) },
        colors = if (type == ChartType.Pie) colors.withColorRemoved(index, count) else colors,
    )
}

/** This chart with a new series at [index], with the value 0 for each category. */
internal fun ChartPayload.withSeriesInserted(index: Int): ChartPayload {
    val count = series.size
    if (index !in 0..count) return this
    val name = newName("Series", series.map { it.name })
    return copy(
        series = series.inserting(index, ChartSeries(name, List(categories.size) { 0.0 })),
        colors = if (type == ChartType.Pie) colors else colors.withColorInserted(index, count),
    )
}

/** This chart without the series at [index]. The last series stays. */
internal fun ChartPayload.withSeriesDeleted(index: Int): ChartPayload {
    val count = series.size
    if (index !in series.indices || count == 1) return this
    return copy(series = series.removing(index), colors = if (type == ChartType.Pie) colors else colors.withColorRemoved(index, count))
}

/** `[word] 4` for the fourth item, or the next number that no item has: a change animation pairs items by name. */
private fun newName(word: String, names: List<String>): String =
    generateSequence(names.size + 1) { it + 1 }.map { "$word $it" }.first { it !in names }

/** The colours for [count] items, one each. The drawing starts again at the first colour after the last one. */
private fun List<String>.oneEach(count: Int): List<String> = if (size >= count) this else List(count) { this[it % size] }

/** This list when its colours, used again from the start, give [wanted]; otherwise [wanted]. */
private fun List<String>.unlessSame(wanted: List<String>): List<String> =
    if (size < wanted.size && wanted == wanted.indices.map { this[it % size] }) this else wanted

/** These colours for one item less than [count], so that each other item keeps its colour. */
private fun List<String>.withColorRemoved(index: Int, count: Int): List<String> =
    if (isEmpty()) this else unlessSame(oneEach(count).removing(index))

/**
 * These colours for one item more than [count], so that each other item keeps its colour. The new item takes
 * a colour that the list has left over, or else the first default chart colour that is not in the list.
 */
private fun List<String>.withColorInserted(index: Int, count: Int): List<String> {
    if (isEmpty()) return this
    if (size > count) return removing(count).inserting(index, this[count])
    if (size < count) {
        val repeated = oneEach(count).inserting(index, this[index % size])
        if (unlessSame(repeated) == this) return this
    }
    val color = DefaultChartColors.firstOrNull { it !in this } ?: DefaultChartColors[count % DefaultChartColors.size]
    return oneEach(count).inserting(index, color)
}

/** The theme colours that a chart without `colors` uses, in this order. */
private val DefaultChartColors = listOf("accent", "secondary", "positive", "warning", "danger", "mutedInk")

private fun List<Double>.filledTo(size: Int): List<Double> = if (this.size >= size) this else this + List(size - this.size) { 0.0 }

/** This chart with new categories at the end until it has [count]. */
internal fun ChartPayload.withCategoriesUpTo(count: Int): ChartPayload {
    var chart = this
    while (chart.categories.size < count) chart = chart.withCategoryInserted(chart.categories.size)
    return chart
}

private fun ChartPayload.withSeriesUpTo(count: Int): ChartPayload {
    var chart = this
    while (chart.series.size < count) chart = chart.withSeriesInserted(chart.series.size)
    return chart
}

/**
 * This chart with [cells] written from [row], [column] of [dataRows] to the right and down. It grows when they
 * do not fit. An empty name, and a value that is no number, change nothing: an old value stays, and a new one is 0.
 */
internal fun ChartPayload.withPastedCells(row: Int, column: Int, cells: List<List<String>>): ChartPayload {
    if (cells.isEmpty() || row !in 0..categories.size || column !in 0..series.size) return this
    val grown = withCategoriesUpTo(row + cells.size - 1).withSeriesUpTo(column + cells.maxOf { it.size } - 1)
    val numbersIn = PastedNumbers(cells)
    fun pasted(r: Int, c: Int): String? = cells.getOrNull(r - row)?.getOrNull(c - column)?.takeIf { it.isNotBlank() }
    return grown.copy(
        categories = grown.categories.mapIndexed { index, name -> pasted(index + 1, 0) ?: name },
        series = grown.series.mapIndexed { index, one ->
            val numbers = grown.categories.indices.map { category -> pasted(category + 1, index + 1)?.let(numbersIn::parse) }
            val values = one.values.filledTo(numbers.indexOfLast { it != null } + 1)
            ChartSeries(pasted(0, index + 1) ?: one.name, values.mapIndexed { i, value -> numbers.getOrNull(i) ?: value })
        },
    )
}

/**
 * Where [cells] go when they are pasted at [cell]. Cells from a spreadsheet can have their own row of names,
 * column of categories and corner. The corner of the grid takes no focus, so a person pastes them next to it,
 * and they go one cell up or to the left. This is sure when the pasted corner is empty, or when a text would
 * otherwise go where a number belongs.
 */
internal fun chartPasteStart(cell: GridCell, cells: List<List<String>>): GridCell {
    val isNextToCorner = (cell.row == 0 && cell.column == 1) || (cell.row == 1 && cell.column == 0)
    if (!isNextToCorner || cells.size < 2 || cells.maxOf { it.size } < 2) return cell
    val numbersIn = PastedNumbers(cells)
    fun isText(text: String) = text.isNotBlank() && numbersIn.parse(text) == null
    val hasCorner = cells.first().firstOrNull().isNullOrBlank() ||
        if (cell.row == 0) cells.drop(1).any { isText(it.firstOrNull().orEmpty()) } else cells.first().drop(1).any(::isText)
    return if (hasCorner) GridCell(0, 0) else cell
}

/**
 * An edit of a chart's data in two parts: [rows] inserts or deletes categories, and with them a value in each
 * series, and [cells] changes the rest. [withChartEdit] needs the parts for a build that shows other series
 * with the same categories, or the other way round.
 */
internal class ChartEdit(
    val rows: (ChartPayload) -> ChartPayload = { it },
    val cells: (ChartPayload) -> ChartPayload = { it },
) {
    fun applyTo(chart: ChartPayload): ChartPayload = cells(rows(chart))
}

/**
 * [node] with [edit] made to its chart on [beat], or, with [allBuilds], on every build that shows the same
 * data. A `change` can replace the series and the categories separately, each as a whole list:
 *
 * - A build that shows other series and other categories keeps them, and its colours.
 * - A build that shares only one of the two lists gets the edits of that list. A new or a deleted category
 *   also changes its other list, so each value stays with its category.
 */
internal fun withChartEdit(node: NodeSpec, beat: Int, allBuilds: Boolean, anchorBeats: Set<Int>, edit: ChartEdit): NodeSpec {
    val shownSeries = ChartListSource(node, "series", beat)
    val shownCategories = ChartListSource(node, "categories", beat)
    val firstBeat = if (allBuilds) minOf(shownSeries.beat, shownCategories.beat) else beat
    val laterChanges = node.changesAfter(firstBeat).iterator()
    // The changes that are over at the build that is edited now.
    val over = node.builds.indices.filterTo(HashSet()) { node.builds[it] is Build.Change && node.builds[it].beat <= firstBeat }
    return editEachBuild(node, anchorBeats, firstBeat) { was, now, isFirst ->
        if (!isFirst) over += laterChanges.next()
        val before = was.chart
        val current = now.chart
        if (before == null || current == null) return@editEachBuild null
        val sharesSeries = shownSeries.isShownAfter(over)
        val sharesCategories = shownCategories.isShownAfter(over)
        val after = when {
            sharesSeries && sharesCategories -> edit.applyTo(before)
            sharesSeries -> edit.applyTo(before).copy(categories = edit.rows(before).categories)
            sharesCategories -> edit.rows(before).copy(categories = edit.applyTo(before).categories)
            else -> before
        }
        chartPatch(current, after)
    }
}

/** Where the list [field] of the chart of [node] comes from on [shownBeat]: the element itself, or a `change`. */
private class ChartListSource(node: NodeSpec, field: String, shownBeat: Int) {
    private val changes: List<Int> = node.builds.indices.filter { index ->
        val build = node.builds[index]
        build is Build.Change && jsonPathValue(build.set, listOf("chart", field)) != null
    }
    private val shown: Int = changes.count { node.builds[it].beat <= shownBeat }

    /** The build step that sets the list, or 0 for the element itself. */
    val beat: Int = changes.map { node.builds[it].beat }.filter { it <= shownBeat }.maxOrNull() ?: 0

    /** Whether the same list shows after the changes with the indices [over]. */
    fun isShownAfter(over: Set<Int>): Boolean = changes.count { it in over } == shown
}

/** The merge patch that turns the data and colours of [from] into those of [to], or `null` when they are the same. */
internal fun chartPatch(from: ChartPayload, to: ChartPayload): JsonObject? {
    val changes = buildJsonObject {
        if (from.categories != to.categories) put("categories", JsonArray(to.categories.map(::JsonPrimitive)))
        if (from.series != to.series) put("series", Json.encodeToJsonElement(ListSerializer(ChartSeries.serializer()), to.series))
        if (from.colors != to.colors) put("colors", JsonArray(to.colors.map(::JsonPrimitive)))
    }
    return if (changes.isEmpty()) null else JsonObject(mapOf("chart" to changes))
}

package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntRect
import dev.sebastiano.ciacola.document.TableAlign
import dev.sebastiano.ciacola.document.TableChange
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.effects.v2.LayerState
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.lerp as lerpColor

/** How far, in px, two layouts of one text may differ and still count as the same lines at another size. */
private const val SAME_LINES_TOLERANCE = 2f

private fun lerpFloat(from: Float, to: Float, share: Float): Float = if (from == to) from else from + (to - from) * share

/** What a cell looks like at one end of a change. [row] and [column] are its place in that table. */
private class TableCellEnd(table: TablePayload, look: TableLook, val row: Int, val column: Int) {
    val text: String = table.cell(row, column)
    val isHeader: Boolean = table.isHeader(row, column)
    val fill: Color = look.fillOf(isHeader, table.isBanded(row))
    val align: TableAlign = table.columnAlign.getOrNull(column) ?: TableAlign.Start
    val bottomRule: Float = table.bottomRule(row)
    val endRule: Float = table.endRule(column)
    val style = (if (isHeader) look.headerText else look.text).copy(textAlign = align.textAlign)
}

/**
 * A cell of a table that changes: the cell in line [rowLine] and [columnLine] of the drawn grid.
 * [before] is `null` for a cell that fades in, and [after] for a cell that fades out.
 */
internal class ChangingTableCell private constructor(
    val rowLine: Int,
    val columnLine: Int,
    private val before: TableCellEnd?,
    private val after: TableCellEnd?,
) {
    private var beforeText: CellText? = null
    private var afterText: CellText? = null

    /** True when the text stays and breaks into the same lines, so [afterText] at another size is [beforeText]. */
    private var isOneDrawing = false

    /** Added to the place of [afterText] when the change starts, so it is exactly where [beforeText] rests. */
    private var startShift = Offset.Zero

    val isTwoSided: Boolean get() = before != null && after != null

    /** How visible a cell is that only one end has. */
    fun fade(share: Float): Float = if (before == null) share else 1f - share

    /** The layer that a build by row, column or cell gives this cell. It follows the cell from its old place to its new one. */
    fun layer(layers: TableCellLayer, share: Float): LayerState {
        val from = before?.let { layers.layer(it.row, it.column) }
        val to = after?.takeIf { before == null || it.row != before.row || it.column != before.column }?.let { layers.layer(it.row, it.column) }
        if (from == null || to == null || from == to) return from ?: to ?: LayerState.Identity
        return when {
            from.alpha <= 0f -> to.copy(alpha = to.alpha * share)
            to.alpha <= 0f -> from.copy(alpha = from.alpha * (1f - share))
            else -> (if (share < 0.5f) from else to).copy(alpha = lerpFloat(from.alpha, to.alpha, share))
        }
    }

    fun measure(measurer: TextMeasurer, from: TableEndGeometry, to: TableEndGeometry) {
        beforeText = before?.let { CellText.of(it, measurer, from) }
        afterText = after?.let { CellText.of(it, measurer, to) }
        val a = beforeText
        val b = afterText
        isOneDrawing = false
        if (a != null && b != null && before?.text == after?.text && before?.isHeader == after?.isHeader && a.hasSameLinesAs(b)) {
            isOneDrawing = true
            val scale = a.textSize / b.textSize
            val unshifted = b.place(a.cellWidth, a.cellHeight, from.padding, scale)
            startShift = Offset(
                x = from.padding + a.layout.getLineLeft(0) - scale * b.layout.getLineLeft(0) - unshifted.x,
                y = a.restTop - unshifted.y,
            )
        }
    }

    /** Draws the cell in a box whose fill is whole pixels. The text follows the exact place [offset] and [cell] size. */
    fun DrawScope.draw(share: Float, offset: Offset, cell: Size, look: TableChangeLook) {
        val fill = if (before != null && after != null) mixFill(before.fill, after.fill, share) else (before ?: after)!!.fill
        if (fill.alpha > 0f) drawRect(fill)
        val bottomRule = lerpFloat((before ?: after)!!.bottomRule, (after ?: before)!!.bottomRule, share)
        val endRule = lerpFloat((before ?: after)!!.endRule, (after ?: before)!!.endRule, share)
        if (bottomRule > 0f) drawRect(look.line, topLeft = Offset(0f, size.height - bottomRule), size = Size(size.width, bottomRule))
        if (endRule > 0f) drawRect(look.line, topLeft = Offset(size.width - endRule, 0f), size = Size(endRule, size.height))

        val old = beforeText
        val new = afterText
        fun DrawScope.text(text: CellText, alpha: Float, shift: Offset = Offset(0f, text.restShift), blendMode: BlendMode = BlendMode.SrcOver) {
            val scale = look.textSize / text.textSize
            val color = look.text.copy(alpha = look.text.alpha * alpha)
            val place = text.place(cell.width, cell.height, look.padding, scale) + offset + shift
            drawLayout(text.layout, scale, color, place, blendMode)
        }
        when {
            old == null && new == null -> Unit
            // A cell that only one end has fades as a whole, in its layer.
            !isTwoSided -> text((old ?: new)!!, alpha = 1f)
            old == null -> text(new!!, alpha = share)
            new == null -> text(old, alpha = 1f - share)
            isOneDrawing -> text(new, alpha = 1f, shift = Offset(startShift.x * (1f - share), lerpFloat(startShift.y, new.restShift, share)))
            before!!.text != after!!.text -> {
                text(old, alpha = 1f - share)
                text(new, alpha = share)
            }
            // The words stay but break into other lines. Two sets of lines on top of each other are hard to read, so they swap.
            before.isHeader == after.isHeader -> text(if (share < 0.5f) old else new, alpha = 1f)
            // The same words, regular and bold. Adding them up keeps what they share solid.
            else -> {
                val canvas = drawContext.canvas
                canvas.saveLayer(Rect(Offset.Zero, size), Paint())
                text(old, alpha = 1f - share)
                text(new, alpha = share, blendMode = BlendMode.Plus)
                canvas.restore()
            }
        }
    }

    private fun DrawScope.drawLayout(layout: TextLayoutResult, zoom: Float, color: Color, place: Offset, blendMode: BlendMode) {
        fun DrawScope.paint() = withTransform({
            translate(place.x, place.y)
            scale(zoom, zoom, Offset.Zero)
        }) { drawText(layout, color = color, blendMode = blendMode) }
        val right = place.x + layout.size.width * zoom
        val bottom = place.y + layout.size.height * zoom
        // At rest, text fits its cell or ends with an ellipsis. On the way it can be larger than the cell.
        val fits = place.x >= -1f && place.y >= -1f && right <= size.width + 1f && bottom <= size.height + 1f
        if (fits) paint() else clipRect { paint() }
    }

    companion object {
        /** The cell in [rowLine] and [columnLine], or `null` when neither end has it (a new row in a column that goes away). */
        fun of(scene: TableChangeScene, rowLine: Int, columnLine: Int): ChangingTableCell? {
            val row = scene.rows[rowLine]
            val column = scene.columns[columnLine]
            fun end(table: TablePayload, look: TableLook, i: Int?, j: Int?) = if (i == null || j == null) null else TableCellEnd(table, look, i, j)
            val before = end(scene.change.from, scene.fromLook, row.from, column.from)
            val after = end(scene.change.to, scene.toLook, row.to, column.to)
            return if (before == null && after == null) null else ChangingTableCell(rowLine, columnLine, before, after)
        }
    }

    /** The text of a cell as it is laid out at rest at one end, in a cell of [cellWidth] by [cellHeight]. */
    private class CellText(val layout: TextLayoutResult, val textSize: Float, val align: TableAlign, val cellWidth: Float, val cellHeight: Float) {
        private val centredTop = (cellHeight - layout.size.height) / 2f

        /** The top of the text at rest: a whole pixel, as `Box` places it. */
        val restTop: Float = centredTop.roundToInt().toFloat()
        val restShift: Float = restTop - centredTop

        /** Where the text starts in a cell of [width] by [height] when it is drawn at [scale]. */
        fun place(width: Float, height: Float, padding: Float, scale: Float): Offset {
            val room = width - 2 * padding - layout.size.width * scale
            val share = when (align) {
                TableAlign.Start -> 0f
                TableAlign.Center -> 0.5f
                TableAlign.End -> 1f
            }
            return Offset(padding + room * share, (height - layout.size.height * scale) / 2f)
        }

        fun hasSameLinesAs(other: CellText): Boolean {
            if (layout.lineCount != other.layout.lineCount) return false
            val scale = textSize / other.textSize
            fun leftShift(line: Int) = layout.getLineLeft(line) - scale * other.layout.getLineLeft(line)
            fun width(text: TextLayoutResult, line: Int) = text.getLineRight(line) - text.getLineLeft(line)
            return (0 until layout.lineCount).all { line ->
                val width = width(layout, line)
                layout.getLineEnd(line, visibleEnd = true) == other.layout.getLineEnd(line, visibleEnd = true) &&
                    layout.isLineEllipsized(line) == other.layout.isLineEllipsized(line) &&
                    abs(leftShift(line) - leftShift(0)) <= SAME_LINES_TOLERANCE &&
                    abs(width - scale * width(other.layout, line)) <= SAME_LINES_TOLERANCE + width * 0.01f
            }
        }

        companion object {
            fun of(end: TableCellEnd, measurer: TextMeasurer, geometry: TableEndGeometry): CellText? {
                if (end.text.isEmpty()) return null
                val width = geometry.widths[end.column]
                val height = geometry.heights[end.row]
                val room = (width - 2 * geometry.padding.roundToInt()).coerceAtLeast(0)
                val layout = measurer.measure(
                    text = end.text,
                    style = end.style,
                    overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(minWidth = room, maxWidth = room, maxHeight = height.coerceAtLeast(0)),
                )
                return CellText(layout, geometry.textSize, end.align, width.toFloat(), height.toFloat())
            }
        }
    }
}

/** The sizes of a table at rest at one end of a change, in px. */
internal class TableEndGeometry(val widths: IntArray, val heights: IntArray, val padding: Float, val textSize: Float)

/** What every cell of a table shares at one moment of a change. */
internal class TableChangeLook(val text: Color, val line: Color, val textSize: Float, val padding: Float)

/**
 * A table between the two ends of a `change` build. It pairs the rows and columns once
 * ([matchTableRows]), and lays the text out once for each end. A frame then only mixes numbers and
 * colours, and draws the text at the size between both.
 */
internal class TableChangeScene(val change: TableChange, val fromLook: TableLook, val toLook: TableLook, private val measurer: TextMeasurer) {
    val rows: List<TableLine> = matchTableRows(change.from, change.to)
    val columns: List<TableLine> = matchTableColumns(change.from, change.to, rows)
    val cells: List<ChangingTableCell> = rows.indices.flatMap { i -> columns.indices.mapNotNull { j -> ChangingTableCell.of(this, i, j) } }

    // The edges of the drawn rows and columns at each end, in the size that the node has now.
    private var fromX = IntArray(0)
    private var toX = IntArray(0)
    private var fromY = IntArray(0)
    private var toY = IntArray(0)
    private var edgesOf: Constraints? = null
    private var measuredFor: List<Int>? = null

    private val changesSize = change.fromFrame?.w != change.toFrame?.w || change.fromFrame?.h != change.toFrame?.h

    /** Lays out the table for a node of [width] by [height]. Returns the share to place the cells at: [share] is read only when they move. */
    fun layout(width: Int, height: Int, share: () -> Float): Float {
        val now = Constraints.fixed(width, height)
        if (edgesOf != now) {
            edgesOf = now
            fromX = edges(columns.map { it.from }, tableColumnWidths(change.from, width))
            toX = edges(columns.map { it.to }, tableColumnWidths(change.to, width))
            fromY = edges(rows.map { it.from }, tableRowHeights(change.from.rows.size, height))
            toY = edges(rows.map { it.to }, tableRowHeights(change.to.rows.size, height))
        }
        val at = if (changesSize || !fromX.contentEquals(toX) || !fromY.contentEquals(toY)) share() else 1f
        val (fromWidth, toWidth) = restLengths(width, change.fromFrame?.w, change.toFrame?.w, at)
        val (fromHeight, toHeight) = restLengths(height, change.fromFrame?.h, change.toFrame?.h, at)
        val sizes = listOf(fromWidth, fromHeight, toWidth, toHeight)
        if (measuredFor != sizes) {
            measuredFor = sizes
            val from = geometry(change.from, fromLook, fromWidth, fromHeight)
            val to = geometry(change.to, toLook, toWidth, toHeight)
            for (cell in cells) cell.measure(measurer, from, to)
        }
        return at
    }

    /** The box of [cell], in whole pixels, so there are no thin lines between the fills of two cells. */
    fun bounds(cell: ChangingTableCell, share: Float): IntRect = IntRect(
        left = edge(fromX, toX, cell.columnLine, share).roundToInt(),
        top = edge(fromY, toY, cell.rowLine, share).roundToInt(),
        right = edge(fromX, toX, cell.columnLine + 1, share).roundToInt(),
        bottom = edge(fromY, toY, cell.rowLine + 1, share).roundToInt(),
    )

    fun DrawScope.draw(cell: ChangingTableCell, share: Float) {
        val left = edge(fromX, toX, cell.columnLine, share)
        val top = edge(fromY, toY, cell.rowLine, share)
        val exact = Size(edge(fromX, toX, cell.columnLine + 1, share) - left, edge(fromY, toY, cell.rowLine + 1, share) - top)
        val look = TableChangeLook(
            text = lerpColor(fromLook.text.color, toLook.text.color, share),
            line = lerpColor(fromLook.line, toLook.line, share),
            textSize = lerpFloat(change.from.drawnTextSize.toFloat(), change.to.drawnTextSize.toFloat(), share),
            padding = lerpFloat(fromLook.padding.roundToInt().toFloat(), toLook.padding.roundToInt().toFloat(), share),
        )
        with(cell) { draw(share, Offset(left - left.roundToInt(), top - top.roundToInt()), exact, look) }
    }

    private fun edge(from: IntArray, to: IntArray, line: Int, share: Float): Float = lerpFloat(from[line].toFloat(), to[line].toFloat(), share)

    private fun geometry(table: TablePayload, look: TableLook, width: Int, height: Int) = TableEndGeometry(
        widths = tableColumnWidths(table, width),
        heights = tableRowHeights(table.rows.size, height),
        padding = look.padding.roundToInt().toFloat(),
        textSize = table.drawnTextSize.toFloat(),
    )

    /** The start of each line and the end of the last one. A line that this end does not have ([indices] has `null`) takes no room. */
    private fun edges(indices: List<Int?>, lengths: IntArray): IntArray {
        val edges = IntArray(indices.size + 1)
        indices.forEachIndexed { k, index -> edges[k + 1] = edges[k] + if (index == null) 0 else lengths[index] }
        return edges
    }

    /**
     * The length of the node at both ends, when it has [now] at [share]. When its container and not its
     * frame sets the size, the ends are not known, so the text is laid out for the size it has now.
     */
    private fun restLengths(now: Int, from: Double?, to: Double?, share: Float): Pair<Int, Int> {
        if (from == null || to == null || from == to || abs(from + (to - from) * share - now) > 1.0) return now to now
        return from.roundToInt() to to.roundToInt()
    }
}

/** Mixes two fills. No fill is the other colour at zero opacity, so it does not pass through grey. */
private fun mixFill(from: Color, to: Color, share: Float): Color = when {
    from == to -> from
    from.alpha <= 0f -> to.copy(alpha = to.alpha * share)
    to.alpha <= 0f -> from.copy(alpha = from.alpha * (1f - share))
    else -> lerpColor(from, to, share)
}

/** Draws [scene] at [share], which is read only in layout, in layers and in draw: the cells are composed once per build. */
@Composable
internal fun TableChangeGrid(scene: TableChangeScene, share: () -> Float, modifier: Modifier, cellLayer: TableCellLayer? = null) {
    Layout(
        modifier = modifier,
        content = {
            for (cell in scene.cells) {
                val pieces = if (cellLayer == null) Modifier else Modifier.applyDocumentLayerState { cell.layer(cellLayer, share()) }
                val fade = if (cell.isTwoSided) Modifier else Modifier.graphicsLayer { alpha = cell.fade(share()) }
                Box(pieces.then(fade).drawBehind { with(scene) { draw(cell, share()) } })
            }
        },
    ) { measurables, constraints ->
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else constraints.minHeight
        val at = scene.layout(width, height, share)
        val bounds = scene.cells.map { scene.bounds(it, at) }
        val placeables = measurables.mapIndexed { k, m ->
            m.measure(Constraints.fixed(bounds[k].width.coerceAtLeast(0), bounds[k].height.coerceAtLeast(0)))
        }
        layout(width, height) {
            placeables.forEachIndexed { k, placeable -> placeable.place(bounds[k].left, bounds[k].top) }
        }
    }
}

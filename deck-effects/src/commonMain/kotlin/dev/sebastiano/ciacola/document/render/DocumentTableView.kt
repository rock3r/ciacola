package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.TableAlign
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.effects.v2.LayerState
import dev.sebastiano.ciacola.effects.v2.StageTravel
import dev.sebastiano.ciacola.theme.DeckTheme
import kotlin.math.roundToInt

/** Rule width between rows, in slide units; the rules after the headers are twice as thick. */
private const val RULE_WIDTH = 2f

/** Horizontal cell padding, as a fraction of the text size. */
private const val CELL_PADDING = 0.4f

/** The resolved look of a table: every colour, the text styles and the rule width. */
@Immutable
internal data class TableLook(
    val text: TextStyle,
    val headerText: TextStyle,
    val headerFill: Color,
    val bandFill: Color,
    val line: Color,
    val padding: Float,
) {
    fun fillOf(isHeader: Boolean, isBanded: Boolean): Color = when {
        isHeader -> headerFill
        isBanded -> bandFill
        else -> Color.Transparent
    }
}

/** The text size in slide units. A size that is not a positive number counts as not set. */
internal val TablePayload.drawnTextSize: Double
    get() = textSize?.takeIf { it.isFinite() && it > 0.0 } ?: TablePayload.DEFAULT_TEXT_SIZE

/** Whether [row] is one of the body rows that `banded` fills. */
internal fun TablePayload.isBanded(row: Int): Boolean {
    val bodyRow = row - headerRows.coerceIn(0, rows.size)
    return banded && bodyRow >= 0 && bodyRow % 2 == 1
}

/** The width of the rule below [row]: none below the last one, and a thick one below the header rows. */
internal fun TablePayload.bottomRule(row: Int): Float = when (row) {
    rows.size - 1 -> 0f
    headerRows.coerceIn(0, rows.size) - 1 -> RULE_WIDTH * 2
    else -> RULE_WIDTH
}

/** The width of the rule after [column]: only the last header column has one, unless the table ends there. */
internal fun TablePayload.endRule(column: Int): Float {
    val columns = columnCount
    return if (column == headerColumns.coerceIn(0, columns) - 1 && column < columns - 1) RULE_WIDTH * 2 else 0f
}

internal val TableAlign.textAlign: TextAlign
    get() = when (this) {
        TableAlign.Start -> TextAlign.Start
        TableAlign.Center -> TextAlign.Center
        TableAlign.End -> TextAlign.End
    }

/**
 * The look of [table] in [theme]: every colour defaults to a theme role (text `foreground`, header
 * `surface`, bands `surface` at half opacity, rules `border`), so the table follows light and dark
 * themes and palette changes. Text sizes are in slide units, which are layout pixels on the stage.
 * The font is the theme's `body` font ([inBodyRoleFont]), at Normal weight and at Bold in headers.
 */
internal fun tableLook(table: TablePayload, theme: DeckTheme, colors: DocumentColorResolver, density: Density): TableLook {
    val c = theme.colors
    // The defaults go through the resolver too, so a slide palette replaces them.
    val foreground = colors.resolveToken("foreground") ?: c.foreground
    val surface = colors.resolveToken("surface") ?: c.surface
    val border = colors.resolveToken("border") ?: c.border
    val textColor = colors.resolve(table.textColor, foreground)
    val size = table.drawnTextSize
    // Slide units are layout pixels: divide by density and font scale so the text is `size` px
    // and one line is `size * LINE_HEIGHT_FACTOR` px on every display.
    val unit = density.density * density.fontScale
    val base = theme.defaultContentTextStyle().merge(
        TextStyle(
            color = textColor,
            fontSize = (size / unit).sp,
            lineHeight = (size * TablePayload.LINE_HEIGHT_FACTOR / unit).sp,
        ),
    )
    return TableLook(
        text = colors.inBodyRoleFont(base.copy(fontWeight = FontWeight.Normal)),
        headerText = colors.inBodyRoleFont(base.copy(fontWeight = FontWeight.Bold)),
        headerFill = colors.resolve(table.headerFill, surface),
        bandFill = colors.resolve(table.bandFill, surface.copy(alpha = surface.alpha * 0.5f)),
        line = colors.resolve(table.lineColor, border),
        padding = (size * CELL_PADDING).toFloat(),
    )
}

/** Column widths in px for [width]: [TablePayload.columnWidths] as weights, invalid ones as `1`. */
internal fun tableColumnWidths(table: TablePayload, width: Int): IntArray {
    val n = table.columnCount
    if (n == 0) return IntArray(0)
    val weights = DoubleArray(n) { j -> table.columnWidths.getOrNull(j)?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0 }
    val total = weights.sum()
    // Whole pixels that add up to the width exactly, so the grid never drifts or leaves a gap.
    var start = 0
    var acc = 0.0
    return IntArray(n) { j ->
        acc += weights[j]
        val end = if (j == n - 1) width else (width * acc / total).roundToInt()
        (end - start).also { start = end }
    }
}

/** Row heights in px for [height]: equal rows, in whole pixels that add up to the height. */
internal fun tableRowHeights(rows: Int, height: Int): IntArray {
    if (rows == 0) return IntArray(0)
    var start = 0
    return IntArray(rows) { i ->
        val end = if (i == rows - 1) height else (height.toLong() * (i + 1) / rows).toInt()
        (end - start).also { start = end }
    }
}

/**
 * Draws a `table` node: a grid of cells inside the node's frame, each with its fill, its rule and
 * its text. Cell text uses the deck's text drawing (so PDF export keeps it as text). Only a
 * [payloadProvider] reads the clock, so a table at rest never recomposes.
 *
 * While a `change` build animates the table, its payload has a [TablePayload.blend] and
 * [TableChangeGrid] draws it. That composes once when the change starts and once when it ends.
 *
 * A build `by: row`, `column` or `cell` gives each cell the layer of its piece
 * ([tablePieceLayers]). Cells read the clock in their layer only, so a build does not recompose
 * the table on each frame. [resolvedNodeProvider] gives the node as its evaluator resolves it, after
 * every `change` before now: piece effects take their bounds from it. Without it they use [rawNode].
 */
@Composable
internal fun DocumentTablePayloadView(
    rawNode: NodeSpec,
    payload: TablePayload,
    ctx: DocumentNodeRenderContext,
    modifier: Modifier,
    payloadProvider: (() -> TablePayload)? = null,
    resolvedNodeProvider: (() -> NodeSpec)? = null,
    stageTravelProvider: (() -> StageTravel?)? = null,
) {
    val density = LocalDensity.current
    // During a `change` that sets `table`, the live payload has a new share on every frame. These states
    // leave the share out, so they recompose only when a change starts or ends.
    val live by remember(payload, payloadProvider) {
        derivedStateOf { (payloadProvider?.invoke() ?: payload).let { it.blend?.change?.to ?: it } }
    }
    val change by remember(payloadProvider) { derivedStateOf { payloadProvider?.invoke()?.blend?.change } }
    val look = remember(live, ctx.theme, ctx.colorResolver, density) { tableLook(live, ctx.theme, ctx.colorResolver, density) }
    val layers = remember(
        rawNode,
        ctx.slide,
        ctx.structuralClock.segment,
        ctx.beatIndex,
        ctx.segmentPlan,
        ctx.reducedMotion,
        ctx.resolveNodeAfterBuild,
        ctx.stageSize,
        ctx.colorResolver,
        density.density,
        resolvedNodeProvider,
        stageTravelProvider,
    ) { tablePieceLayers(rawNode, ctx, density.density, resolvedNodeProvider ?: { rawNode }, stageTravelProvider ?: { null }) }
    val cellLayer = remember(layers, ctx.clockProvider) {
        layers?.let { l -> TableCellLayer { row, column -> l.layer(row, column, ctx.clockProvider().t) } }
    }
    val gridModifier = modifier.testTag("doc-table-${rawNode.id}")
    val playing = change
    if (playing == null || payloadProvider == null) {
        TableGrid(live, look, gridModifier, cellLayer)
        return
    }
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val scene = remember(playing, look, ctx.theme, ctx.colorResolver, density, measurer) {
        TableChangeScene(playing, tableLook(playing.from, ctx.theme, ctx.colorResolver, density), look, measurer)
    }
    // Without a blend the change has just ended, at one of its ends.
    val share = { payloadProvider().let { it.blend?.share ?: if (it == playing.from) 0f else 1f } }
    // A new scene has other cells, so the ones of the change before it are not kept.
    key(scene) { TableChangeGrid(scene, share, gridModifier, cellLayer) }
}

/** The layer of the cell at a row and column, read when the cell draws. */
internal fun interface TableCellLayer {
    fun layer(row: Int, column: Int): LayerState
}

@Composable
internal fun TableGrid(table: TablePayload, look: TableLook, modifier: Modifier, cellLayer: TableCellLayer? = null) {
    val rows = table.rows.size
    val columns = table.columnCount
    if (rows == 0 || columns == 0) return
    val endRules = FloatArray(columns) { table.endRule(it) }
    val paddingDp = with(LocalDensity.current) { look.padding.toDp() }
    Layout(
        modifier = modifier,
        content = {
            for (i in 0 until rows) {
                val banded = table.isBanded(i)
                for (j in 0 until columns) {
                    TableCell(
                        text = table.cell(i, j),
                        header = table.isHeader(i, j),
                        banded = banded,
                        align = table.columnAlign.getOrNull(j) ?: TableAlign.Start,
                        bottomRule = table.bottomRule(i),
                        endRule = endRules[j],
                        look = look,
                        padding = paddingDp,
                        modifier = if (cellLayer == null) Modifier else Modifier.applyDocumentLayerState { cellLayer.layer(i, j) },
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else constraints.minHeight
        val widths = tableColumnWidths(table, width)
        val heights = tableRowHeights(rows, height)
        val placeables = measurables.mapIndexed { k, m ->
            m.measure(Constraints.fixed(widths[k % columns].coerceAtLeast(0), heights[k / columns].coerceAtLeast(0)))
        }
        layout(width, height) {
            var y = 0
            for (i in 0 until rows) {
                var x = 0
                for (j in 0 until columns) {
                    placeables[i * columns + j].place(x, y)
                    x += widths[j]
                }
                y += heights[i]
            }
        }
    }
}

@Composable
private fun TableCell(
    text: String,
    header: Boolean,
    banded: Boolean,
    align: TableAlign,
    bottomRule: Float,
    endRule: Float,
    look: TableLook,
    padding: androidx.compose.ui.unit.Dp,
    modifier: Modifier,
) {
    val fill = look.fillOf(header, banded)
    Box(
        contentAlignment = when (align) {
            TableAlign.Start -> Alignment.CenterStart
            TableAlign.Center -> Alignment.Center
            TableAlign.End -> Alignment.CenterEnd
        },
        modifier = modifier.drawBehind {
            if (fill.alpha > 0f) drawRect(fill)
            if (bottomRule > 0f) drawRect(look.line, topLeft = Offset(0f, size.height - bottomRule), size = Size(size.width, bottomRule))
            if (endRule > 0f) drawRect(look.line, topLeft = Offset(size.width - endRule, 0f), size = Size(endRule, size.height))
        },
    ) {
        if (text.isNotEmpty()) {
            BasicText(
                text = text,
                style = (if (header) look.headerText else look.text).copy(textAlign = align.textAlign),
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(horizontal = padding.coerceAtLeast(0.dp)),
            )
        }
    }
}

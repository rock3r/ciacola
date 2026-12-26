package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.tableColumnWidths
import dev.sebastiano.ciacola.document.render.tableRowHeights
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.theme.contrastRatio
import kotlin.math.roundToInt

/** The size of the cell text of this table in slide units, as the stage draws it. */
internal val TablePayload.drawnTextSize: Double
    get() = textSize?.takeIf { it.isFinite() && it > 0.0 } ?: TablePayload.DEFAULT_TEXT_SIZE

/** Whether a cell of this table has text. */
internal val TablePayload.hasText: Boolean get() = rows.any { row -> row.any { it.isNotBlank() } }

/** The [contrast] of the text that is hardest to read in a table, measured in the way that [note] says. */
internal data class TableContrast(val contrast: Float, val required: Float, val source: DocumentLintSource, val note: String)

/**
 * Compares the text of a table with what is behind it: the fill of its cell, and the slide or the elements
 * under the table where that fill lets them through. The table has the colors that the stage gives it.
 */
internal class DocumentTableTextLint(
    private val entry: LaidOutNode,
    private val table: TablePayload,
    private val slide: SlideSpec,
    private val document: DeckDocument,
    private val theme: DeckThemeSpec,
) {
    private class CellText(val area: Rect, val fill: Color, val required: Float)

    private val palette = slide.palette?.let { document.palettes[it] }
    private val foreground = color(table.textColor) ?: DocumentDeckLintLayout.themeForeground(slide, document, theme)
    private val cells = textCells()

    /** Whether a color of the text can be seen. A table without such text has nothing to compare. */
    val hasVisibleText: Boolean = cells.isNotEmpty() && foreground.alpha > 0.05f

    /**
     * How the check of a text at the place of the table would find its background: from the colors in the
     * deck, or from a picture of the slide.
     */
    fun backdrop(laidOut: List<LaidOutNode>): StaticContrastDecision {
        val asText = entry.node.copy(table = null, text = TextPayload(value = RichTextValue.Plain("table"), color = "#FFFFFF"))
        return DocumentDeckLintLayout.evaluateStaticContrast(entry.copy(node = asText), laidOut, slide, document, theme)
    }

    fun over(background: Color): TableContrast =
        checkNotNull(worst(DocumentLintSource.StaticContrast, "static analytical contrast") { cell -> ratio(cell, background) })

    /** The contrast over [picture], a picture of the slide without the table, or `null` when no cell is in it. */
    fun over(picture: StagePixelBuffer, renderer: DocumentDeckLintBackdropRenderer, reason: String): TableContrast? =
        worst(DocumentLintSource.PixelContrast480x270, "real 480x270 render ($reason)") { cell ->
            renderer.sampleWorstBackdropContrastRatio(
                buffer = picture,
                sampleRect = cell.area,
                stageWidth = document.stage.width.toFloat(),
                stageHeight = document.stage.height.toFloat(),
            ) { pixel -> ratio(cell, pixel) }
        }

    private fun worst(source: DocumentLintSource, note: String, ratioOf: (CellText) -> Float?): TableContrast? =
        cells.mapNotNull { cell -> ratioOf(cell)?.let { TableContrast(it, cell.required, source, note) } }
            .minByOrNull { it.contrast / it.required }

    private fun ratio(cell: CellText, background: Color): Float {
        val opacity = entry.effectiveOpacity.toFloat()
        val behind = cell.fill.copy(alpha = cell.fill.alpha * opacity).compositeOver(background)
        return contrastRatio(foreground.copy(alpha = foreground.alpha * opacity).compositeOver(behind), behind)
    }

    private fun color(token: String?): Color? = DocumentThemeResolver.resolveColor(token, palette, theme)

    private fun textCells(): List<CellText> {
        val surface = color("surface") ?: Color.Transparent
        val headerFill = color(table.headerFill) ?: surface
        val bandFill = color(table.bandFill) ?: surface.copy(alpha = surface.alpha * 0.5f)
        // Slide units are 2x sp.
        val sizeSp = table.drawnTextSize / 2.0
        val drawn = entry.drawnBounds()
        val isTurned = (listOf(entry.node) + entry.containers.map { it.node }).any { it.rotation % 360.0 != 0.0 }
        val lefts = tableColumnWidths(table, entry.bounds.width.roundToInt()).runningFold(0, Int::plus)
        val tops = tableRowHeights(table.rows.size, entry.bounds.height.roundToInt()).runningFold(0, Int::plus)
        fun x(units: Int) = drawn.left + units * drawn.width / entry.bounds.width.coerceAtLeast(1f)
        fun y(units: Int) = drawn.top + units * drawn.height / entry.bounds.height.coerceAtLeast(1f)

        return table.rows.flatMapIndexed { row, texts ->
            texts.indices.filter { texts[it].isNotBlank() }.map { column ->
                val isHeader = table.isHeader(row, column)
                val bodyRow = row - table.headerRows.coerceIn(0, table.rows.size)
                CellText(
                    // The cells of a turned table are somewhere in its box.
                    area = if (isTurned) drawn else Rect(x(lefts[column]), y(tops[row]), x(lefts[column + 1]), y(tops[row + 1])),
                    fill = when {
                        isHeader -> headerFill
                        table.banded && bodyRow >= 0 && bodyRow % 2 == 1 -> bandFill
                        else -> Color.Transparent
                    },
                    required = if (sizeSp >= WCAG_LARGE_TEXT_SP || (isHeader && sizeSp >= WCAG_LARGE_BOLD_TEXT_SP)) {
                        WCAG_LARGE_TEXT_RATIO
                    } else {
                        WCAG_NORMAL_TEXT_RATIO
                    },
                )
            }
        }
    }
}

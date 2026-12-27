package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.hiddenTableCells
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver

/** The size of the cell text of this table in slide units, as the stage draws it. */
internal val TablePayload.drawnTextSize: Double
    get() = textSize?.takeIf { it.isFinite() && it > 0.0 } ?: TablePayload.DEFAULT_TEXT_SIZE

/** The [contrast] of the text that is hardest to read in a table, measured in the way that [note] says. */
internal data class TableContrast(val contrast: Float, val required: Float, val source: DocumentLintSource, val note: String)

/**
 * Compares the text of a table with what is behind it: the fill of its cell, and the slide or the elements
 * under the table where that fill lets them through. The table has the colors that the stage gives it, and
 * the cells that [beat] shows.
 */
internal class DocumentTableTextLint(
    private val entry: LaidOutNode,
    private val table: TablePayload,
    private val slide: SlideSpec,
    private val beat: Int,
    private val document: DeckDocument,
    private val theme: DeckThemeSpec,
) {
    /** The colors of the text of a cell. [index] counts the cells with a text, as a render lists them. */
    private class CellText(val index: Int, val color: DrawnTextColor)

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
        checkNotNull(worst(DocumentLintSource.StaticContrast, "static analytical contrast") { cell -> cell.ratioOver(background) })

    /**
     * The contrast over [render], a render of the slide with the table hidden, or `null` when it does not
     * say where the letters are or none of them is on the slide.
     */
    fun over(render: RealSlideRenderResult, reason: String): TableContrast? {
        val areas = render.runAreasByNodeId[entry.node.id]?.takeIf { it.size == table.rows.sumOf { row -> row.count(String::isNotEmpty) } }
            ?: return null
        return worst(DocumentLintSource.PixelContrast480x270, "real 480x270 render ($reason)") { cell ->
            sampleAreas(
                buffer = render.buffer,
                areas = areas[cell.index],
                stageWidth = document.stage.width.toFloat(),
                stageHeight = document.stage.height.toFloat(),
                ratioOver = { cell.ratioOver(it) },
            )
        }
    }

    private fun worst(source: DocumentLintSource, note: String, ratioOf: (CellText) -> Float?): TableContrast? =
        cells.mapNotNull { cell -> ratioOf(cell)?.let { TableContrast(it, cell.color.requiredRatio, source, note) } }
            .minByOrNull { it.contrast / it.required }

    private fun CellText.ratioOver(background: Color): Float =
        color.contrastAt(background, entry.effectiveOpacity.toFloat(), pixelHasHighlight = false)

    private fun color(token: String?): Color? = DocumentThemeResolver.resolveColor(token, palette, theme)

    private fun textCells(): List<CellText> {
        val surface = color("surface") ?: Color.Transparent
        val headerFill = color(table.headerFill) ?: surface
        val bandFill = color(table.bandFill) ?: surface.copy(alpha = surface.alpha * 0.5f)
        // Slide units are 2x sp.
        val sizeSp = (table.drawnTextSize * entry.drawnTextScale() / 2.0).toFloat()
        val isHidden = hiddenTableCells(DocumentThemeResolver.findNode(slide.nodes, entry.node.id) ?: entry.node, slide, beat)

        fun colorOf(row: Int, column: Int): DrawnTextColor {
            val isHeader = table.isHeader(row, column)
            val bodyRow = row - table.headerRows.coerceIn(0, table.rows.size)
            return DrawnTextColor(
                foreground = foreground,
                highlight = when {
                    isHeader -> headerFill
                    table.banded && bodyRow >= 0 && bodyRow % 2 == 1 -> bandFill
                    else -> null
                },
                runs = emptyList(),
                requiredRatio = if (sizeSp >= WCAG_LARGE_TEXT_SP || (isHeader && sizeSp >= WCAG_LARGE_BOLD_TEXT_SP)) {
                    WCAG_LARGE_TEXT_RATIO
                } else {
                    WCAG_NORMAL_TEXT_RATIO
                },
            )
        }

        return table.rows.indices.flatMap { row -> table.rows[row].indices.map { column -> row to column } }
            .filter { (row, column) -> table.cell(row, column).isNotEmpty() }
            .mapIndexedNotNull { index, (row, column) ->
                CellText(index, colorOf(row, column)).takeIf { table.cell(row, column).isNotBlank() && !isHidden(row, column) }
            }
    }
}

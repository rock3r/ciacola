package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The regular grid of compact fields (Delay and Duration, a bezier's x1 y1 x2 y2). */
@OptIn(ExperimentalTestApi::class)
class InspectorFieldGridTest {

    // The Studio inspector's minimum, default and maximum widths, less the section padding.
    private val paneWidths = mapOf("minimum" to 320.dp, "default" to 388.dp, "wide" to 520.dp)
    private fun contentWidth(pane: Dp) = pane - InspectorTokens.SectionHorizontalPadding * 2

    private val bezierCell = InspectorFieldGridDefaults.cellWidth(
        InspectorFieldGridDefaults.ShortLabelWidth,
        InspectorFieldGridDefaults.DecimalFieldWidth,
    )
    private val timingCell = InspectorFieldGridDefaults.cellWidth(
        InspectorFieldGridDefaults.WordLabelWidth,
        InspectorFieldGridDefaults.TimeFieldWidth,
    )

    @Test
    fun fourCellsUseFourColumnsOrTwoNeverThree() {
        val cell = 80.dp
        val gap = InspectorFieldGridDefaults.ColumnGap
        for (width in 0..600 step 4) {
            val columns = inspectorFieldGridColumns(width.dp, 4, cell, gap)
            assertTrue(columns in setOf(1, 2, 4), "$columns columns at $width dp")
        }
        assertEquals(4, inspectorFieldGridColumns(cell * 4 + gap * 3, 4, cell, gap))
        assertEquals(2, inspectorFieldGridColumns(cell * 4 + gap * 3 - 1.dp, 4, cell, gap))
        assertEquals(1, inspectorFieldGridColumns(cell * 2 + gap - 1.dp, 4, cell, gap))
    }

    @Test
    fun columnsAtTheInspectorsWidths() {
        val expectedBezier = mapOf("minimum" to 2, "default" to 4, "wide" to 4)
        for ((name, pane) in paneWidths) {
            val available = contentWidth(pane) - InspectorRowDefaults.LabelInset
            assertEquals(expectedBezier[name], inspectorFieldGridColumns(available, 4, bezierCell), "bezier grid at the $name width")
            assertEquals(2, inspectorFieldGridColumns(available, 2, timingCell), "timing grid at the $name width")
        }
    }

    @Test
    fun theRenderedGridMatchesAndKeepsFieldsAtTheirContentSize() {
        for ((name, pane) in paneWidths) {
            runComposeUiTest {
                setContent {
                    CiacolaJewelTheme(isDark = true) {
                        Box(Modifier.width(contentWidth(pane))) {
                            InspectorFieldGrid(cellCount = 4, cellWidth = bezierCell, tag = "grid") { index ->
                                InspectorNumberField(
                                    value = 0.25,
                                    onValueChange = { _, _ -> },
                                    tag = "cell-$index",
                                    label = "x$index",
                                    labelWidth = InspectorFieldGridDefaults.ShortLabelWidth,
                                    // A bezier control point's range, as the curve editor gives it.
                                    range = -0.6..1.6,
                                    decimals = 2,
                                    leading = null,
                                    modifier = Modifier.width(bezierCell),
                                )
                            }
                        }
                    }
                }
                val columns = if (name == "minimum") 2 else 4
                onNodeWithTag("grid-$columns-columns").assertExists("$name width")
                val first = onNodeWithTag("ciacola-scrub-field-cell-0").fetchSemanticsNode().boundsInRoot
                val second = onNodeWithTag("ciacola-scrub-field-cell-1").fetchSemanticsNode().boundsInRoot
                val third = onNodeWithTag("ciacola-scrub-field-cell-2").fetchSemanticsNode().boundsInRoot
                with(density) {
                    assertEquals(bezierCell.toPx(), first.width, 1f, "cells keep their content width at the $name width")
                }
                assertEquals(first.top, second.top, "x0 and x1 share a row")
                if (columns == 2) {
                    assertEquals(first.left, third.left, 0.5f, "the second row lines up with the first")
                } else {
                    assertEquals(first.top, third.top, "four cells share one row")
                }
            }
        }
    }

    @Test
    fun wordLabelsFitTheirColumn() = runComposeUiTest {
        var widest = 0
        var limit = 0f
        setContent {
            CiacolaJewelTheme(isDark = true) {
                val measurer = rememberTextMeasurer()
                val style = inspectorBodyStyle()
                widest = listOf("Delay", "Start", "Duration").maxOf { measurer.measure(it, style).size.width }
                limit = with(LocalDensity.current) { InspectorFieldGridDefaults.WordLabelWidth.toPx() }
            }
        }
        waitForIdle()
        assertTrue(widest <= limit, "A timing label is $widest px wide, its column $limit px")
    }
}

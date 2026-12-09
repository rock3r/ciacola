package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/** A line draws only with its stroke, so a line is never invisible only because its stroke is missing. */
class LineShapesTest {

    private val filledRect = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent"), cornerRadius = 12.0)

    @Test
    fun switchingToALineDrawsAShapeWithoutAStrokeWithTheDefaultLineStroke() {
        val line = filledRect.withGeometry(ShapeGeometry.Line)
        assertEquals(ShapeGeometry.Line, line.geometry)
        assertEquals(StrokeSpec(color = "accent", width = 4.0), line.effectiveStroke, "the line draws with the accent at 4 px")
        assertNull(line.stroke, "the default is not written, so a round trip adds no outline")
        assertEquals(filledRect.fill, line.fill, "the fill is kept for a later switch back")
        assertEquals(12.0, line.cornerRadius, "the corner radius is kept for a later switch back")
    }

    @Test
    fun switchingToALineKeepsAnAuthoredStroke() {
        val outlined = filledRect.copy(stroke = StrokeSpec(color = "#FF0000", width = 2.0, cap = "square"))
        assertEquals(outlined.stroke, outlined.withGeometry(ShapeGeometry.Line).effectiveStroke)
    }

    @Test
    fun aRoundTripThroughALineGivesTheShapeBack() {
        for (closed in listOf(ShapeGeometry.Rect, ShapeGeometry.Ellipse)) {
            val start = filledRect.copy(geometry = closed)
            assertEquals(start, start.withGeometry(ShapeGeometry.Line).withGeometry(closed), "$closed → line → $closed")
        }
        // An authored stroke equal to the default line stroke is still the author's: it survives.
        val accentOutline = filledRect.copy(stroke = StrokeSpec(color = "accent", width = 4.0))
        assertEquals(accentOutline, accentOutline.withGeometry(ShapeGeometry.Line).withGeometry(ShapeGeometry.Rect))
        val arrow = ShapePayload(
            geometry = ShapeGeometry.Line,
            stroke = StrokeSpec(color = "#FFFFFF", width = 6.0, cap = "butt"),
            heads = LineHeads(HeadStyle.None, HeadStyle.Filled),
        )
        assertEquals(arrow, arrow.withGeometry(ShapeGeometry.Ellipse).withGeometry(ShapeGeometry.Line), "heads and cap survive")
    }

    @Test
    fun anUnfilledLineWithoutAStrokeKeepsItsDrawnStrokeOnAClosedShape() {
        // Without a fill or a stroke, the closed shape would be invisible.
        val bare = ShapePayload(geometry = ShapeGeometry.Line)
        assertEquals(LineShapeDefaults.STROKE, bare.withGeometry(ShapeGeometry.Rect).stroke)
    }

    @Test
    fun onlyALineHasADefaultDrawnStroke() {
        assertEquals(LineShapeDefaults.STROKE, ShapePayload(geometry = ShapeGeometry.Line).effectiveStroke)
        assertNull(filledRect.effectiveStroke, "a rectangle without a stroke draws none")
        assertSame(filledRect, filledRect.withGeometry(ShapeGeometry.Rect), "the same geometry changes nothing")
    }
}

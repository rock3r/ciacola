package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/** A line draws only with its stroke, so switching to a line gives it a visible one. */
class LineShapesTest {

    private val filledRect = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent"), cornerRadius = 12.0)

    @Test
    fun switchingToALineGivesAShapeWithoutAStrokeTheDefaultLineStroke() {
        val line = filledRect.withGeometry(ShapeGeometry.Line)
        assertEquals(ShapeGeometry.Line, line.geometry)
        assertEquals(StrokeSpec(color = "accent", width = 4.0), line.stroke)
        assertEquals(filledRect.fill, line.fill, "the fill is kept for a later switch back")
        assertEquals(12.0, line.cornerRadius, "the corner radius is kept for a later switch back")
    }

    @Test
    fun switchingToALineKeepsAVisibleStrokeAndWidensAZeroWidthOne() {
        val outlined = filledRect.copy(stroke = StrokeSpec(color = "#FF0000", width = 2.0, cap = "square"))
        assertEquals(outlined.stroke, outlined.withGeometry(ShapeGeometry.Line).stroke)
        val hairless = filledRect.copy(stroke = StrokeSpec(color = "#FF0000", width = 0.0))
        assertEquals(StrokeSpec(color = "#FF0000", width = 4.0), hairless.withGeometry(ShapeGeometry.Line).stroke)
    }

    @Test
    fun aRoundTripThroughALineGivesTheShapeBack() {
        for (closed in listOf(ShapeGeometry.Rect, ShapeGeometry.Ellipse)) {
            val start = filledRect.copy(geometry = closed)
            val back = start.withGeometry(ShapeGeometry.Line).withGeometry(closed)
            assertEquals(start, back, "$closed → line → $closed")
        }
        val outlined = filledRect.copy(stroke = StrokeSpec(color = "#FF0000", width = 2.0))
        assertEquals(outlined, outlined.withGeometry(ShapeGeometry.Line).withGeometry(ShapeGeometry.Rect))
        val arrow = ShapePayload(
            geometry = ShapeGeometry.Line,
            stroke = StrokeSpec(color = "#FFFFFF", width = 6.0, cap = "butt"),
            heads = LineHeads(HeadStyle.None, HeadStyle.Filled),
        )
        assertEquals(arrow, arrow.withGeometry(ShapeGeometry.Ellipse).withGeometry(ShapeGeometry.Line), "heads and cap survive")
    }

    @Test
    fun aLineWithoutAFillKeepsItsDefaultStrokeOnAClosedShape() {
        // Without a fill, removing the stroke would leave the closed shape invisible.
        val bare = ShapePayload(geometry = ShapeGeometry.Line)
        assertEquals(LineShapeDefaults.STROKE, bare.withGeometry(ShapeGeometry.Rect).stroke)
    }

    @Test
    fun theDrawnStrokeOfALineWithoutAStrokeIsTheDefault() {
        assertEquals(LineShapeDefaults.STROKE, ShapePayload(geometry = ShapeGeometry.Line).effectiveStroke)
        assertNull(filledRect.effectiveStroke, "a rectangle without a stroke draws none")
        assertSame(filledRect, filledRect.withGeometry(ShapeGeometry.Rect), "the same geometry changes nothing")
    }
}

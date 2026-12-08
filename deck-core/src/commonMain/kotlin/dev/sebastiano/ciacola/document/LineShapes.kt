package dev.sebastiano.ciacola.document

/**
 * A line shape has no area, so only its stroke draws it. A fill on a line draws nothing.
 *
 * Inside its `w × h` frame, a line runs from the top-left corner to the bottom-right corner. A
 * frame 4 px tall or less (or twice the stroke width) draws a horizontal line across its middle,
 * and a frame that narrow draws a vertical line down its middle. Rotate the node to point the line
 * another way. The renderer draws [heads][ShapePayload.heads] at the two ends of the line.
 */
object LineShapeDefaults {
    /** The stroke a line draws with when it has none: the accent colour, 4 px wide. */
    val STROKE: StrokeSpec = StrokeSpec(color = "accent", width = 4.0)
}

/**
 * The stroke this shape draws with. A line without a stroke draws with [LineShapeDefaults.STROKE],
 * so a line is never invisible only because its stroke is missing. Other geometries draw [ShapePayload.stroke].
 */
val ShapePayload.effectiveStroke: StrokeSpec?
    get() = if (geometry == ShapeGeometry.Line && stroke == null) LineShapeDefaults.STROKE else stroke

/**
 * This shape with its geometry set to [target]. Every other property is kept, so switching back
 * gives the shape as it was:
 *
 * - Switching to a line gives a shape without a visible stroke the default line stroke
 *   ([LineShapeDefaults.STROKE]). A zero-width stroke keeps its colour and gets the default width.
 * - Switching from a line to a closed geometry removes that default stroke again when the shape has
 *   a fill, so a filled rectangle that goes to a line and back has no outline. An unfilled line
 *   without a stroke gets the default stroke instead, so the closed shape stays visible.
 * - The fill, corner radius and heads stay in the shape even where the new geometry does not use them.
 */
fun ShapePayload.withGeometry(target: ShapeGeometry): ShapePayload {
    if (target == geometry) return this
    val newStroke = when {
        target == ShapeGeometry.Line -> when {
            stroke == null -> LineShapeDefaults.STROKE
            stroke.width <= 0.0 -> stroke.copy(width = LineShapeDefaults.STROKE.width)
            else -> stroke
        }
        geometry != ShapeGeometry.Line || target is ShapeGeometry.Path -> stroke
        fill != null && stroke == LineShapeDefaults.STROKE -> null
        // A line without a stroke draws with the default one; keep it visible on an unfilled shape.
        fill == null && stroke == null -> LineShapeDefaults.STROKE
        else -> stroke
    }
    return copy(geometry = target, stroke = newStroke)
}

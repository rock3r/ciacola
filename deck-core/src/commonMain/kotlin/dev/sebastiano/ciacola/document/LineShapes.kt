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
    /** The stroke a line or a connector draws with when it has none: the accent colour, 4 px wide. */
    val STROKE: StrokeSpec = StrokeSpec(color = "accent", width = 4.0)
}

/**
 * The stroke this shape draws with. A line without a stroke draws with [LineShapeDefaults.STROKE],
 * so a line is never invisible only because its stroke is missing. Other geometries draw [ShapePayload.stroke].
 */
val ShapePayload.effectiveStroke: StrokeSpec?
    get() = if (geometry == ShapeGeometry.Line && stroke == null) LineShapeDefaults.STROKE else stroke

/** The stroke this connector draws with: [LineShapeDefaults.STROKE] when it has none. */
val ConnectorPayload.effectiveStroke: StrokeSpec
    get() = stroke ?: LineShapeDefaults.STROKE

/**
 * This shape with its geometry set to [target]. Every other property is kept, so switching back
 * always gives the shape as it was, including any stroke the author set.
 *
 * - A shape without a stroke stays without one when it becomes a line. The line still draws, with
 *   the default line stroke ([effectiveStroke]), and the inspector shows that stroke. Nothing is
 *   written to the shape, so a filled rectangle that goes to a line and back has no outline.
 * - An unfilled line without a stroke gets the default stroke when it becomes a closed shape, so the
 *   shape stays visible. This is the stroke the line was already drawn with.
 * - The fill, corner radius and heads stay in the shape even where the new geometry does not use them.
 */
fun ShapePayload.withGeometry(target: ShapeGeometry): ShapePayload {
    if (target == geometry) return this
    val keepsDrawnStroke = geometry == ShapeGeometry.Line && target != ShapeGeometry.Line && fill == null && stroke == null
    return copy(geometry = target, stroke = if (keepsDrawnStroke) LineShapeDefaults.STROKE else stroke)
}

package dev.sebastiano.ciacola.sim

/**
 * Flattens SVG path data into an [EmitterShape.Polyline] for path emitters, path fields and chain
 * colliders. Supports `M L H V C S Q T Z` in absolute and relative form; an elliptical arc (`A`)
 * is approximated by a straight segment to its end point.
 */
object SvgPolyline {
    private val TOKEN = Regex("[AaCcHhLlMmQqSsTtVvZz]|[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?")

    /** Segments each curve is split into. */
    private const val CURVE_STEPS = 16

    /** The flattened path, or `null` when [pathData] has no drawable point. */
    fun flatten(pathData: String): EmitterShape.Polyline? {
        val tokens = TOKEN.findAll(pathData).map { it.value }.toList()
        if (tokens.isEmpty()) return null
        val pts = ArrayList<Float>()
        val starts = ArrayList<Int>()
        var i = 0
        var cmd = ' '
        var x = 0f
        var y = 0f
        var startX = 0f
        var startY = 0f
        var lastCtrlX = 0f
        var lastCtrlY = 0f
        var lastWasCubic = false
        var lastWasQuad = false

        fun isCommand(t: String) = t.length == 1 && t[0].isLetter()
        fun num(): Float? {
            if (i >= tokens.size || isCommand(tokens[i])) return null
            return tokens[i++].toFloatOrNull()
        }
        fun point(px: Float, py: Float) {
            pts += px
            pts += py
        }
        fun moveTo(px: Float, py: Float) {
            starts += pts.size / 2
            point(px, py)
        }

        while (i < tokens.size) {
            if (isCommand(tokens[i])) cmd = tokens[i++][0]
            val rel = cmd.isLowerCase()
            val ox = if (rel) x else 0f
            val oy = if (rel) y else 0f
            when (cmd.uppercaseChar()) {
                'M' -> {
                    val nx = (num() ?: return finish(pts, starts)) + ox
                    val ny = (num() ?: return finish(pts, starts)) + oy
                    moveTo(nx, ny)
                    x = nx; y = ny; startX = nx; startY = ny
                    // Further coordinate pairs are implicit line-tos.
                    cmd = if (rel) 'l' else 'L'
                    lastWasCubic = false; lastWasQuad = false
                }
                'L' -> {
                    val nx = (num() ?: return finish(pts, starts)) + ox
                    val ny = (num() ?: return finish(pts, starts)) + oy
                    if (starts.isEmpty()) moveTo(x, y)
                    point(nx, ny)
                    x = nx; y = ny
                    lastWasCubic = false; lastWasQuad = false
                }
                'H' -> {
                    val nx = (num() ?: return finish(pts, starts)) + ox
                    if (starts.isEmpty()) moveTo(x, y)
                    point(nx, y)
                    x = nx
                    lastWasCubic = false; lastWasQuad = false
                }
                'V' -> {
                    val ny = (num() ?: return finish(pts, starts)) + oy
                    if (starts.isEmpty()) moveTo(x, y)
                    point(x, ny)
                    y = ny
                    lastWasCubic = false; lastWasQuad = false
                }
                'C', 'S' -> {
                    val x1: Float
                    val y1: Float
                    if (cmd.uppercaseChar() == 'C') {
                        x1 = (num() ?: return finish(pts, starts)) + ox
                        y1 = (num() ?: return finish(pts, starts)) + oy
                    } else {
                        x1 = if (lastWasCubic) 2 * x - lastCtrlX else x
                        y1 = if (lastWasCubic) 2 * y - lastCtrlY else y
                    }
                    val x2 = (num() ?: return finish(pts, starts)) + ox
                    val y2 = (num() ?: return finish(pts, starts)) + oy
                    val nx = (num() ?: return finish(pts, starts)) + ox
                    val ny = (num() ?: return finish(pts, starts)) + oy
                    if (starts.isEmpty()) moveTo(x, y)
                    for (s in 1..CURVE_STEPS) {
                        val t = s.toFloat() / CURVE_STEPS
                        val u = 1 - t
                        point(
                            u * u * u * x + 3 * u * u * t * x1 + 3 * u * t * t * x2 + t * t * t * nx,
                            u * u * u * y + 3 * u * u * t * y1 + 3 * u * t * t * y2 + t * t * t * ny,
                        )
                    }
                    lastCtrlX = x2; lastCtrlY = y2
                    x = nx; y = ny
                    lastWasCubic = true; lastWasQuad = false
                }
                'Q', 'T' -> {
                    val qx: Float
                    val qy: Float
                    if (cmd.uppercaseChar() == 'Q') {
                        qx = (num() ?: return finish(pts, starts)) + ox
                        qy = (num() ?: return finish(pts, starts)) + oy
                    } else {
                        qx = if (lastWasQuad) 2 * x - lastCtrlX else x
                        qy = if (lastWasQuad) 2 * y - lastCtrlY else y
                    }
                    val nx = (num() ?: return finish(pts, starts)) + ox
                    val ny = (num() ?: return finish(pts, starts)) + oy
                    if (starts.isEmpty()) moveTo(x, y)
                    for (s in 1..CURVE_STEPS) {
                        val t = s.toFloat() / CURVE_STEPS
                        val u = 1 - t
                        point(u * u * x + 2 * u * t * qx + t * t * nx, u * u * y + 2 * u * t * qy + t * t * ny)
                    }
                    lastCtrlX = qx; lastCtrlY = qy
                    x = nx; y = ny
                    lastWasCubic = false; lastWasQuad = true
                }
                'A' -> {
                    repeat(5) { num() ?: return finish(pts, starts) }
                    val nx = (num() ?: return finish(pts, starts)) + ox
                    val ny = (num() ?: return finish(pts, starts)) + oy
                    if (starts.isEmpty()) moveTo(x, y)
                    point(nx, ny)
                    x = nx; y = ny
                    lastWasCubic = false; lastWasQuad = false
                }
                'Z' -> {
                    if (starts.isNotEmpty()) point(startX, startY)
                    x = startX; y = startY
                    lastWasCubic = false; lastWasQuad = false
                    // Z takes no arguments; skip stray numbers.
                    while (i < tokens.size && !isCommand(tokens[i])) i++
                }
                else -> i++
            }
        }
        return finish(pts, starts)
    }

    private fun finish(pts: List<Float>, starts: List<Int>): EmitterShape.Polyline? {
        if (pts.size < 2) return null
        return EmitterShape.Polyline(pts.toFloatArray(), starts.ifEmpty { listOf(0) }.toIntArray())
    }
}

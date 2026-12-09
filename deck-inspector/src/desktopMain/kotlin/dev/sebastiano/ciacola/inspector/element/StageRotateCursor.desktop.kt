package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.input.pointer.PointerIcon
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.geom.Arc2D
import java.awt.geom.Path2D
import java.awt.image.BaseMultiResolutionImage
import java.awt.image.BufferedImage
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The cursor a selection handle shows while `⌘` (`Ctrl` elsewhere) is held: a curved double arrow,
 * as in Keynote. AWT has no rotate cursor, so it is drawn here with Java2D, black on a white halo so
 * it reads on any slide, in 1× and 2× versions so it stays crisp on HiDPI screens.
 */
internal object StageRotateCursor {

    /** The cursor's logical size: the drawing below is laid out on a grid of this many units. */
    private const val GRID = 24

    /** The rotate pointer icon, or a stock move cursor where a custom cursor cannot be made. */
    val pointerIcon: PointerIcon by lazy { PointerIcon(create()) }

    private fun create(): Cursor = runCatching {
        if (GraphicsEnvironment.isHeadless()) return@runCatching null
        val toolkit = Toolkit.getDefaultToolkit()
        val best = toolkit.getBestCursorSize(GRID, GRID)
        if (best.width <= 0 || best.height <= 0) return@runCatching null
        val size = best.width
        val image = BaseMultiResolutionImage(drawImage(size), drawImage(size * 2))
        val hotSpot = (size / 2.0).roundToInt().coerceIn(0, size - 1)
        toolkit.createCustomCursor(image, Point(hotSpot, hotSpot), "ciacola-rotate")
    }.getOrNull() ?: Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)

    /**
     * Draws the cursor on a [sizePx] square: an arc over the hot spot with an arrowhead at each end,
     * each end turning away from the other.
     */
    internal fun drawImage(sizePx: Int): BufferedImage {
        val image = BufferedImage(sizePx, sizePx, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            val unit = sizePx / GRID.toDouble()
            g.scale(unit, unit)
            // An arc of 120° over the hot spot (12, 12), centred lower down so it bends around it.
            val cx = 12.0
            val cy = 15.0
            val r = 8.0
            val arc = Arc2D.Double(cx - r, cy - r, 2 * r, 2 * r, 30.0, 120.0, Arc2D.OPEN)
            val heads = Path2D.Double().apply {
                arrowHead(cx, cy, r, angleDegrees = 30.0, clockwise = true)
                arrowHead(cx, cy, r, angleDegrees = 150.0, clockwise = false)
            }
            // White halo first, then the black arrow on top.
            g.color = Color.WHITE
            g.stroke = BasicStroke(4.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(arc)
            g.draw(heads)
            g.fill(heads)
            g.color = Color.BLACK
            g.stroke = BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(arc)
            g.stroke = BasicStroke(0.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(heads)
            g.fill(heads)
        } finally {
            g.dispose()
        }
        return image
    }

    /**
     * Adds an arrowhead at the arc end at [angleDegrees] (counter-clockwise from 3 o'clock, as
     * [Arc2D] measures), pointing on along the circle: clockwise for the right end, counter-clockwise
     * for the left one.
     */
    private fun Path2D.Double.arrowHead(cx: Double, cy: Double, r: Double, angleDegrees: Double, clockwise: Boolean) {
        val a = Math.toRadians(angleDegrees)
        val endX = cx + r * cos(a)
        val endY = cy - r * sin(a)
        // The tangent on screen (y down) when the angle decreases (clockwise) or increases.
        val sign = if (clockwise) 1.0 else -1.0
        val tx = sign * sin(a)
        val ty = sign * cos(a)
        val nx = -ty
        val ny = tx
        val length = 3.6
        val halfWidth = 3.0
        moveTo(endX + tx * length, endY + ty * length)
        lineTo(endX + nx * halfWidth, endY + ny * halfWidth)
        lineTo(endX - nx * halfWidth, endY - ny * halfWidth)
        closePath()
    }
}

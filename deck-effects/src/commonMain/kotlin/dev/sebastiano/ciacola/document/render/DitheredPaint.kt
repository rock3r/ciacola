package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope

/**
 * A new [Paint] that spreads the rounding of its shader's colours over neighbouring pixels, so that
 * a soft gradient shows no steps ("banding") on an 8-bit surface.
 *
 * Compose's own paints do not do this. The pattern depends only on the pixel position, so the same
 * frame always gives the same pixels. It moves a colour by less than half a step: a colour that
 * 8 bits can store exactly stays as it is. It does nothing for a paint without a shader.
 *
 * Use it only with shaders whose colours are premultiplied: Skia then limits each colour to the alpha.
 */
expect fun ditheredPaint(): Paint

/** Calls [draw] with a [ditheredPaint] set to [brush] at [alpha]. */
internal inline fun DrawScope.drawDithered(brush: Brush, alpha: Float, draw: (Canvas, Paint) -> Unit) {
    val paint = ditheredPaint()
    brush.applyTo(size, paint, alpha)
    draw(drawContext.canvas, paint)
}

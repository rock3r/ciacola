package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.DrawScope
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.RTreeFactory
import org.jetbrains.skia.Rect as SkiaRect

/** Bounds past this many stage units count as unknown: no stage is that large. */
private const val LIMIT: Float = 1_000_000f

/**
 * Records what [draw] draws into a picture with a bounding-box hierarchy. Skia then trims the
 * picture's cull rect to the union of the bounds of every recorded operation. Each bound is
 * conservative: it includes stroke width, mask filters and image filters, and a nested layer reports
 * the bounds of its own recording. An operation whose bounds Skia cannot compute fills the whole
 * cull rect, which this reports as unknown.
 */
internal actual fun DrawScope.measuredInkBounds(draw: () -> Unit): Rect? {
    val recorder = PictureRecorder()
    try {
        val canvas = recorder.beginRecording(SkiaRect.makeLTRB(-LIMIT, -LIMIT, LIMIT, LIMIT), RTreeFactory())
        val previous = drawContext.canvas
        drawContext.canvas = canvas.asComposeCanvas()
        try {
            draw()
        } finally {
            drawContext.canvas = previous
        }
        val picture = recorder.finishRecordingAsPicture()
        try {
            val r = picture.cullRect
            if (r.isEmpty) return Rect.Zero
            val edge = LIMIT / 2f
            if (r.left <= -edge || r.top <= -edge || r.right >= edge || r.bottom >= edge) return null
            return Rect(r.left, r.top, r.right, r.bottom)
        } finally {
            picture.close()
        }
    } finally {
        recorder.close()
    }
}

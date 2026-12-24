package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import dev.sebastiano.ciacola.text.v2.MagicTextV2Drawing.drawAdditiveCrossFadeLayer
import dev.sebastiano.ciacola.text.v2.MagicTextV2Drawing.drawMoveGroup
import dev.sebastiano.ciacola.text.v2.MagicTextV2Drawing.drawPieceFastTranslated
import org.jetbrains.skia.Paint as SkiaPaint
import org.jetbrains.skia.Rect as SkiaRect

/** Draws the letters of a [LetterSpacingMove]. */
internal object LetterSpacingMoveDrawing {
    private val barPaint: ThreadLocal<SkiaPaint> = ThreadLocal.withInitial { SkiaPaint() }

    fun DrawScope.drawLetterSpacingMove(group: DrawableGroup, move: LetterSpacingMove, elapsedMs: Float) {
        val source = group.sourcePieces[0]
        val target = group.targetPieces[0]
        val t = group.easedProgressAt(elapsedMs)
        when {
            // At both ends the piece is the text at rest, so it needs no letters.
            t == 0f -> drawPieceFastTranslated(source.layout, source.originX, source.originY)
            t == 1f -> drawPieceFastTranslated(target.layout, target.originX, target.originY)
            !group.styleChanged -> {
                drawBars(move.fromBars, backgrounds = true, t)
                for (i in 0 until move.letters.size) drawMoveGroup(move.letters[i], elapsedMs)
                drawBars(move.fromBars, backgrounds = false, t)
            }
            t <= 0f -> drawStyle(move, t, isTarget = false)
            t >= 1f -> drawStyle(move, t, isTarget = true)
            else -> {
                // One shared layer for the piece. A layer for each letter would cost a lot.
                val x = mix(source.originX, target.originX, t)
                val y = mix(source.paintedBaselineY, target.paintedBaselineY, t)
                drawAdditiveCrossFadeLayer(
                    bounds = group.additiveLayerBounds,
                    fromAlpha = 1f - t,
                    toAlpha = t,
                    translateX = x,
                    translateY = y,
                    drawFrom = { drawStyle(move, t, isTarget = false, x, y) },
                    drawTo = { drawStyle(move, t, isTarget = true, x, y) },
                )
            }
        }
    }

    /** Draws all letters and bars in the style of one end, at their places at [t], less ([x], [y]). */
    private fun DrawScope.drawStyle(move: LetterSpacingMove, t: Float, isTarget: Boolean, x: Float = 0f, y: Float = 0f) {
        val bars = if (isTarget) move.toBars else move.fromBars
        drawBars(bars, backgrounds = true, t, x, y)
        for (i in 0 until move.letters.size) {
            val source = move.letters[i].sourcePieces[0]
            val target = move.letters[i].targetPieces[0]
            val piece = if (isTarget) target else source
            drawPieceFastTranslated(
                piece.layout,
                mix(source.originX, target.originX, t) - x,
                mix(source.paintedBaselineY, target.paintedBaselineY, t) - (piece.paintedBaselineY - piece.originY) - y,
            )
        }
        drawBars(bars, backgrounds = false, t, x, y)
    }

    private fun DrawScope.drawBars(bars: List<LetterBar>, backgrounds: Boolean, t: Float, x: Float = 0f, y: Float = 0f) {
        if (bars.isEmpty()) return
        drawIntoCanvas { canvas ->
            val paint = barPaint.get()
            paint.isAntiAlias = true
            for (i in 0 until bars.size) {
                val bar = bars[i]
                if (bar.isBackground != backgrounds) continue
                val left = mix(bar.start.left, bar.end.left, t) - x
                val right = mix(bar.start.right, bar.end.right, t) - x
                val top = mix(bar.start.lineBaseline, bar.end.lineBaseline, t) + bar.top - y
                if (right <= left) continue
                paint.color = bar.argbColor
                canvas.nativeCanvas.drawRect(SkiaRect.makeLTRB(left, top, right, top + bar.height), paint)
            }
        }
    }

    private fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}

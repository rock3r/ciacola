package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import dev.sebastiano.ciacola.document.TrackHandle

const val SMOOTH_DST_OUT_LAYER_REF: String = "smooth.dstOutLayer"

private const val LAYER_SENTENCE = "Light filters through tall cedars."

private const val DRAW_TRACK_MS = 3_000
private const val ERASE_TRACK_MS = 5_400

// Beat 0 (`draw` track) phases.
private const val SURFACE_END = 0.18f
private const val INK_START = 0.16f
private const val INK_END = 0.46f
private const val LIFT_START = 0.56f
private const val LIFT_END = 0.82f

// Beat 1 (`erase` track) phases.
private const val COVER_START = 0.02f
private const val COVER_END = 0.28f
private const val REVEAL_START = 0.36f
private const val REVEAL_END = 0.80f
private const val DROP_START = 0.80f
private const val DROP_END = 0.95f

private const val LIFT_DX = 34f
private const val LIFT_DY = -40f

private class LayerStage(val text: TextLayoutResult, val label: TextLayoutResult, val card: Rect, val outline: Path, val outlineLength: Float, val ramp: Float)

/**
 * `s23` Attempt #1: the text is drawn into an offscreen `saveLayer` surface, which lifts off the stage so it reads
 * as a separate surface; a soft gradient eraser composited with [BlendMode.DstOut] slides in over it, then retreats
 * so the words reappear with a soft leading edge; finally the layer drops back and composites onto the stage.
 * The erase is a real `saveLayer` + `DstOut` gradient; the text is measured once.
 */
internal fun SpecimenBuilder.registerDstOutLayerSpecimen() {
    val draw = track(name = "draw", beat = 0, durationMs = DRAW_TRACK_MS, delayMs = 350, curve = Curve.Preset("linear"))
    val erase = track(name = "erase", beat = 1, durationMs = ERASE_TRACK_MS, delayMs = 100, curve = Curve.Preset("linear"))

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val settledFrames = reducedMotion || purpose == RenderPurpose.Still
        fun progress(handle: TrackHandle): Float =
            if (settledFrames) (if (beat >= handle.beat) 1f else 0f) else handle().coerceIn(0f, 1f)
        val drawP = progress(draw)
        val eraseP = progress(erase)

        val measurer = rememberTextMeasurer(cacheSize = 4)
        ProvideSurfaceBackground(surfaceBg) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                val w = constraints.maxWidth.toFloat()
                val h = constraints.maxHeight.toFloat()
                val stage = remember(tokens.ink, tokens.muted, w, h) {
                    fun styleAt(sp: Float) = SmoothFonts.bodyStyle(sp, FontWeight.Medium, color = tokens.ink, lineHeightSp = sp * 1.3f)
                    var text = measurer.measure(AnnotatedString(LAYER_SENTENCE), styleAt(76f), softWrap = false)
                    // Leave room for the card padding and the lift offset.
                    val maxTextW = w * 0.76f
                    if (text.size.width > maxTextW) {
                        text = measurer.measure(AnnotatedString(LAYER_SENTENCE), styleAt(76f * maxTextW / text.size.width), softWrap = false)
                    }
                    val padX = 64f
                    val padY = 56f
                    val cw = text.size.width + 2 * padX
                    val ch = text.size.height + 2 * padY
                    val card = Rect((w - cw) / 2f, (h - ch) / 2f + 10f, (w + cw) / 2f, (h + ch) / 2f + 10f)
                    val outline = cardOutline(card, 22f)
                    val length = PathMeasure().apply { setPath(outline, false) }.length
                    val label = measurer.measure(
                        AnnotatedString("offscreen layer"),
                        SmoothFonts.monoStyle(26f, FontWeight.Medium, tokens.muted),
                        softWrap = false,
                    )
                    LayerStage(text, label, card, outline, length, ramp = 260f)
                }
                val segment = remember { Path() }
                val measure = remember { PathMeasure() }
                val layerPaint = remember { Paint() }
                val dashed = remember { PathEffect.dashPathEffect(floatArrayOf(12f, 9f)) }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    val card = stage.card
                    val drop = easeInOutCubic(phase(eraseP, DROP_START, DROP_END))
                    val lift = easeInOutCubic(phase(drawP, LIFT_START, LIFT_END)) * (1f - drop)
                    val offset = Offset(LIFT_DX * lift, LIFT_DY * lift)
                    val surface = smoothstep(0f, SURFACE_END, drawP) * (1f - smoothstep(DROP_START + 0.06f, 1f, eraseP))
                    val outlineDrawn = easeInOutCubic(phase(drawP, 0f, SURFACE_END))

                    // Where the layer came from: a dashed socket on the stage while it is lifted.
                    if (lift > 0.002f) {
                        drawRoundRect(
                            color = tokens.hairline.copy(alpha = tokens.hairline.alpha * lift),
                            topLeft = card.topLeft,
                            size = card.size,
                            cornerRadius = CornerRadius(22f, 22f),
                            style = Stroke(width = 2f, pathEffect = dashed),
                        )
                    }

                    val lifted = card.translate(offset)
                    if (surface > 0.002f) drawLayerSurface(lifted, tokens.ink, tokens.hairline, surface, lift)
                    // Name the lifted surface: saveLayer renders into an offscreen buffer.
                    if (lift > 0.002f) {
                        drawText(stage.label, topLeft = Offset(lifted.left + 22f, lifted.top - stage.label.size.height - 10f), alpha = lift)
                    }
                    if (outlineDrawn in 0.002f..0.999f) {
                        segment.reset()
                        measure.setPath(stage.outline, false)
                        measure.getSegment(0f, stage.outlineLength * outlineDrawn, segment, true)
                        drawPath(segment, color = tokens.hairline, style = Stroke(width = 2.5f))
                    }

                    // The layer itself: text, then the eraser composited with DstOut, restored onto the stage.
                    val textAt = Offset(lifted.left + (lifted.width - stage.text.size.width) / 2f, lifted.top + (lifted.height - stage.text.size.height) / 2f)
                    val inkP = easeInOutCubic(phase(drawP, INK_START, INK_END))
                    // The overhang pad grows with the wipe so nothing peeks through before it starts.
                    val inkRight = textAt.x + (stage.text.size.width + 30f) * inkP
                    val front = eraserFront(eraseP, textAt.x, textAt.x + stage.text.size.width, stage.ramp)
                    drawIntoCanvas { canvas ->
                        canvas.saveLayer(lifted.inflate(40f), layerPaint)
                        if (inkP > 0f) {
                            clipRect(textAt.x - 30f, lifted.top, inkRight, lifted.bottom) {
                                drawText(stage.text, topLeft = textAt)
                            }
                        }
                        if (front != null) drawEraser(front, stage.ramp, lifted, Color.Black, BlendMode.DstOut)
                        canvas.restore()
                    }
                    // The eraser made visible on top of the layer, in slate, as a rounded tool inset from the card.
                    if (front != null) {
                        clipRect(lifted.left, lifted.top + 12f, lifted.right - 12f, lifted.bottom - 12f) {
                            drawEraser(front, stage.ramp, lifted.inflate(-12f), SmoothPalette.OliveSlate.copy(alpha = 0.16f), BlendMode.SrcOver, rounded = true)
                        }
                    }
                }
            }
        }
    }
}

private fun phase(p: Float, from: Float, to: Float): Float = ((p - from) / (to - from)).coerceIn(0f, 1f)

private fun cardOutline(r: Rect, radius: Float): Path = Path().apply {
    // Clockwise from the top-left corner.
    moveTo(r.left + radius, r.top)
    lineTo(r.right - radius, r.top)
    quadraticTo(r.right, r.top, r.right, r.top + radius)
    lineTo(r.right, r.bottom - radius)
    quadraticTo(r.right, r.bottom, r.right - radius, r.bottom)
    lineTo(r.left + radius, r.bottom)
    quadraticTo(r.left, r.bottom, r.left, r.bottom - radius)
    lineTo(r.left, r.top + radius)
    quadraticTo(r.left, r.top, r.left + radius, r.top)
}

/**
 * X of the eraser's soft leading edge (where it starts to bite), or null when it is off the text. It slides in from
 * the right until it covers every word, then retreats rightwards so the words come back in reading order.
 */
private fun eraserFront(p: Float, textLeft: Float, textRight: Float, ramp: Float): Float? {
    if (p <= COVER_START || p >= REVEAL_END) return null
    val off = textRight + 24f
    val covering = textLeft - ramp - 24f
    return if (p < REVEAL_START) {
        off + (covering - off) * easeInOutCubic(phase(p, COVER_START, COVER_END))
    } else {
        covering + (off - covering) * phase(p, REVEAL_START, REVEAL_END)
    }
}

private fun DrawScope.drawEraser(front: Float, ramp: Float, card: Rect, color: Color, blend: BlendMode, rounded: Boolean = false) {
    val right = card.right + 40f
    if (front >= right) return
    val brush = Brush.horizontalGradient(0f to color.copy(alpha = 0f), 1f to color, startX = front, endX = front + ramp)
    if (rounded) {
        drawRoundRect(
            brush = brush,
            topLeft = Offset(front, card.top),
            size = androidx.compose.ui.geometry.Size(right - front, card.height),
            cornerRadius = CornerRadius(16f, 16f),
            blendMode = blend,
        )
        return
    }
    drawRect(
        brush = brush,
        topLeft = Offset(front, card.top - 40f),
        size = androidx.compose.ui.geometry.Size(right - front, card.height + 80f),
        blendMode = blend,
    )
}

private fun DrawScope.drawLayerSurface(card: Rect, ink: Color, hairline: Color, alpha: Float, lift: Float) {
    // A soft shadow that grows as the layer lifts off the stage.
    for (k in 1..4) {
        val spread = 6f * k * (0.4f + lift)
        drawRoundRect(
            color = ink.copy(alpha = 0.018f * alpha * (0.5f + lift)),
            topLeft = Offset(card.left - spread / 2f, card.top - spread / 2f + 10f * lift),
            size = androidx.compose.ui.geometry.Size(card.width + spread, card.height + spread),
            cornerRadius = CornerRadius(22f + spread / 2f, 22f + spread / 2f),
        )
    }
    drawRoundRect(color = Color.White.copy(alpha = 0.85f * alpha), topLeft = card.topLeft, size = card.size, cornerRadius = CornerRadius(22f, 22f))
    drawRoundRect(
        color = hairline.copy(alpha = hairline.alpha * alpha),
        topLeft = card.topLeft,
        size = card.size,
        cornerRadius = CornerRadius(22f, 22f),
        style = Stroke(width = 2.5f),
    )
}

package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import dev.sebastiano.ciacola.document.TrackHandle

const val SMOOTH_MINI_LAYOUT_INTRO_REF: String = "smooth.miniLayoutIntro"

// Same sentence as `smooth.dragSelectDemo`, so the intro hands over to the drag demo on the same words.
private const val MINI_SENTENCE = "proof next — italic overhang preserved cleanly!"

private const val SPLIT_TRACK_MS = 3_200
private const val REDRAW_TRACK_MS = 4_800

// Beat 0 (`split` track) phases.
private const val SEPARATE_END = 0.26f
private const val OUTLINE_START = 0.30f
private const val OUTLINE_END = 0.94f
private const val OUTLINE_DRAW = 0.16f

// Beat 1 (`redraw` track) phases.
private const val CLOSE_END = 0.18f
private const val SUFFIX_START = 0.14f
private const val SUFFIX_END = 0.26f
private const val FADE_START = 0.20f
private const val FADE_STAGGER = 0.075f
private const val FADE_LENGTH = 0.26f
private const val PULSE_START = 0.24f
private const val PULSE_PERIOD = 0.105f
private const val PULSE_SWEEP = 0.055f
private const val PULSE_FLASH = 0.04f
private const val GHOST_ALPHA = 0.06f

/** One word measured as its own little [TextLayoutResult], placed where the sentence layout puts it. */
private class MiniWord(val layout: TextLayoutResult, val homeX: Float, val box: Rect, val outline: Path, val outlineLength: Float)

private class MiniStage(
    val words: List<MiniWord>,
    val width: Float,
    val height: Float,
    val gap: Float,
    val digits: List<TextLayoutResult>,
    val layoutWord: TextLayoutResult,
    val plural: TextLayoutResult,
    val perFrame: TextLayoutResult,
)

private fun outlinePath(box: Rect, radius: Float): Path = Path().apply {
    // Clockwise from the top-left corner, so every box draws on the same way.
    val r = radius.coerceAtMost(box.height / 2f)
    moveTo(box.left + r, box.top)
    lineTo(box.right - r, box.top)
    quadraticTo(box.right, box.top, box.right, box.top + r)
    lineTo(box.right, box.bottom - r)
    quadraticTo(box.right, box.bottom, box.right - r, box.bottom)
    lineTo(box.left + r, box.bottom)
    quadraticTo(box.left, box.bottom, box.left, box.bottom - r)
    lineTo(box.left, box.top + r)
    quadraticTo(box.left, box.top, box.left + r, box.top)
}

private fun measureMiniStage(
    measurer: TextMeasurer,
    styleAt: (Float) -> TextStyle,
    baseSizeSp: Float,
    maxWidthPx: Float,
    counterStyle: TextStyle,
): MiniStage {
    // Fit the spread-out row (sentence plus the gaps between words) into the node, measuring at most twice.
    var style = styleAt(baseSizeSp)
    var full = measurer.measure(AnnotatedString(MINI_SENTENCE), style, softWrap = false)
    val wordCount = MINI_SENTENCE.split(' ').size
    val spreadW = full.size.width + (wordCount - 1) * full.getBoundingBox(MINI_SENTENCE.indexOf(' ')).width * 1.6f + 40f
    if (spreadW > maxWidthPx) {
        style = styleAt(baseSizeSp * maxWidthPx / spreadW)
        full = measurer.measure(AnnotatedString(MINI_SENTENCE), style, softWrap = false)
    }
    val measure = PathMeasure()
    val words = mutableListOf<MiniWord>()
    var i = 0
    while (i < MINI_SENTENCE.length) {
        if (MINI_SENTENCE[i] == ' ') {
            i++
            continue
        }
        val start = i
        while (i < MINI_SENTENCE.length && MINI_SENTENCE[i] != ' ') i++
        val mini = measurer.measure(AnnotatedString(MINI_SENTENCE.substring(start, i)), style, softWrap = false)
        val box = Rect(-1f, -4f, mini.size.width + 1f, mini.size.height + 4f)
        val outline = outlinePath(box, 12f)
        measure.setPath(outline, false)
        words += MiniWord(mini, full.getHorizontalPosition(start, usePrimaryDirection = true), box, outline, measure.length)
    }
    return MiniStage(
        words = words,
        width = full.size.width.toFloat(),
        height = full.size.height.toFloat(),
        gap = full.getBoundingBox(MINI_SENTENCE.indexOf(' ')).width * 1.6f,
        digits = (0..9).map { measurer.measure(AnnotatedString(it.toString()), counterStyle) },
        layoutWord = measurer.measure(AnnotatedString(" layout"), counterStyle),
        plural = measurer.measure(AnnotatedString("s"), counterStyle),
        perFrame = measurer.measure(AnnotatedString("/frame"), counterStyle),
    )
}

private fun phase(p: Float, from: Float, to: Float): Float = ((p - from) / (to - from)).coerceIn(0f, 1f)

/**
 * `s30` intro for Attempt #4: the sentence breaks into words, each word gets its own mini
 * [TextLayoutResult] (a box outline draws around it while a counter ticks up), then the words close up and draw
 * back in place one by one at their own alpha while every slow-motion frame sweeps over all N layouts.
 * Layouts are measured once per style; frames only translate, clip and redraw them.
 */
internal fun SpecimenBuilder.registerMiniLayoutIntroSpecimen() {
    val split = track(name = "split", beat = 0, durationMs = SPLIT_TRACK_MS, delayMs = 450, curve = Curve.Preset("linear"))
    val redraw = track(name = "redraw", beat = 1, durationMs = REDRAW_TRACK_MS, delayMs = 100, curve = Curve.Preset("linear"))

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val settledFrames = reducedMotion || purpose == RenderPurpose.Still
        fun progress(handle: TrackHandle): Float =
            if (settledFrames) (if (beat >= handle.beat) 1f else 0f) else handle().coerceIn(0f, 1f)
        val splitP = progress(split)
        val redrawP = progress(redraw)

        val measurer = rememberTextMeasurer(cacheSize = 16)
        val pathMeasure = remember { PathMeasure() }

        ProvideSurfaceBackground(surfaceBg) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                val widthPx = constraints.maxWidth.coerceAtLeast(200).toFloat()
                val stage = remember(tokens.ink, widthPx) {
                    measureMiniStage(
                        measurer = measurer,
                        styleAt = { sp -> SmoothFonts.editorialStyle(sp, FontWeight.Medium, italic = true, color = tokens.ink, lineHeightSp = sp * 1.3f) },
                        baseSizeSp = 60f,
                        maxWidthPx = widthPx * 0.94f,
                        counterStyle = SmoothFonts.monoStyle(34f, FontWeight.Bold, color = tokens.ink),
                    )
                }
                val segments = remember(stage) { List(stage.words.size) { Path() } }
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val n = stage.words.size
                    val counterH = stage.digits[0].size.height.toFloat()
                    val blockH = stage.height + 56f + counterH
                    val origin = Offset((size.width - stage.width) / 2f, (size.height - blockH) / 2f)

                    // Words spread apart in beat 0 and close up again at the start of beat 1.
                    val spread = easeInOutCubic(phase(splitP, 0f, SEPARATE_END)) * (1f - easeInOutCubic(phase(redrawP, 0f, CLOSE_END)))
                    val stagger = (OUTLINE_END - OUTLINE_START - OUTLINE_DRAW) / (n - 1).coerceAtLeast(1)
                    val dim = smoothstep(0f, CLOSE_END, redrawP)

                    var built = 0
                    var lastBuiltAt = -1f
                    for ((i, w) in stage.words.withIndex()) {
                        val at = origin + Offset(w.homeX + (i - (n - 1) / 2f) * stage.gap * spread, 0f)
                        val outlineStart = OUTLINE_START + i * stagger
                        val drawn = phase(splitP, outlineStart, outlineStart + OUTLINE_DRAW)
                        if (drawn >= 1f) {
                            built++
                            lastBuiltAt = outlineStart + OUTLINE_DRAW
                        }
                        val flash = frameFlash(redrawP, i, n)
                        if (flash > 0.002f) {
                            val r = w.box.translate(at)
                            drawRoundRect(
                                color = SmoothPalette.BananaCream.copy(alpha = 0.9f * flash),
                                topLeft = r.topLeft,
                                size = r.size,
                                cornerRadius = CornerRadius(12f, 12f),
                            )
                        }
                        drawOutline(w, segments[i], pathMeasure, drawn, at, tokens.hairline)

                        val fadeStart = FADE_START + i * FADE_STAGGER
                        val ownAlpha = if (redrawP <= 0f) 1f else {
                            val fadeIn = easeOutCubic(phase(redrawP, fadeStart, fadeStart + FADE_LENGTH))
                            val base = 1f - dim * (1f - GHOST_ALPHA)
                            base + (1f - base) * fadeIn
                        }
                        drawText(w.layout, topLeft = at, alpha = ownAlpha)
                    }

                    // The counter ticks up as each layout box closes, then gains "/frame" in beat 1.
                    val firstBox = OUTLINE_START + OUTLINE_DRAW
                    val counterAlpha = smoothstep(firstBox - 0.03f, firstBox + 0.03f, splitP)
                    if (counterAlpha > 0.002f) {
                        val tick = if (lastBuiltAt < 0f) 1f else smoothstep(lastBuiltAt, lastBuiltAt + 0.05f, splitP)
                        drawCounter(
                            stage = stage,
                            count = built,
                            tick = tick,
                            suffix = smoothstep(SUFFIX_START, SUFFIX_END, redrawP),
                            top = origin.y + stage.height + 56f,
                            alpha = counterAlpha,
                        )
                    }
                }
            }
        }
    }
}

/** How strongly word [index]'s box lights up as the current slow-motion frame sweeps across all [count] layouts. */
private fun frameFlash(p: Float, index: Int, count: Int): Float {
    if (p < PULSE_START || p >= 1f) return 0f
    val local = (p - PULSE_START) % PULSE_PERIOD
    val hit = PULSE_SWEEP * index / (count - 1).coerceAtLeast(1)
    val t = (local - hit) / PULSE_FLASH
    if (t < 0f || t > 1f) return 0f
    // Fade out before the track ends so the last frame rests clean.
    val tail = 1f - smoothstep(0.93f, 0.99f, p)
    return (if (t < 0.3f) t / 0.3f else 1f - (t - 0.3f) / 0.7f) * tail
}

private fun DrawScope.drawOutline(word: MiniWord, segment: Path, measure: PathMeasure, drawn: Float, at: Offset, color: Color) {
    if (drawn <= 0.002f) return
    val stroke = Stroke(width = 2.5f)
    translate(at.x, at.y) {
        if (drawn >= 1f) {
            drawPath(word.outline, color = color, style = stroke)
        } else {
            segment.reset()
            measure.setPath(word.outline, false)
            measure.getSegment(0f, word.outlineLength * easeInOutCubic(drawn), segment, true)
            drawPath(segment, color = color, style = stroke)
        }
    }
}

private fun DrawScope.drawCounter(stage: MiniStage, count: Int, tick: Float, suffix: Float, top: Float, alpha: Float) {
    // Centred on "N layouts" (the digit slot and plural are reserved, so counting never shifts it); when
    // the " / frame" suffix fades in, the label glides left to stay centred with it.
    val digitW = stage.digits.maxOf { it.size.width }.toFloat()
    val visibleW = digitW + stage.layoutWord.size.width + stage.plural.size.width + stage.perFrame.size.width * suffix
    val left = (size.width - visibleW) / 2f
    val h = stage.digits[0].size.height.toFloat()
    val shown = count.coerceIn(0, 9)
    clipRect(left - 4f, top, left + digitW + 4f, top + h) {
        val rise = h * 0.8f
        // Before the first box closes there is no digit yet; "1" rolls in from below when it does.
        if (tick < 1f && shown > 1) {
            drawText(stage.digits[shown - 1], topLeft = Offset(left, top - rise * tick), alpha = alpha * (1f - tick))
        }
        if (shown > 0) drawText(stage.digits[shown], topLeft = Offset(left, top + rise * (1f - tick)), alpha = alpha * tick)
    }
    var x = left + digitW
    drawText(stage.layoutWord, topLeft = Offset(x, top), alpha = alpha)
    x += stage.layoutWord.size.width
    val pluralLevel = when {
        count >= 3 -> 1f
        count == 2 -> tick
        else -> 0f
    }
    drawText(stage.plural, topLeft = Offset(x, top), alpha = alpha * pluralLevel)
    x += stage.plural.size.width
    if (suffix > 0.002f) {
        drawText(stage.perFrame, topLeft = Offset(x - 14f * (1f - suffix), top), alpha = alpha * suffix)
    }
}

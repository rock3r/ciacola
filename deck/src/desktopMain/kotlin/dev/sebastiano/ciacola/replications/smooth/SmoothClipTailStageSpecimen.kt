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
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Constraints
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import dev.sebastiano.ciacola.document.TrackHandle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

const val SMOOTH_CLIP_TAIL_STAGE_REF: String = "smooth.clipTailStage"

private const val LTR_ANSWER =
    "Sure! New words fade in one by one, so the whole answer streams in calmly instead of popping onto the screen."
private const val RTL_ANSWER = "In Hebrew, שלום עולם means “hello world”."

// LTR stream: one word every 260 ms, each fading over 1,040 ms, so about four words are mid-fade at once.
private const val LTR_STAGGER_MS = 260f
private const val LTR_FADE_MS = 1_040f
private const val LTR_FREEZE_MS = 10 * LTR_STAGGER_MS + 0.1f * LTR_FADE_MS

// RTL stream freezes once "שלום" settles while "עולם", "means" and "hello" are still fading.
private const val RTL_STAGGER_MS = 380f
private const val RTL_FADE_MS = 1_140f
private const val RTL_FREEZE_MS = 5 * RTL_STAGGER_MS + 0.15f * RTL_FADE_MS

// The clip edge glides across a word during the last part of its fade instead of jumping.
private const val GLIDE_FROM_ALPHA = 0.9f

private const val STREAM_TRACK_MS = 3_400
private const val LAYER_TRACK_MS = 5_600
private const val RTL_TRACK_MS = 4_400

// Beat 1 (`layer` track) phases, as fractions of the track.
private const val LIFT_END = 0.14f
private const val MERGE_START = 0.27f
private const val MERGE_END = 0.41f
private const val RESUME_END = 1f

// Beat 2 (`rtl` track) phases, as fractions of the track.
private const val RTL_SWAP_END = 0.12f
private const val RTL_STREAM_START = 0.10f
private const val RTL_STREAM_END = 0.68f
private const val RTL_MARK_START = 0.72f
private const val RTL_MARK_END = 0.84f

private class WordSlot(val start: Int, val end: Int, val line: Int, val rect: Rect, val rtl: Boolean)

private class StageText(val layout: TextLayoutResult, val words: List<WordSlot>) {
    val lineHeight: Float = layout.getLineBottom(0) - layout.getLineTop(0)

    fun lineLeft(line: Int): Float = words.filter { it.line == line }.minOf { it.rect.left }

    fun lineRight(line: Int): Float = words.filter { it.line == line }.maxOf { it.rect.right }

    /** Where a naive "end of the settled prefix" cursor lands after [index]: right of LTR words, left of RTL ones. */
    fun edgeAfter(index: Int): Float = words[index].let { if (it.rtl) it.rect.left else it.rect.right }
}

private fun measureStage(
    measurer: TextMeasurer,
    text: String,
    style: TextStyle,
    maxWidthPx: Int,
    softWrap: Boolean = true,
): StageText {
    val layout = measurer.measure(
        text = AnnotatedString(text),
        style = style,
        softWrap = softWrap,
        constraints = Constraints(maxWidth = maxWidthPx),
    )
    val firstSpace = text.indexOf(' ')
    val halfGap = if (firstSpace >= 0) layout.getBoundingBox(firstSpace).width / 2f else 6f
    val words = mutableListOf<WordSlot>()
    var i = 0
    while (i < text.length) {
        if (text[i] == ' ') {
            i++
            continue
        }
        val start = i
        while (i < text.length && text[i] != ' ') i++
        var left = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        for (c in start until i) {
            val box = layout.getBoundingBox(c)
            left = min(left, box.left)
            right = max(right, box.right)
        }
        val line = layout.getLineForOffset(start)
        words += WordSlot(
            start = start,
            end = i,
            line = line,
            rect = Rect(left - halfGap, layout.getLineTop(line), right + halfGap, layout.getLineBottom(line)),
            rtl = layout.getBidiRunDirection(start) == ResolvedTextDirection.Rtl,
        )
    }
    return StageText(layout, words)
}

private fun wordAlpha(index: Int, timeMs: Float, staggerMs: Float, fadeMs: Float): Float =
    ((timeMs - index * staggerMs) / fadeMs).coerceIn(0f, 1f)

private fun wordArrived(index: Int, timeMs: Float, staggerMs: Float): Boolean = timeMs >= index * staggerMs

/** Constant speed, then a quadratic slow-down to a held freeze frame. */
private fun linearThenDecel(p: Float, linearPart: Float = 0.6f): Float {
    val t = p.coerceIn(0f, 1f)
    val v = 1f / (linearPart + (1f - linearPart) / 2f)
    if (t < linearPart) return v * t
    val d = t - linearPart
    return (v * linearPart + v * d - v * d * d / (2f * (1f - linearPart))).coerceAtMost(1f)
}

/** Quadratic speed-up out of a freeze frame, then constant speed. */
private fun accelThenLinear(p: Float, rampPart: Float = 0.2f): Float {
    val t = p.coerceIn(0f, 1f)
    val v = 1f / (1f - rampPart / 2f)
    return if (t < rampPart) v * t * t / (2f * rampPart) else v * (rampPart / 2f + (t - rampPart))
}

private fun phase(p: Float, from: Float, to: Float): Float = ((p - from) / (to - from)).coerceIn(0f, 1f)

private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

/**
 * The prefix clip as the settled lines plus a partial line ending at [edgeX]. [settled] counts fully settled
 * words; [gliding] is the index of the word the edge is currently sweeping across (or -1).
 */
private class ClipState(val settled: Int, val gliding: Int, val line: Int, val edgeX: Float)

private fun clipState(stage: StageText, alphas: FloatArray): ClipState {
    val words = stage.words
    var settled = 0
    while (settled < words.size && alphas[settled] >= 1f) settled++
    val gliding = if (settled < words.size && alphas[settled] > GLIDE_FROM_ALPHA) settled else -1
    if (gliding >= 0) {
        val w = words[gliding]
        val f = smoothstep(GLIDE_FROM_ALPHA, 1f, alphas[gliding])
        val from = if (gliding > 0 && words[gliding - 1].line == w.line) {
            stage.edgeAfter(gliding - 1)
        } else {
            stage.lineLeft(w.line)
        }
        return ClipState(settled, gliding, w.line, lerp(from, stage.edgeAfter(gliding), f))
    }
    if (settled == 0) return ClipState(0, -1, 0, stage.lineLeft(0))
    val last = words[settled - 1]
    return ClipState(settled, -1, last.line, stage.edgeAfter(settled - 1))
}

private fun clipPath(stage: StageText, clip: ClipState, origin: Offset): Path? {
    val rects = mutableListOf<Rect>()
    for (line in 0 until clip.line) {
        rects += Rect(stage.lineLeft(line), stage.layout.getLineTop(line), stage.lineRight(line), stage.layout.getLineBottom(line))
    }
    val left = stage.lineLeft(clip.line)
    if (clip.edgeX > left + 0.5f) {
        rects += Rect(left, stage.layout.getLineTop(clip.line), clip.edgeX, stage.layout.getLineBottom(clip.line))
    }
    if (rects.isEmpty()) return null
    var path = Path().apply { addRect(rects[0].translate(origin)) }
    for (r in rects.drop(1)) {
        val next = Path().apply { addRect(r.translate(origin)) }
        path = Path().apply { op(path, next, PathOperation.Union) }
    }
    return path
}

private fun DrawScope.drawWord(stage: StageText, word: WordSlot, at: Offset, alpha: Float, color: Color = Color.Unspecified) {
    if (alpha <= 0.002f) return
    val r = word.rect.translate(at)
    clipRect(r.left, r.top, r.right, r.bottom) {
        drawText(stage.layout, color = color, topLeft = at, alpha = alpha.coerceIn(0f, 1f))
    }
}

private fun DrawScope.drawClipWindow(path: Path, ink: Color, alpha: Float, dashed: PathEffect) {
    if (alpha <= 0.002f) return
    drawPath(path, color = SmoothPalette.BananaCream.copy(alpha = 0.55f * alpha))
    drawPath(path, color = ink.copy(alpha = 0.75f * alpha), style = Stroke(width = 2.5f, pathEffect = dashed))
}

private fun DrawScope.drawBrokenMark(rect: Rect, alpha: Float, dashed: PathEffect) {
    if (alpha <= 0.002f) return
    drawRoundRect(
        color = SmoothPalette.StrawberryRed.copy(alpha = alpha),
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = CornerRadius(10f, 10f),
        style = Stroke(width = 3.5f, pathEffect = dashed),
    )
}

/**
 * `s32` "Clip prefix + additive tail": a streamed answer whose settled prefix is drawn through a rectangular
 * clip on the host text (beat 0), the fading tail lifted out as a separate additive layer and merged back
 * (beat 1), and the same approach on a mixed Hebrew/Latin line where the clip and tail land in the wrong
 * places (beat 2). Text layouts are measured once per width; frames only clip and redraw them.
 */
internal fun SpecimenBuilder.registerClipTailStageSpecimen() {
    val stream = track(name = "stream", beat = 0, durationMs = STREAM_TRACK_MS, delayMs = 500, curve = Curve.Preset("linear"))
    val layer = track(name = "layer", beat = 1, durationMs = LAYER_TRACK_MS, delayMs = 150, curve = Curve.Preset("linear"))
    val rtl = track(name = "rtl", beat = 2, durationMs = RTL_TRACK_MS, curve = Curve.Preset("linear"))

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val settledFrames = reducedMotion || purpose == RenderPurpose.Still
        fun progress(handle: TrackHandle): Float =
            if (settledFrames) (if (beat >= handle.beat) 1f else 0f) else handle().coerceIn(0f, 1f)
        val streamP = progress(stream)
        val layerP = progress(layer)
        val rtlP = progress(rtl)

        val measurer = rememberTextMeasurer(cacheSize = 8)
        ProvideSurfaceBackground(surfaceBg) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                val widthPx = constraints.maxWidth.coerceAtLeast(200)
                val ltr = remember(widthPx, tokens.ink) {
                    measureStage(
                        measurer,
                        LTR_ANSWER,
                        SmoothFonts.googleSansStyle(34f, FontWeight.Normal, color = tokens.ink, lineHeightSp = 50f),
                        (widthPx * 0.96f).toInt(),
                    )
                }
                val rtlStage = remember(widthPx, tokens.ink) {
                    measureStage(
                        measurer,
                        RTL_ANSWER,
                        SmoothFonts.googleSansStyle(48f, FontWeight.Normal, color = tokens.ink, lineHeightSp = 68f),
                        widthPx,
                        softWrap = false,
                    )
                }
                val labelStyle = remember(tokens.muted) { SmoothFonts.monoStyle(20f, FontWeight.Medium, color = tokens.muted) }
                val clipLabel = remember(labelStyle) { measurer.measure(AnnotatedString("clipRect"), labelStyle) }
                val tailLabel = remember(labelStyle) { measurer.measure(AnnotatedString("tail layer"), labelStyle) }
                val ltrAlphas = remember(ltr) { FloatArray(ltr.words.size) }
                val rtlAlphas = remember(rtlStage) { FloatArray(rtlStage.words.size) }
                val dashed = remember { PathEffect.dashPathEffect(floatArrayOf(12f, 8f)) }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    val ltrOut = 1f - smoothstep(0f, RTL_SWAP_END, rtlP)
                    if (ltrOut > 0.002f) {
                        drawLtrScene(
                            stage = ltr,
                            alphas = ltrAlphas,
                            streamP = streamP,
                            layerP = layerP,
                            sceneAlpha = ltrOut,
                            sceneDy = -18f * (1f - ltrOut),
                            ink = tokens.ink,
                            ghost = tokens.muted,
                            hairline = tokens.hairline,
                            clipLabel = clipLabel,
                            tailLabel = tailLabel,
                            dashed = dashed,
                        )
                    }
                    val rtlIn = smoothstep(RTL_SWAP_END * 0.5f, RTL_SWAP_END + 0.05f, rtlP)
                    if (rtlIn > 0.002f) {
                        drawRtlScene(
                            stage = rtlStage,
                            alphas = rtlAlphas,
                            rtlP = rtlP,
                            sceneAlpha = rtlIn,
                            sceneDy = 18f * (1f - rtlIn),
                            ink = tokens.ink,
                            dashed = dashed,
                        )
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawLtrScene(
    stage: StageText,
    alphas: FloatArray,
    streamP: Float,
    layerP: Float,
    sceneAlpha: Float,
    sceneDy: Float,
    ink: Color,
    ghost: Color,
    hairline: Color,
    clipLabel: TextLayoutResult,
    tailLabel: TextLayoutResult,
    dashed: PathEffect,
) {
    val lineH = stage.lineHeight
    val liftDy = -lineH * 1.55f
    val liftDx = 28f
    val liftRoom = -liftDy + 16f
    val textH = stage.layout.size.height.toFloat()
    val origin = Offset(
        x = (size.width - stage.layout.size.width) / 2f,
        y = (size.height - (liftRoom + textH)) / 2f + liftRoom + sceneDy,
    )

    // Beat 0 streams up to a freeze frame; beat 1 resumes it once the tail layer has merged back.
    val resumeP = phase(layerP, MERGE_END, RESUME_END)
    val endMs = (stage.words.size - 1) * LTR_STAGGER_MS + LTR_FADE_MS
    val timeMs = if (layerP <= MERGE_END) {
        LTR_FREEZE_MS * linearThenDecel(streamP)
    } else {
        lerp(LTR_FREEZE_MS, endMs, accelThenLinear(resumeP))
    }
    for (i in stage.words.indices) alphas[i] = wordAlpha(i, timeMs, LTR_STAGGER_MS, LTR_FADE_MS)
    val clip = clipState(stage, alphas)

    val tailOn = layerP > 0f
    val lift = easeInOutCubic(phase(layerP, 0f, LIFT_END)) * (1f - easeInOutCubic(phase(layerP, MERGE_START, MERGE_END)))
    val tailReveal = smoothstep(0f, LIFT_END, layerP)
    val ghostAlpha = if (tailOn) 0.22f * (1f - smoothstep(MERGE_START, MERGE_END, layerP)) else 0.22f
    val windowAlpha = sceneAlpha * (1f - smoothstep(0.86f, 1f, resumeP))
    val labelAlpha = sceneAlpha * (1f - smoothstep(0f, 0.12f, resumeP))

    val path = clipPath(stage, clip, origin)
    if (path != null) drawClipWindow(path, ink, windowAlpha, dashed)
    if (labelAlpha > 0.002f && streamP > 0f) {
        val first = stage.words.first().rect.translate(origin)
        drawText(clipLabel, topLeft = Offset(first.left, first.top - clipLabel.size.height - 6f), alpha = labelAlpha * smoothstep(0f, 0.15f, streamP))
    }

    // Unsettled words: ghosts where the clip leaves a gap; in beat 1 the additive tail draws them at their own alpha.
    val liftOffset = Offset(liftDx * lift, liftDy * lift)
    if (lift > 0.002f) drawTailSheets(stage, alphas, clip.settled, origin + liftOffset, hairline, ink, lift * sceneAlpha, tailLabel)
    for (i in clip.settled until stage.words.size) {
        if (!wordArrived(i, timeMs, LTR_STAGGER_MS)) break
        val w = stage.words[i]
        val ghostLevel = ghostAlpha * smoothstep(0f, 0.3f, alphas[i]) * sceneAlpha
        drawWord(stage, w, origin, ghostLevel, ghost)
        if (tailOn) drawWord(stage, w, origin + liftOffset, alphas[i] * tailReveal * sceneAlpha)
    }

    // Host text through the prefix clip: everything inside is full ink.
    if (path != null) {
        clipPath(path) { drawText(stage.layout, topLeft = origin, alpha = sceneAlpha) }
    }
}

private fun DrawScope.drawTailSheets(
    stage: StageText,
    alphas: FloatArray,
    settled: Int,
    at: Offset,
    hairline: Color,
    ink: Color,
    alpha: Float,
    tailLabel: TextLayoutResult,
) {
    var labelDrawn = false
    val tail = stage.words.drop(settled).filterIndexed { k, _ -> alphas[settled + k] > 0f }
    for (line in tail.map { it.line }.distinct()) {
        val onLine = tail.filter { it.line == line }
        val r = Rect(
            onLine.minOf { it.rect.left } - 14f,
            onLine.minOf { it.rect.top } - 8f,
            onLine.maxOf { it.rect.right } + 14f,
            onLine.maxOf { it.rect.bottom } + 8f,
        ).translate(at)
        drawRoundRect(color = ink.copy(alpha = 0.035f * alpha), topLeft = r.topLeft, size = r.size, cornerRadius = CornerRadius(14f, 14f))
        drawRoundRect(
            color = hairline.copy(alpha = hairline.alpha * alpha * 1.6f),
            topLeft = r.topLeft,
            size = r.size,
            cornerRadius = CornerRadius(14f, 14f),
            style = Stroke(width = 2f),
        )
        if (!labelDrawn) {
            drawText(tailLabel, topLeft = Offset(r.left + 4f, r.top - tailLabel.size.height - 6f), alpha = alpha)
            labelDrawn = true
        }
    }
}

private fun DrawScope.drawRtlScene(
    stage: StageText,
    alphas: FloatArray,
    rtlP: Float,
    sceneAlpha: Float,
    sceneDy: Float,
    ink: Color,
    dashed: PathEffect,
) {
    val origin = Offset(
        x = (size.width - stage.layout.size.width) / 2f,
        y = (size.height - stage.layout.size.height) / 2f + sceneDy,
    )
    val timeMs = RTL_FREEZE_MS * linearThenDecel(phase(rtlP, RTL_STREAM_START, RTL_STREAM_END))
    for (i in stage.words.indices) alphas[i] = wordAlpha(i, timeMs, RTL_STAGGER_MS, RTL_FADE_MS)
    val clip = clipState(stage, alphas)

    val path = clipPath(stage, clip, origin)
    if (path != null) drawClipWindow(path, ink, sceneAlpha, dashed)

    // The tail layer assumes the tail starts at the clip edge and runs rightwards in logical order.
    // That holds for Latin, but in the Hebrew run it draws words where other words belong.
    val words = stage.words
    var cursor = if (clip.settled == 0) stage.lineLeft(0) else stage.edgeAfter(clip.settled - 1)
    var wrongTail: Rect? = null
    for (i in clip.settled until words.size) {
        if (!wordArrived(i, timeMs, RTL_STAGGER_MS)) break
        val w = words[i]
        val shift = cursor - w.rect.left
        val misplaced = abs(shift) > 1f
        var a = alphas[i]
        if (i == clip.gliding) {
            val f = smoothstep(GLIDE_FROM_ALPHA, 1f, alphas[i])
            if (misplaced) a *= 1f - f
            // Later tail words drift towards where they land once this word has settled.
            cursor = lerp(cursor + w.rect.width, stage.edgeAfter(i), f)
        } else {
            cursor += w.rect.width
        }
        drawWord(stage, w, origin + Offset(shift, 0f), a * sceneAlpha)
        if (misplaced && wrongTail == null && i != clip.gliding) wrongTail = w.rect.translate(Offset(shift, 0f))
    }

    if (path != null) clipPath(path) { drawText(stage.layout, topLeft = origin, alpha = sceneAlpha) }

    // Red marks: an unsettled word drawn at full ink inside the clip, and the tail drawing over a settled word's place.
    val mark = smoothstep(RTL_MARK_START, RTL_MARK_END, rtlP) * sceneAlpha
    if (mark > 0.002f) {
        val leakedIndex = (clip.settled until words.size).firstOrNull { idx ->
            val r = words[idx].rect
            r.left < clip.edgeX - 1f && r.right <= clip.edgeX + 1f && words[idx].line == clip.line && alphas[idx] < 1f
        }
        val inset = 4f
        if (leakedIndex != null) {
            val r = words[leakedIndex].rect.translate(origin)
            drawBrokenMark(Rect(r.left + inset, r.top + 6f, r.right - inset, r.bottom - 6f), mark, dashed)
        }
        wrongTail?.let {
            val r = it.translate(origin)
            drawBrokenMark(Rect(r.left + inset, r.top + 6f, r.right - inset, r.bottom - 6f), mark, dashed)
        }
    }
}

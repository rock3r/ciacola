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
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import dev.sebastiano.ciacola.document.SpecimenBuilder
import kotlin.math.sin

const val SMOOTH_SHAPER_BLOBS_REF: String = "smooth.shaperBlobs"

private const val BLOB_SENTENCE = "Sunlight filters through tall cedar branches"

private const val SHAPE_TRACK_MS = 2_800
private const val CUT_TRACK_MS = 3_400
private const val REPLAY_TRACK_MS = 4_800

// Beat 0 (`shape`): loose characters slide together into one shaped run, then the run outline draws.
private const val LOOSE_IN_END = 0.18f
private const val CONVERGE_START = 0.22f
private const val CONVERGE_END = 0.62f
private const val RUN_OUTLINE_START = 0.62f
private const val RUN_OUTLINE_END = 0.92f

// Beat 1 (`cut`): the cache tray draws, cut lines come down at word gaps, the blobs drop into the tray.
private const val TRAY_END = 0.22f
private const val CUT_START = 0.16f
private const val CUT_END = 0.46f
private const val CUT_DRAW = 0.12f
private const val DROP_START = 0.44f
private const val DROP_END = 0.96f
private const val DROP_LENGTH = 0.26f

// Beat 2 (`replay`): every slow-motion frame draws each cached blob at its own alpha.
private const val REPLAY_FADE_START = 0.06f
private const val REPLAY_STAGGER = 0.09f
private const val REPLAY_FADE = 0.30f
private const val REPLAY_SWEEP_START = 0.04f

private class Blob(val start: Int, val end: Int, val rect: Rect)

private class BlobStage(
    val run: TextLayoutResult,
    val charRects: List<Rect>,
    val looseX: FloatArray,
    /** Each character laid out on its own, so loose characters draw whole instead of being sliced out of the run. */
    val charLayouts: List<TextLayoutResult?>,
    val blobs: List<Blob>,
    val cutXs: FloatArray,
    val runOutline: Path,
    val blobOutlines: List<Path>,
    val dropSpread: Float,
)

private fun measureBlobStage(measurer: TextMeasurer, styleAt: (Float) -> TextStyle, maxWidth: Float): BlobStage {
    var style = styleAt(64f)
    var run = measurer.measure(AnnotatedString(BLOB_SENTENCE), style, softWrap = false)
    // Loose characters sit 45% further apart than shaped ones; size the type so that loose row still fits.
    val looseScale = 1.45f
    if (run.size.width * looseScale > maxWidth) {
        style = styleAt(64f * maxWidth / (run.size.width * looseScale))
        run = measurer.measure(AnnotatedString(BLOB_SENTENCE), style, softWrap = false)
    }
    val h = run.size.height.toFloat()
    val charRects = BLOB_SENTENCE.indices.map { i -> run.getBoundingBox(i).let { Rect(it.left, 0f, it.right, h) } }
    val width = run.size.width.toFloat()
    val looseX = FloatArray(BLOB_SENTENCE.length) { i -> (charRects[i].left - width / 2f) * looseScale + width / 2f }
    val blobs = mutableListOf<Blob>()
    var i = 0
    while (i < BLOB_SENTENCE.length) {
        if (BLOB_SENTENCE[i] == ' ') {
            i++
            continue
        }
        val s = i
        while (i < BLOB_SENTENCE.length && BLOB_SENTENCE[i] != ' ') i++
        blobs += Blob(s, i, Rect(charRects[s].left - 6f, -6f, charRects[i - 1].right + 6f, h + 6f))
    }
    val cutXs = FloatArray(blobs.size - 1) { k -> (blobs[k].rect.right + blobs[k + 1].rect.left) / 2f }
    return BlobStage(
        run = run,
        charRects = charRects,
        looseX = looseX,
        charLayouts = BLOB_SENTENCE.map { c ->
            if (c == ' ') null else measurer.measure(AnnotatedString(c.toString()), style, softWrap = false)
        },
        blobs = blobs,
        cutXs = cutXs,
        runOutline = clockwiseOutline(Rect(-14f, -10f, width + 14f, h + 10f), 16f),
        blobOutlines = blobs.map { clockwiseOutline(it.rect, 12f) },
        dropSpread = h * 0.35f,
    )
}

/**
 * `s37` intro for Attempt #7: SkShaper turns loose characters into one shaped glyph run (beat 0), the run is cut at
 * the word gaps into TextBlobs that drop into a cache (beat 1), and every slow-motion frame redraws the cached blobs
 * at their own alpha (beat 2). The run is shaped (measured) once; frames only clip, translate and redraw it.
 */
internal fun SpecimenBuilder.registerShaperBlobsSpecimen() {
    val shape = track(name = "shape", beat = 0, durationMs = SHAPE_TRACK_MS, delayMs = 400, curve = Curve.Preset("linear"))
    val cut = track(name = "cut", beat = 1, durationMs = CUT_TRACK_MS, delayMs = 100, curve = Curve.Preset("linear"))
    val replay = track(name = "replay", beat = 2, durationMs = REPLAY_TRACK_MS, delayMs = 100, curve = Curve.Preset("linear"))

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val shapeP = introProgress(shape)
        val cutP = introProgress(cut)
        val replayP = introProgress(replay)
        val measurer = rememberTextMeasurer(cacheSize = 4)

        ProvideSurfaceBackground(surfaceBg) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                val widthPx = constraints.maxWidth.coerceAtLeast(200).toFloat()
                val stage = remember(tokens.ink, widthPx) {
                    measureBlobStage(
                        measurer,
                        { sp -> SmoothFonts.googleSansStyle(sp, FontWeight.Medium, color = tokens.ink, lineHeightSp = sp * 1.3f) },
                        widthPx * 0.94f,
                    )
                }
                val segment = remember { Path() }
                val measure = remember { PathMeasure() }
                val dashed = remember { PathEffect.dashPathEffect(floatArrayOf(10f, 8f)) }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    val runH = stage.run.size.height.toFloat()
                    val runAt = Offset((size.width - stage.run.size.width) / 2f, size.height * 0.16f)
                    val trayTop = size.height * 0.60f
                    val dropDy = trayTop + 24f - runAt.y

                    drawShapeBeat(stage, runAt, shapeP, cutP, tokens.ink, tokens.hairline, segment, measure)
                    if (cutP > 0f) {
                        drawCache(stage, runAt, trayTop, runH, dropDy, cutP, replayP, tokens.hairline, dashed, segment, measure)
                    }
                }
            }
        }
    }
}

/** Beat 0: loose characters converge into the shaped run and a single outline draws around it (until the cut). */
private fun DrawScope.drawShapeBeat(
    stage: BlobStage,
    at: Offset,
    shapeP: Float,
    cutP: Float,
    ink: Color,
    hairline: Color,
    segment: Path,
    measure: PathMeasure,
) {
    // From the cut on, the blobs (the cache pass) draw the row instead.
    val appear = smoothstep(0f, LOOSE_IN_END, shapeP)
    val converge = easeInOutCubic(introPhase(shapeP, CONVERGE_START, CONVERGE_END))
    if (cutP > 0f) {
        // Drawn by drawCache.
    } else if (appear > 0.002f) {
        val h = stage.run.size.height.toFloat()
        // Loose characters land exactly on their shaped positions, then hand over to the run (sub-pixel swap).
        if (converge < 1f) {
            for (i in BLOB_SENTENCE.indices) {
                val glyph = stage.charLayouts[i] ?: continue
                val r = stage.charRects[i]
                val jitter = sin(i * 2.17f) * h * 0.22f
                val dx = (stage.looseX[i] - r.left) * (1f - converge)
                val dy = (jitter + (1f - appear) * 18f) * (1f - converge)
                drawText(glyph, topLeft = at + Offset(r.left + dx, dy), alpha = appear)
            }
        } else {
            drawText(stage.run, topLeft = at)
        }
    }
    // The single run outline, which the cut beat splits into per-word outlines.
    val runOutline = introPhase(shapeP, RUN_OUTLINE_START, RUN_OUTLINE_END)
    val splitFade = 1f - smoothstep(CUT_START, CUT_END, cutP)
    if (runOutline > 0f && splitFade > 0.002f) {
        translate(at.x, at.y) {
            drawOutlinePart(stage.runOutline, runOutline, segment, measure, hairline.copy(alpha = hairline.alpha * splitFade))
        }
    }
}

private fun DrawScope.drawCache(
    stage: BlobStage,
    runAt: Offset,
    trayTop: Float,
    runH: Float,
    dropDy: Float,
    cutP: Float,
    replayP: Float,
    hairline: Color,
    dashed: PathEffect,
    segment: Path,
    measure: PathMeasure,
) {
    val n = stage.blobs.size
    // The cache tray: a long slate outline under the run.
    val trayRect = Rect(
        runAt.x - 40f - stage.dropSpread * (n - 1) / 2f,
        trayTop,
        runAt.x + stage.run.size.width + 40f + stage.dropSpread * (n - 1) / 2f,
        trayTop + runH + 48f,
    )
    val trayOutline = clockwiseOutline(trayRect, 22f)
    val trayDrawn = introPhase(cutP, 0f, TRAY_END)
    drawRoundRect(
        color = SmoothPalette.OliveSlate.copy(alpha = 0.06f * smoothstep(0f, TRAY_END, cutP)),
        topLeft = trayRect.topLeft,
        size = trayRect.size,
        cornerRadius = CornerRadius(22f, 22f),
    )
    drawOutlinePart(trayOutline, trayDrawn, segment, measure, SmoothPalette.OliveSlate.copy(alpha = 0.6f))

    // Cut lines come down at each word gap, left to right, then fade as the blobs fall away.
    val cutStagger = (CUT_END - CUT_START - CUT_DRAW) / (stage.cutXs.size - 1).coerceAtLeast(1)
    val cutFade = 1f - smoothstep(DROP_START, DROP_START + 0.12f, cutP)
    for ((k, x) in stage.cutXs.withIndex()) {
        val d = easeInOutCubic(introPhase(cutP, CUT_START + k * cutStagger, CUT_START + k * cutStagger + CUT_DRAW))
        if (d <= 0f || cutFade <= 0.002f) continue
        val top = runAt.y - 26f
        drawLine(
            color = SmoothPalette.OliveSlate.copy(alpha = 0.85f * cutFade),
            start = Offset(runAt.x + x, top),
            end = Offset(runAt.x + x, top + (runH + 52f) * d),
            strokeWidth = 3f,
            pathEffect = dashed,
        )
    }

    // Blobs: cut free, then drop straight down (the way the cut lines came) into the tray, spreading apart a little.
    val blobOutlineAlpha = smoothstep(CUT_START, CUT_END, cutP)
    val dropStagger = (DROP_END - DROP_START - DROP_LENGTH) / (n - 1).coerceAtLeast(1)
    for ((k, blob) in stage.blobs.withIndex()) {
        val f = introPhase(cutP, DROP_START + k * dropStagger, DROP_START + k * dropStagger + DROP_LENGTH)
        val fall = fallCurve(f)
        val spread = (k - (n - 1) / 2f) * stage.dropSpread * easeInOutCubic(f)
        val at = runAt + Offset(spread, dropDy * fall)
        val flash = frameSweep(replayP, k, n, REPLAY_SWEEP_START)
        if (flash > 0.002f) {
            val r = blob.rect.translate(at)
            drawRoundRect(SmoothPalette.BananaCream.copy(alpha = 0.9f * flash), r.topLeft, r.size, CornerRadius(12f, 12f))
        }
        translate(at.x, at.y) {
            drawOutlinePart(stage.blobOutlines[k], 1f, segment, measure, hairline.copy(alpha = hairline.alpha * blobOutlineAlpha))
        }
        drawBlob(stage, blob, at, 1f)

        // Beat 2: the frame draws this cached blob back in its line slot at its own alpha.
        if (replayP > 0f) {
            val start = REPLAY_FADE_START + k * REPLAY_STAGGER
            val alpha = easeOutCubic(introPhase(replayP, start, start + REPLAY_FADE))
            drawBlob(stage, blob, runAt, alpha)
        }
    }
}

/** Falls with gravity, then settles with a small, quick bounce. */
private fun fallCurve(f: Float): Float {
    if (f <= 0f) return 0f
    if (f >= 1f) return 1f
    return if (f < 0.72f) {
        val t = f / 0.72f
        t * t
    } else {
        val t = (f - 0.72f) / 0.28f
        1f - 0.05f * sin(t * Math.PI.toFloat())
    }
}

private fun DrawScope.drawBlob(stage: BlobStage, blob: Blob, at: Offset, alpha: Float) {
    if (alpha <= 0.002f) return
    val r = blob.rect.translate(at)
    clipRect(r.left, r.top, r.right, r.bottom) {
        drawText(stage.run, topLeft = at, alpha = alpha)
    }
}

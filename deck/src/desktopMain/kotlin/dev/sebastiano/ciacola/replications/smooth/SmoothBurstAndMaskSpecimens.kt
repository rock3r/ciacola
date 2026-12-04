package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextPainter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

const val SMOOTH_BURST_REPLAY_STAGE_REF: String = "smooth.burstReplayStage"

internal const val LAG_BEHIND_BURST_INTERVAL_MS: Long = 541L
internal const val LAG_BEHIND_BURST_WORDS: Int = 18
internal const val LAG_BEHIND_WORD_STAGGER_MS: Long = 40L
internal const val LAG_BEHIND_BURST_COUNT: Int = 9
internal const val LAG_BEHIND_TOTAL_WORDS: Int = LAG_BEHIND_BURST_COUNT * LAG_BEHIND_BURST_WORDS

internal fun computeLagBehindArrivedWords(
    activeMs: Long,
    totalWords: Int = LAG_BEHIND_TOTAL_WORDS,
): Int {
    val burstIndex = (activeMs.coerceAtLeast(0L) / LAG_BEHIND_BURST_INTERVAL_MS).toInt() + 1
    val safeTotal = totalWords.coerceAtLeast(1)
    val minWords = LAG_BEHIND_BURST_WORDS.coerceAtMost(safeTotal)
    return (burstIndex * LAG_BEHIND_BURST_WORDS).coerceIn(minWords, safeTotal)
}

/**
 * Remaining backlog time between [activeMs] and when the latest arrived word begins fading.
 * Reaches `2,112 ms` (`+2.1 s lag`) when burst #9 (`word 162`) lands at `4,328 ms`, then drains to `0 ms`
 * as the 40 ms stagger catches up.
 */
internal fun computeLagBehindRemainingMs(
    activeMs: Long,
    arrivedWords: Int,
    shownWords: Int,
): Long {
    if (shownWords >= arrivedWords || arrivedWords <= 0) return 0L
    val lastArrivedStartMs = (arrivedWords - 1).toLong() * LAG_BEHIND_WORD_STAGGER_MS
    return (lastArrivedStartMs - activeMs.coerceAtLeast(0L)).coerceAtLeast(0L)
}

internal fun formatLagBehindStatus(
    arrivedWords: Int,
    shownWords: Int,
    lagMs: Long,
): String {
    val base = "arrived $arrivedWords · shown $shownWords"
    return if (shownWords >= arrivedWords) {
        "$base  (caught up)"
    } else {
        val displayMs = lagMs.coerceAtLeast(100L)
        val seconds = String.format(Locale.US, "%.1f", displayMs / 1_000f)
        "$base  (+$seconds s lag)"
    }
}

internal data class LineSpanRect(
    val line: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

/**
 * Computes one tight bounding box per visual line touched by [ranges] in [layout], preventing
 * multi-line ranges from expanding into a full-width union box spanning unrelated text.
 */
internal fun computeLineBoundingRects(
    layout: TextLayoutResult,
    ranges: List<IntRange>,
): List<LineSpanRect> {
    val textLen = layout.layoutInput.text.length
    if (textLen <= 0 || ranges.isEmpty()) return emptyList()
    val perLine = LinkedHashMap<Int, FloatArray>(2)
    for (range in ranges) {
        for (ci in range) {
            if (ci < 0 || ci >= textLen) continue
            val line = layout.getLineForOffset(ci)
            val box = layout.getBoundingBox(ci)
            val acc = perLine.getOrPut(line) {
                floatArrayOf(
                    Float.POSITIVE_INFINITY,
                    Float.POSITIVE_INFINITY,
                    Float.NEGATIVE_INFINITY,
                    Float.NEGATIVE_INFINITY,
                )
            }
            if (box.left < acc[0]) acc[0] = box.left
            if (box.top < acc[1]) acc[1] = box.top
            if (box.right > acc[2]) acc[2] = box.right
            if (box.bottom > acc[3]) acc[3] = box.bottom
        }
    }
    return perLine.entries
        .sortedBy { it.key }
        .mapNotNull { (line, acc) ->
            if (acc[0].isFinite() && acc[2] > acc[0] && acc[3] > acc[1]) {
                LineSpanRect(line = line, left = acc[0], top = acc[1], right = acc[2], bottom = acc[3])
            } else {
                null
            }
        }
}

/**
 * Computes deterministic word fade start offsets via uniform burst-adaptive compression
 * `minOf(40f, ceilingMs / (burstWordCount - 1))`: short bursts (`<= 7` words) retain a `40 ms`
 * stagger, medium bursts smoothly compress toward `15 ms`, and larger bursts (e.g. `18` words at
 * `~14.7 ms/word`) stay clamped so the last word starts within [ceilingMs] (`250 ms`).
 */
internal fun computeBurstFadeStartMs(
    wordIndexInBurst: Int,
    burstWordCount: Int,
    ceilingMs: Long = 250L,
): Long {
    if (wordIndexInBurst <= 0 || burstWordCount <= 1) return 0L
    val maxSteps = (burstWordCount - 1).coerceAtLeast(1)
    val clampedIdx = wordIndexInBurst.coerceAtMost(maxSteps)
    val stepMs = minOf(40f, ceilingMs.toFloat() / maxSteps.toFloat())
    return (clampedIdx * stepMs).roundToInt().toLong().coerceIn(0L, ceilingMs)
}

private val BURST_P1_WORDS: List<String> = listOf(
    "Morning", "sunlight", "filters", "through", "the", "tall", "cedar", "trees", "along",
    "the", "quiet", "ridge", "above", "the", "misty", "mountain", "valley", "today.",
)

private val BURST_P2_WORDS: List<String> = listOf(
    "Warm", "coffee", "steams", "beside", "an", "open", "notebook", "while", "distant",
    "harbor", "bells", "echo", "softly", "across", "the", "calm", "evening", "water.",
)

/**
 * Pure deterministic loop cycle helper for `s25` (`lagBehind`), advancing linearly from `0f` to
 * `1f` during the active phase `[0, periodMs - pauseMs)` and holding at `1f` for the final
 * [pauseMs] (`2,000 ms`) pause before looping.
 */
fun computeBurstReplayCycleProgress(
    elapsedMs: Long,
    periodMs: Long = 9_000L,
    pauseMs: Long = 2_000L,
): Float {
    val safePeriod = periodMs.coerceAtLeast(1L)
    val safePause = pauseMs.coerceIn(0L, safePeriod - 1L)
    val activeMs = (safePeriod - safePause).coerceAtLeast(1L)
    val mod = ((elapsedMs % safePeriod) + safePeriod) % safePeriod
    return if (mod >= activeMs) 1f else (mod.toFloat() / activeMs.toFloat()).coerceIn(0f, 1f)
}

internal fun SpecimenBuilder.registerBurstReplayStageSpecimen() {
    val mode = choice(
        name = "mode",
        default = "gentle",
        choices = listOf("gentle", "llmBurstSnap", "lagBehind", "lagStatus", "adaptive250ms"),
        label = "Replay Mode",
    )
    val boxAlpha = float(name = "boxAlpha", default = 0f, range = 0f..1f, step = 0.05f, label = "Box Alpha")
    val astFix = float(name = "astFix", default = 0f, range = 0f..1f, step = 0.05f, label = "AST Key Fix")
    val coalesceBug = float(name = "coalesceBug", default = 0f, range = 0f..1f, step = 0.05f, label = "Coalesce Erase Bug")
    // Body size and visible line cap for the lag box, so a slide can show the whole stream at a smaller size.
    val lagBodySp = float(name = "lagBodySp", default = 22f, range = 10f..30f, step = 1f, label = "Lag Box Text Size")
    val lagMaxLines = float(name = "lagMaxLines", default = 5f, range = 1f..40f, step = 1f, label = "Lag Box Max Lines")
    val hugProgress = float(name = "hugProgress", default = 0f, range = 0f..1f, step = 0.05f, label = "Hug Line Bottom")
    // Outlines the coalesced mask runs over settled words (adaptive mode), per line.
    val settledMarks = float(name = "settledMarks", default = 0f, range = 0f..1f, step = 0.05f, label = "Settled Mask Runs")
    // The theoretical fix: trace each settled word's glyph outlines instead of a merged rect.
    val glyphMasks = float(name = "glyphMasks", default = 0f, range = 0f..1f, step = 0.05f, label = "Glyph Outline Masks")
    track(name = "snapBurst", beat = 0, durationMs = 5_200)
    track(name = "snapReplay", beat = 1, durationMs = 5_400)
    val coalesceAnim = track(name = "coalesceAnim", beat = 1, durationMs = 1_100)
    val adaptiveReveal = track(name = "adaptiveReveal", beat = 0, durationMs = 1_500)
    // Adaptive mode only: draw everything, just the text, or just the mask overlays on a transparent
    // background, so a slide can stack a separately animated mask node over a matched text node.
    val layer = choice(name = "layer", default = "all", choices = listOf("all", "text", "masks"), label = "Layer")
    // Per node, so each slide's replay can start on its own (e.g. after the incoming transition).
    val time = loop(name = "time", label = "Burst Replay Loop", periodMs = 9_000L, perNode = true, pauseMs = 2_000L)

    content {
        val activeMode = mode()
        val boxBorderAlpha = boxAlpha().coerceIn(0f, 1f)
        val astFixFrac = astFix().coerceIn(0f, 1f)
        val coalesceFrac = if (coalesceBug() > 0.01f) {
            if (reducedMotion || purpose == RenderPurpose.Still) coalesceBug().coerceIn(0f, 1f)
            else (coalesceBug() * coalesceAnim()).coerceIn(0f, 1f)
        } else {
            0f
        }
        val hugFrac = hugProgress().coerceIn(0f, 1f)
        // Paper in every mode: teal is reserved for text selection in this deck.
        val tokens = canvasTokens()
        val stillMs = when (activeMode) {
            "lagBehind", "lagStatus" -> 2_400L
            else -> 1_100L
        }
        val cycleProgress = if (reducedMotion || purpose == RenderPurpose.Still) {
            computeBurstReplayCycleProgress(stillMs, periodMs = 9_000L, pauseMs = 2_000L)
        } else {
            time.activeProgress()
        }
        // Loop s24's burst replay continuously on both beat 0 (snap bug) and beat 1 (AST fix),
        // and rewind cleanly to t = 0 when clicking from beat 0 -> beat 1 live.
        val isFixed = astFixFrac >= 0.5f
        var prevFixed by remember { mutableStateOf(isFixed) }
        var beat1PhaseOriginMs by remember { mutableStateOf<Long?>(null) }
        if (isFixed != prevFixed) {
            beat1PhaseOriginMs = if (isFixed && !reducedMotion && purpose == RenderPurpose.Present) time() else null
            prevFixed = isFixed
        }
        val llmCycleProgress = if (reducedMotion || purpose == RenderPurpose.Still) {
            cycleProgress
        } else {
            val origin = beat1PhaseOriginMs
            if (origin == null) {
                cycleProgress
            } else {
                val period = time.effectivePeriodMs().coerceAtLeast(1L)
                val pause = time.effectivePauseMs().coerceIn(0L, period - 1L)
                val shifted = ((time() - origin) % period + period) % period
                computeBurstReplayCycleProgress(shifted, periodMs = period, pauseMs = pause)
            }
        }
        val snapBurstFrac = if (reducedMotion || purpose == RenderPurpose.Still) {
            3_200f / 5_200f
        } else {
            llmCycleProgress
        }
        val snapReplayFrac = if (reducedMotion || purpose == RenderPurpose.Still) {
            0.58f
        } else {
            llmCycleProgress
        }
        val adaptiveRevealFrac = if (reducedMotion || purpose == RenderPurpose.Still) {
            1f
        } else {
            adaptiveReveal().coerceIn(0f, 1f)
        }

        // Single consistent body style and padding across the entire s23->s26 chain so magicMove never re-typesets.
        val unifiedStyle = SmoothFonts.bodyStyle(22f, FontWeight.Normal, color = tokens.ink, lineHeightSp = 31f)

        val overlay = activeMode == "adaptive250ms" && layer() == "masks"
        ProvideSurfaceBackground(tokens.background) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (overlay) Modifier else Modifier.background(tokens.background))
                    .then(stageInteractiveModifier()),
            ) {
                when (activeMode) {
                    "gentle" -> GentleDstOutLayerView(
                        cycleProgress = cycleProgress,
                        textStyle = unifiedStyle,
                        tokens = tokens,
                    )
                    "llmBurstSnap" -> LlmBurstSnapView(
                        boxBorderAlpha = boxBorderAlpha,
                        astFixFrac = astFixFrac,
                        snapBurstFrac = snapBurstFrac,
                        snapReplayFrac = snapReplayFrac,
                        textStyle = unifiedStyle,
                        tokens = tokens,
                    )
                    "lagBehind" -> LagBehindMeasuredBoxView(
                        cycleProgress = cycleProgress,
                        boxBorderAlpha = boxBorderAlpha,
                        coalesceFrac = coalesceFrac,
                        maxLines = lagMaxLines().toInt(),
                        textStyle = SmoothFonts.bodyStyle(lagBodySp(), FontWeight.Normal, color = tokens.ink, lineHeightSp = lagBodySp() * 31f / 22f),
                        tokens = tokens,
                    )
                    "lagStatus" -> LagBehindStatusView(cycleProgress = cycleProgress, tokens = tokens)
                    else -> Adaptive250MsView(
                        adaptiveRevealFrac = adaptiveRevealFrac,
                        boxBorderAlpha = boxBorderAlpha,
                        hugFrac = hugFrac,
                        coalesceFrac = coalesceFrac,
                        coalesceStrength = coalesceBug().coerceIn(0f, 1f),
                        balloonProgress = if (reducedMotion || purpose == RenderPurpose.Still) 1f else coalesceAnim().coerceIn(0f, 1f),
                        settledMarks = settledMarks().coerceIn(0f, 1f),
                        glyphMasks = glyphMasks().coerceIn(0f, 1f),
                        layer = layer(),
                        hideFixMarkers = settledMarks() > 0.01f || glyphMasks() > 0.01f || layer() != "all",
                        textStyle = unifiedStyle,
                        tokens = tokens,
                    )
                }
            }
        }
    }
}

@Composable
private fun GentleDstOutLayerView(
    cycleProgress: Float,
    textStyle: TextStyle,
    tokens: SmoothCanvasTokens,
) {
    val localMs = (cycleProgress * 3_500f).toLong()
    val words = remember {
        listOf(
            "Sunlight", "filters", "slowly", "through", "tall", "cedar", "branches", "above",
            "the", "winding", "mountain", "trail", "while", "distant", "birds", "call",
            "across", "the", "quiet", "valley.",
        )
    }
    val wordAlphas = remember(localMs) {
        FloatArray(words.size) { idx ->
            easeOutCubic(((localMs - idx * 45L).toFloat() / 220f).coerceIn(0f, 1f))
        }
    }
    val measurer = rememberTextMeasurer(cacheSize = 8)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        contentAlignment = Alignment.TopStart,
    ) {
        val density = LocalDensity.current
        val maxW = with(density) { maxWidth.roundToPx().coerceAtLeast(100) }
        val measured = rememberMeasuredWordsLayout(words, textStyle, maxW, measurer)
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawMeasuredWords(
                measured = measured,
                visibleWordCount = words.size,
                baseColor = tokens.ink,
                colorOf = { tokens.ink },
                alphaOf = { idx -> wordAlphas[idx].coerceAtLeast(0.08f) },
            )
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 5f))
            for (idx in words.indices) {
                val reveal = wordAlphas[idx]
                if (reveal >= 0.96f) continue
                val pendingStrength = (1f - reveal).coerceIn(0.18f, 1f)
                val rect = measured.wordBoundsByIndex[idx] ?: continue
                val padX = 4f
                val padY = 2f
                val rectTopLeft = Offset((rect.left - padX).coerceAtLeast(0f), (rect.top - padY).coerceAtLeast(0f))
                val rectSize = Size(
                    width = (rect.right - rect.left + padX * 2f).coerceAtMost(size.width - rectTopLeft.x),
                    height = (rect.bottom - rect.top + padY * 2f).coerceAtMost(size.height - rectTopLeft.y),
                )
                drawRoundRect(
                    color = SmoothPalette.GhostWhite.copy(alpha = 0.24f * pendingStrength),
                    topLeft = rectTopLeft,
                    size = rectSize,
                    cornerRadius = CornerRadius(4f, 4f),
                )
                drawRoundRect(
                    color = SmoothPalette.OliveInk.copy(alpha = 0.72f * pendingStrength),
                    topLeft = rectTopLeft,
                    size = rectSize,
                    cornerRadius = CornerRadius(4f, 4f),
                    style = Stroke(width = 2f, pathEffect = dashEffect),
                )
            }
        }
    }
}

@Composable
private fun LlmBurstSnapView(
    boxBorderAlpha: Float,
    astFixFrac: Float,
    snapBurstFrac: Float,
    snapReplayFrac: Float,
    textStyle: TextStyle,
    tokens: SmoothCanvasTokens,
) {
    val fixed = astFixFrac >= 0.5f
    val localMs = if (fixed) {
        (snapReplayFrac * 5_400f).toLong()
    } else {
        (snapBurstFrac * 5_200f).toLong()
    }
    val p2StartMs = 2_000L
    val p2Started = localMs >= p2StartMs
    val wordStaggerMs = 160L
    val wordFadeMs = 360f
    val measurer = rememberTextMeasurer(cacheSize = 8)
    val density = LocalDensity.current

    val p1Alphas = remember(localMs, fixed) {
        FloatArray(BURST_P1_WORDS.size) { idx ->
            val naturalAlpha = easeOutCubic(((localMs - idx * wordStaggerMs).toFloat() / wordFadeMs).coerceIn(0f, 1f))
            if (!fixed && p2Started) 1f else naturalAlpha.coerceAtLeast(0.08f)
        }
    }
    val p1Snapped = remember(p2Started, fixed) {
        BooleanArray(BURST_P1_WORDS.size) { idx ->
            val preSnapAlpha = easeOutCubic(((p2StartMs - idx * wordStaggerMs).toFloat() / wordFadeMs).coerceIn(0f, 1f))
            !fixed && p2Started && preSnapAlpha < 0.85f
        }
    }
    val p2Alphas = remember(localMs, p2Started) {
        FloatArray(BURST_P2_WORDS.size) { idx ->
            if (!p2Started) 0f
            else easeOutCubic(((localMs - p2StartMs - idx * wordStaggerMs).toFloat() / wordFadeMs).coerceIn(0f, 1f)).coerceAtLeast(0.08f)
        }
    }

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopStart,
    ) {
        val padPx = with(density) { 20.dp.roundToPx() }
        val innerMaxW = (with(density) { maxWidth.roundToPx() } - padPx * 2).coerceAtLeast(100)
        val p1Measured = rememberMeasuredWordsLayout(BURST_P1_WORDS, textStyle, innerMaxW, measurer)
        val p2Measured = rememberMeasuredWordsLayout(BURST_P2_WORDS, textStyle, innerMaxW, measurer)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .border(1.5.dp, SmoothPalette.DustyOlive.copy(alpha = boxBorderAlpha), RoundedCornerShape(6.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.Top),
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(with(density) { p1Measured.layout.size.height.toDp() }),
            ) {
                for (box in p1Measured.wordBoxes) {
                    if (p1Snapped[box.wordIndex]) {
                        drawRect(
                            color = SmoothPalette.StrawberryRed.copy(alpha = 0.14f),
                            topLeft = Offset(box.left, box.top),
                            size = Size(box.right - box.left, box.bottom - box.top),
                        )
                    }
                }
                drawMeasuredWords(
                    measured = p1Measured,
                    visibleWordCount = BURST_P1_WORDS.size,
                    baseColor = tokens.ink,
                    colorOf = { idx -> if (p1Snapped[idx]) SmoothPalette.StrawberryRed else tokens.ink },
                    alphaOf = { idx -> if (p1Snapped[idx]) 1f else p1Alphas[idx] },
                )
            }

            if (p2Started) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(with(density) { p2Measured.layout.size.height.toDp() }),
                ) {
                    drawMeasuredWords(
                        measured = p2Measured,
                        visibleWordCount = BURST_P2_WORDS.size,
                        baseColor = tokens.ink,
                        colorOf = { tokens.ink },
                        alphaOf = { idx -> p2Alphas[idx] },
                    )
                }
            }
        }
    }
}

private val LAG_BEHIND_EXTRA_WORDS: List<String> = listOf(
    "A", "small", "wooden", "boat", "drifts", "past", "the", "stone", "pier", "while", "silver",
    "ripples", "widen", "gently", "across", "the", "bay.", "Farther", "out,", "three", "fishing",
    "trawlers", "turn", "toward", "the", "lighthouse", "headland", "as", "cool", "evening",
    "breezes", "sweep", "down", "from", "the", "dark", "pine", "hills.", "Along", "the",
    "boardwalk,", "warm", "amber", "lanterns", "begin", "to", "glow", "above", "empty",
    "benches", "and", "weathered", "mooring", "posts.", "Seagulls", "circle", "once", "over",
    "quiet", "tidal", "pools", "before", "settling", "onto", "smooth", "granite", "boulders",
    "near", "the", "breakwater.", "Inside", "the", "harbor", "cafe,", "fresh", "bread",
    "cools", "beside", "ceramic", "cups", "while", "rain", "clouds", "gather", "slowly",
    "beyond", "the", "outer", "island.", "Distant", "ferry", "horns", "carry", "low",
    "across", "the", "sheltered", "cove", "and", "fade", "into", "the", "twilight",
    "haze", "along", "the", "eastern", "shore.", "Every", "quiet", "minute", "brings",
    "deeper", "blue", "shadows", "across", "the", "water", "until", "only", "the",
    "beacon", "turns", "above", "the", "horizon.",
)

internal val LAG_BEHIND_ALL_WORDS: List<String> = BURST_P1_WORDS + BURST_P2_WORDS + LAG_BEHIND_EXTRA_WORDS

@Composable
private fun LagBehindMeasuredBoxView(
    cycleProgress: Float,
    boxBorderAlpha: Float,
    coalesceFrac: Float,
    maxLines: Int,
    textStyle: TextStyle,
    tokens: SmoothCanvasTokens,
) {
    val activeMs = (cycleProgress * 7_000f).toLong()
    val allWords = LAG_BEHIND_ALL_WORDS
    val arrivedWords = computeLagBehindArrivedWords(activeMs, totalWords = allWords.size)
    val wordAlphas = remember(activeMs, arrivedWords) {
        FloatArray(arrivedWords) { idx ->
            easeOutCubic(((activeMs - idx * LAG_BEHIND_WORD_STAGGER_MS).toFloat() / 220f).coerceIn(0f, 1f))
        }
    }
    // Mid-paragraph so the marker never touches the clipped top edge.
    val erasedRange = 36..38
    // The bad coalesce can only erase words that are already visible: start it once the range has fully faded in.
    val rangeShownAtMs = erasedRange.last * LAG_BEHIND_WORD_STAGGER_MS + 220L + 250L
    val eraseAfterShown = ((activeMs - rangeShownAtMs).toFloat() / 600f).coerceIn(0f, 1f)
    val eraseBlend = if (arrivedWords > erasedRange.last) coalesceFrac.coerceIn(0f, 1f) * easeOutCubic(eraseAfterShown) else 0f
    val measurer = rememberTextMeasurer(cacheSize = 8)
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopStart,
    ) {
        val padPx = with(density) { 20.dp.roundToPx() }
        val innerMaxW = (with(density) { maxWidth.roundToPx() } - padPx * 2).coerceAtLeast(100)
        // Measure all 162 words once per width; per-word alpha and burst arrival clip in draw.
        val fullMeasured = rememberMeasuredWordsLayout(allWords, textStyle, innerMaxW, measurer)
        val lastArrivedLine = fullMeasured.wordEndLine[(arrivedWords - 1).coerceIn(0, fullMeasured.wordEndLine.lastIndex)]
        val arrivedHeightPx = if (arrivedWords >= allWords.size) {
            fullMeasured.layout.size.height.toFloat().coerceAtLeast(1f)
        } else {
            ceil(fullMeasured.layout.getLineBottom(lastArrivedLine)).coerceAtLeast(1f)
        }
        val erasedLineRects = remember(fullMeasured, erasedRange) {
            computeLineBoundingRects(
                layout = fullMeasured.layout,
                ranges = erasedRange.mapNotNull { fullMeasured.wordRanges.getOrNull(it) },
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clipToBounds()
                .border(1.5.dp, SmoothPalette.DustyOlive.copy(alpha = boxBorderAlpha), RoundedCornerShape(6.dp))
                .padding(20.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .clipToBounds(),
                ) {
                    // Show only whole lines: clip at the bottom of the last line that fits, never mid-glyph.
                    // The specimen can be laid out taller than its node frame, so also cap at a fixed line count.
                    val capPx = ceil(fullMeasured.layout.getLineBottom((maxLines - 1).coerceAtMost(fullMeasured.layout.lineCount - 1)))
                    val availPx = min(with(density) { maxHeight.toPx() }, capPx)
                    var fitPx = arrivedHeightPx
                    if (fitPx > availPx) {
                        fitPx = 1f
                        for (line in 0 until fullMeasured.layout.lineCount) {
                            val bottom = ceil(fullMeasured.layout.getLineBottom(line))
                            if (bottom <= availPx) fitPx = bottom else break
                        }
                    }
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(with(density) { fitPx.toDp() })
                            .clipToBounds(),
                    ) {
                        drawMeasuredWords(
                            measured = fullMeasured,
                            visibleWordCount = arrivedWords,
                            baseColor = tokens.ink,
                            colorOf = { idx ->
                                val revealAlpha = wordAlphas[idx]
                                val isCoalesceErased = eraseBlend > 0.01f && idx in erasedRange
                                when {
                                    isCoalesceErased -> lerp(tokens.ink, SmoothPalette.StrawberryRed, eraseBlend)
                                    revealAlpha <= 0.02f -> tokens.muted
                                    else -> tokens.ink
                                }
                            },
                            alphaOf = { idx ->
                                val revealAlpha = wordAlphas[idx]
                                val isCoalesceErased = eraseBlend > 0.01f && idx in erasedRange
                                when {
                                    // Erased words leave a faint red ghost so it is clear which visible text was lost.
                                    isCoalesceErased -> (revealAlpha * (1f - 0.75f * eraseBlend)).coerceAtLeast(0f)
                                    revealAlpha <= 0.02f -> 0.16f
                                    else -> revealAlpha.coerceAtLeast(0.16f)
                                }
                            },
                        )
                        if (eraseBlend > 0.05f && erasedLineRects.isNotEmpty()) {
                            val padX = with(density) { 4.dp.toPx() }
                            val padY = with(density) { 2.dp.toPx() }
                            val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 5f))
                            for (lineRect in erasedLineRects) {
                                val topLeftX = (lineRect.left - padX).coerceIn(0f, size.width)
                                val topLeftY = (lineRect.top - padY).coerceIn(0f, size.height)
                                val rightX = (lineRect.right + padX).coerceIn(topLeftX, size.width)
                                val bottomY = (lineRect.bottom + padY).coerceIn(topLeftY, size.height)
                                if (rightX > topLeftX && bottomY > topLeftY) {
                                    val rectTopLeft = Offset(topLeftX, topLeftY)
                                    val rectSize = Size(rightX - topLeftX, bottomY - topLeftY)
                                    drawRoundRect(
                                        color = SmoothPalette.StrawberryRed.copy(alpha = 0.12f * eraseBlend),
                                        topLeft = rectTopLeft,
                                        size = rectSize,
                                        cornerRadius = CornerRadius(4f, 4f),
                                    )
                                    drawRoundRect(
                                        color = SmoothPalette.StrawberryRed.copy(alpha = eraseBlend),
                                        topLeft = rectTopLeft,
                                        size = rectSize,
                                        cornerRadius = CornerRadius(4f, 4f),
                                        style = Stroke(width = 2.5f, pathEffect = dash),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The lag readout for [LagBehindMeasuredBoxView], as its own node so the deck can place it outside the box. */
@Composable
private fun LagBehindStatusView(
    cycleProgress: Float,
    tokens: SmoothCanvasTokens,
) {
    val activeMs = (cycleProgress * 7_000f).toLong()
    val allWords = LAG_BEHIND_ALL_WORDS
    val arrivedWords = computeLagBehindArrivedWords(activeMs, totalWords = allWords.size)
    var shownWords = 0
    for (idx in 0 until arrivedWords) {
        val a = easeOutCubic(((activeMs - idx * LAG_BEHIND_WORD_STAGGER_MS).toFloat() / 220f).coerceIn(0f, 1f))
        if (a >= 0.5f) shownWords++
    }
    val lagMs = computeLagBehindRemainingMs(activeMs, arrivedWords, shownWords)
    val statusColor = if (shownWords >= arrivedWords) tokens.muted else SmoothPalette.StrawberryRed
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        BasicText(
            text = formatLagBehindStatus(arrivedWords, shownWords, lagMs),
            style = SmoothFonts.monoStyle(15f, FontWeight.Bold, statusColor),
        )
    }
}

private val ADAPTIVE_EXTRA_WORDS: List<String> = listOf(
    "Shadows", "lengthen", "along", "the", "granite", "wall", "while", "fishing", "boats",
    "return", "past", "the", "outer", "buoy", "and", "head", "for", "dock.",
    "Lanterns", "sway", "above", "weathered", "pilings", "as", "night", "settles", "quietly",
    "across", "every", "channel", "marker", "and", "distant", "stone", "seawall", "beyond.",
)

/**
 * Thin dotted outlines around each run of settled (fully faded-in) words on a line: the ranges a
 * mask coalescer merges into one rect, growing as the stream settles.
 */
private fun DrawScope.drawSettledMaskRuns(measured: MeasuredWordsLayout, wordAlphas: FloatArray, amount: Float) {
    val color = SETTLED_RUN_BLUE.copy(alpha = amount)
    val dash = PathEffect.dashPathEffect(floatArrayOf(4f, 4f))
    val pad = 3f
    var run: Rect? = null
    var runLine = -1
    fun flush() {
        val r = run ?: return
        drawRoundRect(
            color = color,
            topLeft = Offset(r.left - pad, r.top - pad),
            size = Size(r.width + pad * 2f, r.height + pad * 2f),
            cornerRadius = CornerRadius(4f),
            style = Stroke(width = 1.5f, pathEffect = dash),
        )
        run = null
    }
    for (idx in wordAlphas.indices) {
        val bounds = measured.wordBoundsByIndex.getOrNull(idx)
        val line = measured.wordEndLine.getOrNull(idx) ?: -1
        if (bounds == null || wordAlphas[idx] < 0.995f || line != runLine) flush()
        if (bounds == null || wordAlphas[idx] < 0.995f) continue
        run = run?.let { Rect(minOf(it.left, bounds.left), minOf(it.top, bounds.top), maxOf(it.right, bounds.right), maxOf(it.bottom, bounds.bottom)) } ?: bounds
        runLine = line
    }
    flush()
}

private val SETTLED_RUN_BLUE = Color(0xFF3D5A80)

/**
 * The theoretical "mask only the glyphs" approach: each settled word's mask is its glyph outlines,
 * traced as a thin dotted stroke, so nothing outside the ink can ever be covered.
 */
private fun DrawScope.drawGlyphOutlineMasks(measured: MeasuredWordsLayout, wordAlphas: FloatArray, amount: Float, background: Color) {
    // One clip path over every settled word and a single stroked draw of the layout: drawing the
    // dashed outline once per word made every frame redraw the whole paragraph dozens of times.
    val clip = Path()
    for (idx in wordAlphas.indices) {
        if (wordAlphas[idx] < 0.995f) continue
        val b = measured.wordBoundsByIndex.getOrNull(idx) ?: continue
        clip.addRect(Rect(b.left - 4f, b.top - 4f, b.right + 4f, b.bottom + 4f))
    }
    if (clip.isEmpty) return
    clipPath(clip) {
        // Wash the ink underneath towards the background so the traced outlines read on top of it.
        drawText(measured.layout, color = background.copy(alpha = 0.7f * amount))
        drawText(measured.layout, color = SETTLED_RUN_BLUE.copy(alpha = amount), drawStyle = GLYPH_MASK_STROKE)
    }
}

// Lazy: a PathEffect can't be created before Compose's graphics implementation is registered,
// and this file's statics initialise when the specimen registry is built at launch.
private val GLYPH_MASK_STROKE by lazy { Stroke(width = 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 3f))) }

/** The last two words of line 2 plus the first two of line 3: contiguous in the text, split by a wrap. */
private fun lineWrapRun(measured: MeasuredWordsLayout): IntRange? {
    val lastOnLine = measured.wordEndLine.indexOfLast { it == 1 }
    if (lastOnLine < 1 || lastOnLine + 2 >= measured.wordEndLine.size) return null
    return (lastOnLine - 1)..(lastOnLine + 2)
}

private fun unionRect(measured: MeasuredWordsLayout, run: IntRange): Rect? =
    run.mapNotNull { measured.wordBoundsByIndex.getOrNull(it) }
        .reduceOrNull { a, b -> Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)) }

/** The per-line outlines of [run] grow into their single union rect, drawn as a red dotted mask. */
private fun DrawScope.drawBallooningMask(measured: MeasuredWordsLayout, run: IntRange, union: Rect, progress: Float, alpha: Float) {
    val t = easeInOutCubic(progress.coerceIn(0f, 1f))
    val dash = PathEffect.dashPathEffect(floatArrayOf(5f, 4f))
    val pad = 3f
    val perLine = run.groupBy { measured.wordEndLine[it] }.values.mapNotNull { unionRect(measured, it.first()..it.last()) }
    for (start in perLine) {
        val r = Rect(
            start.left + (union.left - start.left) * t,
            start.top + (union.top - start.top) * t,
            start.right + (union.right - start.right) * t,
            start.bottom + (union.bottom - start.bottom) * t,
        )
        drawRoundRect(
            color = SmoothPalette.StrawberryRed.copy(alpha = alpha.coerceIn(0f, 1f)),
            topLeft = Offset(r.left - pad, r.top - pad),
            size = Size(r.width + pad * 2f, r.height + pad * 2f),
            cornerRadius = CornerRadius(4f),
            style = Stroke(width = 2f, pathEffect = dash),
        )
    }
}

@Composable
private fun Adaptive250MsView(
    adaptiveRevealFrac: Float,
    boxBorderAlpha: Float,
    hugFrac: Float,
    coalesceFrac: Float,
    coalesceStrength: Float,
    balloonProgress: Float,
    settledMarks: Float,
    glyphMasks: Float,
    layer: String,
    hideFixMarkers: Boolean,
    textStyle: TextStyle,
    tokens: SmoothCanvasTokens,
) {
    val activeMs = (adaptiveRevealFrac * 1_450f).toLong()
    val words = remember { BURST_P1_WORDS + BURST_P2_WORDS + ADAPTIVE_EXTRA_WORDS }
    val burst2ArriveMs = 300L
    val burst3ArriveMs = 600L
    val burst4ArriveMs = 900L
    val arrivedWordCount = when {
        activeMs < burst2ArriveMs -> 18
        activeMs < burst3ArriveMs -> 36
        activeMs < burst4ArriveMs -> 54
        else -> words.size
    }
    val burstRevealStartMs = remember { longArrayOf(0L, 900L, 2_100L, 3_300L) }
    val wordAlphas = remember(activeMs, arrivedWordCount) {
        FloatArray(arrivedWordCount) { idx ->
            val burstIdx = (idx / 18).coerceIn(0, burstRevealStartMs.lastIndex)
            val wordInBurst = idx % 18
            val wordStart = burstRevealStartMs[burstIdx] + computeBurstFadeStartMs(wordInBurst, 18, ceilingMs = 250L)
            easeOutCubic(((activeMs - wordStart).toFloat() / 200f).coerceIn(0f, 1f))
        }
    }
    val measurer = rememberTextMeasurer(cacheSize = 8)
    val density = LocalDensity.current
    val boxPadPx = with(density) { 20.dp.toPx() }
    val easedHug = easeInOutCubic(hugFrac)

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopStart,
    ) {
        val innerMaxW = (with(density) { maxWidth.roundToPx() } - (boxPadPx * 2f).roundToInt()).coerceAtLeast(100)
        val fullMeasured = rememberMeasuredWordsLayout(words, textStyle, innerMaxW, measurer)
        val lastArrivedLine = fullMeasured.wordEndLine[(arrivedWordCount - 1).coerceIn(0, fullMeasured.wordEndLine.lastIndex)]
        val fullHeightPx = if (arrivedWordCount >= words.size) {
            fullMeasured.layout.size.height.toFloat().coerceAtLeast(1f)
        } else {
            ceil(fullMeasured.layout.getLineBottom(lastArrivedLine)).coerceAtLeast(1f)
        }
        var lastRevealedIdx = -1
        for (idx in wordAlphas.indices) {
            if (wordAlphas[idx] >= 0.10f) lastRevealedIdx = idx
        }
        val revealedLine = if (lastRevealedIdx >= 0) fullMeasured.wordEndLine[lastRevealedIdx] else 0
        val ceilLineBottomPx = ceil(fullMeasured.layout.getLineBottom(revealedLine)).coerceIn(1f, fullHeightPx)
        val displayHeightPx = fullHeightPx + (ceilLineBottomPx - fullHeightPx) * easedHug
        val boxHeightDp = with(density) { (displayHeightPx + boxPadPx * 2f).toDp() }
        val borderColor = lerp(SmoothPalette.DustyOlive, tokens.ink, easedHug)
        // Once the box-bounds fix has been shown, the later mask slides drop the frame as noise.
        val showFrame = !hideFixMarkers
        // The naive coalesce merges a logically contiguous run that wraps from the end of line 2 onto
        // line 3 into one union rect: it balloons over both lines, and DstOut erases what it covers.
        val wrapRun = remember(fullMeasured) { lineWrapRun(fullMeasured) }
        val wrapRect = wrapRun?.let { unionRect(fullMeasured, it) }
        val erasedWords = remember(fullMeasured, wrapRect) {
            if (wrapRect == null) {
                emptySet()
            } else {
                fullMeasured.wordBoundsByIndex.indices.filter { idx ->
                    val b = fullMeasured.wordBoundsByIndex[idx]
                    b != null && b.overlaps(wrapRect) && idx !in wrapRun
                }.toSet()
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(boxHeightDp)
                .clipToBounds()
                .border(2.dp, borderColor.copy(alpha = if (showFrame) boxBorderAlpha.coerceAtLeast(0.85f) else 0f), RoundedCornerShape(6.dp))
                .padding(20.dp),
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val showText = layer != "masks"
                val showMasks = layer != "text"
                if (showText) clipRect(left = 0f, top = 0f, right = size.width, bottom = size.height) {
                    drawMeasuredWords(
                        measured = fullMeasured,
                        visibleWordCount = arrivedWordCount,
                        baseColor = tokens.ink,
                        // The naive mask coalesce merges an eraser rect over settled words: DstOut erases them
                        // again, leaving a faint red ghost of the visible text that was lost.
                        colorOf = { idx ->
                            if (coalesceFrac > 0.01f && idx in erasedWords) {
                                lerp(tokens.ink, SmoothPalette.StrawberryRed, coalesceFrac)
                            } else {
                                tokens.ink
                            }
                        },
                        alphaOf = { idx ->
                            val alpha = wordAlphas[idx].coerceAtLeast(0.08f)
                            if (coalesceFrac > 0.01f && idx in erasedWords) alpha * (1f - 0.75f * coalesceFrac) else alpha
                        },
                    )
                }
                // Geometry follows the coalesce track, opacity the coalesce param: when a Magic Move
                // eases the param back to 0, the ballooned rect fades in place instead of shrinking.
                if (showMasks && coalesceFrac > 0.01f && wrapRun != null && wrapRect != null) {
                    drawBallooningMask(fullMeasured, wrapRun, wrapRect, balloonProgress, coalesceStrength)
                }
                if (showMasks && settledMarks > 0.01f) {
                    drawSettledMaskRuns(fullMeasured, wordAlphas, settledMarks)
                }
                if (showMasks && glyphMasks > 0.01f) {
                    drawGlyphOutlineMasks(fullMeasured, wordAlphas, glyphMasks, tokens.background)
                }
                // The ceil(lastRevealedLineBottom) marker belongs to the slide that introduces the fix;
                // the later mask slides (settled runs, glyph outlines) keep the hugging box without it.
                if (easedHug > 0.05f && !hideFixMarkers) {
                    val lineY = ceilLineBottomPx.coerceIn(2f, size.height)
                    drawLine(
                        color = SmoothPalette.OliveSlate.copy(alpha = easedHug),
                        start = Offset(0f, lineY),
                        end = Offset(size.width, lineY),
                        strokeWidth = 3f,
                    )
                }
            }
        }
    }
}

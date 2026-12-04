package dev.sebastiano.ciacola.replications.smooth

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.pow

/** Structured markdown block used by Option A and Option B streaming previews. */
internal enum class StreamBlockKind { Heading, Paragraph, Bullet }

internal data class StreamTextRun(
    val text: String,
    val bold: Boolean = false,
)

internal data class StreamMarkdownBlock(
    val kind: StreamBlockKind,
    val runs: List<StreamTextRun>,
)

internal data class StreamMarkdownDoc(
    val blocks: List<StreamMarkdownBlock>,
) {
    val flatText: String = buildString {
        for (block in blocks) {
            for (run in block.runs) append(run.text)
            append('\n')
        }
    }
}

internal data class StreamChunk(
    val arrivalMs: Double,
    val start: Int,
    val end: Int,
    val text: String,
)

internal data class DeterministicChunkStream(
    val chunks: List<StreamChunk>,
    val endMs: Double,
)

internal data class PhraseRange(
    val start: Int,
    val end: Int,
)

internal data class PhraseTweenSchedule(
    val phrases: List<PhraseRange>,
    val startMsByRange: Map<PhraseRange, Double>,
    val fadeMs: Double,
    val thinkMs: Double,
    val completeMs: Double,
    val lastRevealEndMs: Double,
) {
    fun alphaAt(range: PhraseRange, nowMs: Double): Float {
        val startMs = startMsByRange[range] ?: return 0f
        if (nowMs <= startMs) return 0f
        val progress = ((nowMs - startMs) / fadeMs).coerceIn(0.0, 1.0)
        return fastOutSlowIn(progress.toFloat())
    }

    fun isStreamingAt(nowMs: Double): Boolean = nowMs >= thinkMs && nowMs < lastRevealEndMs
}

internal data class PacedTailStep(
    val timeMs: Double,
    val pacedLen: Int,
    val pos: Double,
    val rateCps: Double,
    val targetLen: Int,
)

internal data class PacedTailState(
    val pacedLen: Int,
    val animVal: Double,
    val start: Double,
    val span: Double,
    val isStreaming: Boolean,
)

internal data class PacedTailMaskSchedule(
    val totalLength: Int,
    val thinkMs: Double,
    val completeMs: Double,
    val endRevealMs: Double,
    val gridMs: Double,
    val tailChars: Int,
    val pacingSteps: List<PacedTailStep>,
    private val animLen: IntArray,
    private val animBoundary: DoubleArray,
) {
    fun stateAt(nowMs: Double): PacedTailState {
        val clamped = nowMs.coerceAtLeast(0.0)
        val rawIdx = (clamped / gridMs).toInt()
        val idx = rawIdx.coerceIn(0, animLen.lastIndex)
        val nextIdx = (idx + 1).coerceAtMost(animLen.lastIndex)
        val frac = ((clamped - idx * gridMs) / gridMs).coerceIn(0.0, 1.0)
        val pacedLen = animLen[idx]
        val animVal = animBoundary[idx] + (animBoundary[nextIdx] - animBoundary[idx]) * frac
        val start = if (pacedLen <= 0) {
            0.0
        } else {
            maxOf(animVal, (pacedLen - tailChars).toDouble()).coerceIn(0.0, pacedLen.toDouble())
        }
        val span = (pacedLen.toDouble() - start).coerceAtLeast(0.0)
        val streaming = clamped >= thinkMs && clamped < endRevealMs
        return PacedTailState(
            pacedLen = pacedLen,
            animVal = animVal,
            start = start,
            span = span,
            isStreaming = streaming,
        )
    }

    fun charAlphaAt(charIndex: Int, state: PacedTailState): Float {
        if (charIndex >= state.pacedLen) return 0f
        if (tailChars <= 0 || state.span <= 0.001 || charIndex.toDouble() < state.start) return 1f
        return (1.0 - (charIndex + 0.5 - state.start) / state.span).coerceIn(0.0, 1.0).toFloat()
    }
}

internal const val STREAM_PREVIEW_LOOP_MS: Long = 8_000L
internal const val STREAM_THINK_MS: Double = 420.0
internal const val STREAM_FADE_OUT_START_MS: Double = 7_300.0
internal const val OPTION_A_FADE_MS: Double = 250.0
internal const val OPTION_A_DELAY_MS: Double = 40.0
internal const val OPTION_A_BACKPRESSURE_EXP: Double = 0.7
internal const val OPTION_A_MAX_PHRASE_CODE_POINTS: Int = 30
internal const val OPTION_B_TICK_MS: Double = 33.0
internal const val OPTION_B_MIN_CPS: Double = 80.0
internal const val OPTION_B_MAX_CPS: Double = 600.0
internal const val OPTION_B_LAG_MS: Double = 250.0
internal const val OPTION_B_RATE_TAU_MS: Double = 250.0
internal const val OPTION_B_REVEAL_WITHIN_MS: Double = 450.0
internal const val OPTION_B_FADE_MS: Double = 200.0
internal const val OPTION_B_GRID_MS: Double = 8.0
internal const val OPTION_B_TAIL_CHARS: Int = 24

internal val SHARED_OPTION_PREVIEW_DOC: StreamMarkdownDoc = StreamMarkdownDoc(
    blocks = listOf(
        StreamMarkdownBlock(
            kind = StreamBlockKind.Heading,
            runs = listOf(StreamTextRun("Harbor Tides")),
        ),
        StreamMarkdownBlock(
            kind = StreamBlockKind.Paragraph,
            runs = listOf(
                StreamTextRun(
                    "Rocky coves trap cool seawater at low tide.",
                    bold = true,
                ),
            ),
        ),
        StreamMarkdownBlock(
            kind = StreamBlockKind.Bullet,
            runs = listOf(
                StreamTextRun("Shore life: ", bold = true),
                StreamTextRun("crabs, kelp, and starfish."),
            ),
        ),
        StreamMarkdownBlock(
            kind = StreamBlockKind.Bullet,
            runs = listOf(
                StreamTextRun("Tidal shift: ", bold = true),
                StreamTextRun("warmth and salt drift."),
            ),
        ),
    ),
)

internal val OPTION_A_DIGIT_TRAP_DOC: StreamMarkdownDoc = StreamMarkdownDoc(
    blocks = listOf(
        StreamMarkdownBlock(
            kind = StreamBlockKind.Heading,
            runs = listOf(StreamTextRun("Run #1 Summary")),
        ),
        StreamMarkdownBlock(
            kind = StreamBlockKind.Paragraph,
            runs = listOf(
                StreamTextRun(
                    "Stream 400 words at 120 Hz cleanly.",
                    bold = true,
                ),
            ),
        ),
        StreamMarkdownBlock(
            kind = StreamBlockKind.Bullet,
            runs = listOf(
                StreamTextRun("Frame cost: ", bold = true),
                StreamTextRun("3,340 µs * each frame."),
            ),
        ),
        StreamMarkdownBlock(
            kind = StreamBlockKind.Bullet,
            runs = listOf(
                StreamTextRun("Guard hit: ", bold = true),
                StreamTextRun("0-9, #, or * rebuilds."),
            ),
        ),
    ),
)

private val PHRASE_DELIMITERS: Set<Char> = setOf(
    ' ', '.', '!', '?', ',', ';', ':', '\n', '\r', '\t',
    '…', '—', '·', '¡', '¿', '。', '、', '，', '？', '！', '：', '；',
    '።', '፣', '፤', '፥', '፦', '፧', '፨',
)

private fun isCjkCodePoint(cp: Int): Boolean =
    cp in 0x4E00..0x9FFF ||
        cp in 0x3400..0x4DBF ||
        cp in 0x20000..0x2A6DF ||
        cp in 0x2A700..0x2B73F ||
        cp in 0xF900..0xFAFF ||
        cp in 0x2F800..0x2FA1F ||
        cp in 0x3000..0x303F ||
        cp in 0x3040..0x30FF ||
        cp in 0x31F0..0x31FF ||
        cp in 0xFF66..0xFF9D ||
        cp in 0x3130..0x318F ||
        cp in 0xAC00..0xD7AF

/**
 * Standard FastOutSlowIn cubic bezier `(0.4, 0.0, 0.2, 1.0)` solved by bisection.
 */
internal fun fastOutSlowIn(t: Float): Float {
    val clamped = t.coerceIn(0f, 1f)
    if (clamped <= 0f) return 0f
    if (clamped >= 1f) return 1f
    val x1 = 0.4f
    val x2 = 0.2f
    var lo = 0f
    var hi = 1f
    repeat(24) {
        val u = (lo + hi) * 0.5f
        val inv = 1f - u
        val px = 3f * u * inv * inv * x1 + 3f * u * u * inv * x2 + u * u * u
        if (px < clamped) lo = u else hi = u
    }
    val u = (lo + hi) * 0.5f
    val inv = 1f - u
    return (3f * u * u * inv + u * u * u).coerceIn(0f, 1f)
}

/**
 * Segments [text] into complete phrase ranges bounded by whitespace/punctuation delimiters,
 * CJK run length (> 5), other non-ASCII run length (> 15), or [maxCodePoints] (default 30).
 */
internal fun segmentPhrases(
    text: String,
    maxCodePoints: Int = OPTION_A_MAX_PHRASE_CODE_POINTS,
): List<PhraseRange> {
    if (text.isEmpty()) return emptyList()
    val cuts = mutableListOf(0)
    var segCodePoints = 0
    var nonAsciiRun = 0
    var lastCategory = 0

    var idx = 0
    while (idx < text.length) {
        val cp = text.codePointAt(idx)
        val charCount = Character.charCount(cp)
        val category = when {
            cp <= 0x7F -> 0
            isCjkCodePoint(cp) -> 1
            else -> 2
        }
        if (category == 0) {
            nonAsciiRun = 0
        } else {
            if (category != lastCategory) nonAsciiRun = 0
            nonAsciiRun++
        }
        lastCategory = category
        segCodePoints++

        val nonAsciiLimit = when (category) {
            1 -> 5
            2 -> 15
            else -> Int.MAX_VALUE
        }
        val isDelimiter = charCount == 1 && text[idx] in PHRASE_DELIMITERS
        val hitLimit = (category != 0 && nonAsciiRun > nonAsciiLimit) || segCodePoints >= maxCodePoints
        val nextPos = idx + charCount
        if ((isDelimiter || hitLimit) && cuts.last() < nextPos) {
            cuts += nextPos
            segCodePoints = 0
            nonAsciiRun = 0
        }
        idx = nextPos
    }

    val out = ArrayList<PhraseRange>(cuts.size)
    for (i in cuts.indices) {
        val start = cuts[i]
        val end = if (i + 1 < cuts.size) cuts[i + 1] else text.length
        if (end > start) out += PhraseRange(start, end)
    }
    return out
}

/**
 * Generates a deterministic chunked arrival timeline for [text] with realistic burst sizes and
 * occasional short network stalls so both streaming strategies replay on an identical arrival clock.
 */
internal fun buildDeterministicChunks(
    text: String,
    seed: Int = 1_234,
    minChunkChars: Int = 3,
    extraChunkChars: Int = 7,
    minGapMs: Int = 34,
    extraGapMs: Int = 46,
): DeterministicChunkStream {
    var s = if (seed == 0) 1 else seed
    fun nextUnit(): Double {
        s = s xor (s shl 13)
        s = s xor (s ushr 17)
        s = s xor (s shl 5)
        return (s.toLong() and 0xFFFF_FFFFL).toDouble() / 4_294_967_296.0
    }

    val chunks = mutableListOf<StreamChunk>()
    var i = 0
    var t = 0.0
    while (i < text.length) {
        val len = minOf(text.length - i, minChunkChars + (nextUnit() * extraChunkChars).toInt())
        chunks += StreamChunk(
            arrivalMs = t,
            start = i,
            end = i + len,
            text = text.substring(i, i + len),
        )
        i += len
        val baseGap = minGapMs + (nextUnit() * extraGapMs).toInt()
        val stall = if (nextUnit() < 0.09) 95.0 + nextUnit() * 110.0 else 0.0
        t += baseGap + stall
    }
    return DeterministicChunkStream(chunks = chunks, endMs = t)
}

/**
 * Computes the Option A per-phrase fade schedule using power-law backpressure stagger
 * (`delay = diff + delayMs * (delayMs / diff)^exponent`) and held-back partial trailing phrases.
 */
internal fun buildPhraseTweenSchedule(
    fullText: String,
    stream: DeterministicChunkStream,
    thinkMs: Double = STREAM_THINK_MS,
    fadeMs: Double = OPTION_A_FADE_MS,
    delayMs: Double = OPTION_A_DELAY_MS,
    exponent: Double = OPTION_A_BACKPRESSURE_EXP,
    maxCodePoints: Int = OPTION_A_MAX_PHRASE_CODE_POINTS,
): PhraseTweenSchedule {
    val completeMs = thinkMs + stream.endMs
    var lastStart: Double? = null
    fun scheduleAt(nowMs: Double): Double {
        val prev = lastStart
        val delay = if (prev == null) {
            0.0
        } else {
            val diff = prev - nowMs
            when {
                diff < -delayMs -> 0.0
                diff <= 0.0 -> delayMs - diff
                else -> diff + delayMs * (delayMs / diff).pow(exponent)
            }
        }
        val scheduled = nowMs + delay
        lastStart = scheduled
        return scheduled
    }

    val startByRange = LinkedHashMap<PhraseRange, Double>()
    var lastRevealEnd = completeMs
    val acc = StringBuilder()

    for (chunk in stream.chunks) {
        acc.append(chunk.text)
        val arrivalMs = thinkMs + chunk.arrivalMs
        val isComplete = arrivalMs >= completeMs - 1.0
        val currentPhrases = segmentPhrases(acc.toString(), maxCodePoints = maxCodePoints)
        for (idx in currentPhrases.indices) {
            val range = currentPhrases[idx]
            val ready = isComplete || idx < currentPhrases.lastIndex
            if (ready && range !in startByRange) {
                val scheduled = scheduleAt(arrivalMs)
                startByRange[range] = scheduled
                if (scheduled + fadeMs > lastRevealEnd) {
                    lastRevealEnd = scheduled + fadeMs
                }
            }
        }
    }

    val finalPhrases = segmentPhrases(fullText, maxCodePoints = maxCodePoints)
    for (range in finalPhrases) {
        if (range !in startByRange) {
            val scheduled = scheduleAt(completeMs)
            startByRange[range] = scheduled
            if (scheduled + fadeMs > lastRevealEnd) {
                lastRevealEnd = scheduled + fadeMs
            }
        }
    }

    return PhraseTweenSchedule(
        phrases = finalPhrases,
        startMsByRange = startByRange,
        fadeMs = fadeMs,
        thinkMs = thinkMs,
        completeMs = completeMs,
        lastRevealEndMs = lastRevealEnd,
    )
}

/**
 * Computes the Option B paced character-offset reveal schedule:
 * 33 ms pacing controller (clamped `80..600 chars/s`, exponential `tau = 250 ms` rate smoothing,
 * hard `450 ms` per-buffered-character deadline floor) driving an interruptible `200 ms`
 * `easeOutCubic` boundary with a linear `tailChars` trailing fade ramp.
 */
internal fun buildPacedTailMaskSchedule(
    fullText: String,
    stream: DeterministicChunkStream,
    thinkMs: Double = STREAM_THINK_MS,
    totalDurationMs: Double = STREAM_PREVIEW_LOOP_MS.toDouble(),
    tickMs: Double = OPTION_B_TICK_MS,
    minCps: Double = OPTION_B_MIN_CPS,
    maxCps: Double = OPTION_B_MAX_CPS,
    lagMs: Double = OPTION_B_LAG_MS,
    rateTauMs: Double = OPTION_B_RATE_TAU_MS,
    revealWithinMs: Double = OPTION_B_REVEAL_WITHIN_MS,
    fadeMs: Double = OPTION_B_FADE_MS,
    gridMs: Double = OPTION_B_GRID_MS,
    tailChars: Int = OPTION_B_TAIL_CHARS,
): PacedTailMaskSchedule {
    val completeMs = thinkMs + stream.endMs
    val arrivals = stream.chunks.map { (thinkMs + it.arrivalMs) to it.end }

    data class QueueItem(val arrivedMs: Double, val deltaChars: Int)

    val steps = mutableListOf<PacedTailStep>()
    var pos = 0.0
    var rate = minCps
    var prevTarget = 0
    var deadlined = 0.0
    val queue = ArrayDeque<QueueItem>()

    val maxTick = totalDurationMs + tickMs
    var tms = 0.0
    while (tms <= maxTick) {
        var target = 0
        for ((arrT, arrLen) in arrivals) {
            if (arrT <= tms) target = arrLen else break
        }
        if (target > prevTarget) {
            queue.addLast(QueueItem(tms, target - prevTarget))
            prevTarget = target
        }
        val done = tms >= completeMs - 1.0
        val backlog = target - pos
        if (backlog > 0.0) {
            var desired = (backlog / (lagMs / 1000.0)).coerceIn(minCps, maxCps)
            if (done) desired = maxOf(desired, rate)
            rate += (desired - rate) * (1.0 - exp(-tickMs / rateTauMs))
            val stepPos = pos + rate * (tickMs / 1000.0)
            while (queue.isNotEmpty() && tms - queue.first().arrivedMs >= revealWithinMs) {
                deadlined += queue.removeFirst().deltaChars
            }
            var floor = deadlined
            for (item in queue) {
                val f = ((tms - item.arrivedMs) / revealWithinMs).coerceAtLeast(0.0)
                floor += item.deltaChars * f
            }
            pos = minOf(target.toDouble(), maxOf(stepPos, floor))
        }
        steps += PacedTailStep(
            timeMs = tms,
            pacedLen = minOf(fullText.length, ceil(pos).toInt()),
            pos = pos,
            rateCps = rate,
            targetLen = target,
        )
        tms += tickMs
    }

    fun pacedLenAt(timeMs: Double): Int {
        if (timeMs < thinkMs) return 0
        val idx = (timeMs / tickMs).toInt().coerceIn(0, steps.lastIndex)
        return steps[idx].pacedLen
    }

    val sampleCount = ((totalDurationMs + gridMs) / gridMs).toInt() + 1
    val animLen = IntArray(sampleCount)
    val animBoundary = DoubleArray(sampleCount)
    var boundary = 0.0
    var animFrom = 0.0
    var animTo = 0.0
    var animStart = 0.0
    var endRevealMs = completeMs

    for (k in 0 until sampleCount) {
        val sampleT = k * gridMs
        val progress = ((sampleT - animStart) / fadeMs).coerceIn(0.0, 1.0)
        boundary = animFrom + (animTo - animFrom) * easeOutCubic(progress.toFloat())
        val len = pacedLenAt(sampleT)
        if (len > animTo) {
            animFrom = boundary
            animTo = len.toDouble()
            animStart = sampleT
        }
        animLen[k] = len
        animBoundary[k] = boundary
        if (len < fullText.length || boundary < fullText.length - 0.05) {
            endRevealMs = sampleT + gridMs
        }
    }

    return PacedTailMaskSchedule(
        totalLength = fullText.length,
        thinkMs = thinkMs,
        completeMs = completeMs,
        endRevealMs = endRevealMs,
        gridMs = gridMs,
        tailChars = tailChars,
        pacingSteps = steps,
        animLen = animLen,
        animBoundary = animBoundary,
    )
}

/**
 * Smooth tail fade-out multiplier over the final [fadeMs] of a [periodMs] loop cycle
 * so cyclic loop previews wrap from end back to `0 ms` without a harsh 1-frame blink.
 */
internal fun loopWrapEnvelopeAlpha(
    cycleMs: Double,
    periodMs: Double,
    fadeMs: Double = 250.0,
): Float {
    val startMs = (periodMs - fadeMs).coerceAtLeast(0.0)
    if (cycleMs <= startMs || fadeMs <= 0.0) return 1f
    val t = ((cycleMs - startMs) / fadeMs).coerceIn(0.0, 1.0).toFloat()
    return 1f - easeInOutCubic(t)
}

/**
 * Smooth tail fade-out multiplier across `[STREAM_FADE_OUT_START_MS, STREAM_PREVIEW_LOOP_MS]`
 * so cyclic loop previews wrap from end back to `0 ms` without a harsh blink.
 */
internal fun streamLoopEnvelopeAlpha(nowMs: Double): Float =
    loopWrapEnvelopeAlpha(
        cycleMs = nowMs,
        periodMs = STREAM_PREVIEW_LOOP_MS.toDouble(),
        fadeMs = STREAM_PREVIEW_LOOP_MS - STREAM_FADE_OUT_START_MS,
    )

internal fun phraseTriggersDigitGuard(phrase: String): Boolean =
    phrase.any { ch -> ch in '0'..'9' || ch == '#' || ch == '*' }

package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

const val SMOOTH_AI_CHAT_ANSWER_REF: String = "smooth.aiChatAnswer"

/** One styled run of an AI chat answer: plain prose, a bold lead-in, an inline code chip or an RTL phrase. */
internal data class ChatRun(
    val text: String,
    val bold: Boolean = false,
    val chip: Boolean = false,
    val rtl: Boolean = false,
)

internal enum class ChatBlockKind { Heading, Paragraph, Bullet }

internal data class ChatBlock(val kind: ChatBlockKind, val runs: List<ChatRun>) {
    val text: String = runs.joinToString(separator = "") { it.text }
}

/** A user question and the streamed assistant answer, flattened the same way as [StreamMarkdownDoc]. */
internal data class ChatAnswer(val question: String, val blocks: List<ChatBlock>) {
    val flatText: String = buildString {
        for (block in blocks) {
            append(block.text)
            append('\n')
        }
    }

    /** Offset of each block's first character in [flatText]. */
    val blockStarts: IntArray = IntArray(blocks.size).also { starts ->
        var pos = 0
        blocks.forEachIndexed { index, block ->
            starts[index] = pos
            pos += block.text.length + 1
        }
    }

    /** Ranges in [flatText] of every run matching [predicate]. */
    fun runRanges(predicate: (ChatRun) -> Boolean): List<IntRange> = buildList {
        blocks.forEachIndexed { index, block ->
            var pos = blockStarts[index]
            for (run in block.runs) {
                if (predicate(run)) add(pos until pos + run.text.length)
                pos += run.text.length
            }
        }
    }
}

/** Plain prose: no digits, `#` or `*`, so every phrase takes the ShaderBrush path. */
internal val AI_CHAT_PROSE_ANSWER: ChatAnswer = ChatAnswer(
    question = "How do I keep my sourdough starter alive while I travel?",
    blocks = listOf(
        ChatBlock(ChatBlockKind.Heading, listOf(ChatRun("Keeping your starter alive"))),
        ChatBlock(ChatBlockKind.Paragraph, listOf(ChatRun("Good news: a healthy starter is surprisingly hard to kill."))),
        ChatBlock(ChatBlockKind.Bullet, listOf(ChatRun("Feed it first: ", bold = true), ChatRun("give it a generous meal before you go."))),
        ChatBlock(ChatBlockKind.Bullet, listOf(ChatRun("Chill it: ", bold = true), ChatRun("the fridge slows fermentation right down."))),
        ChatBlock(ChatBlockKind.Bullet, listOf(ChatRun("Wake it up: ", bold = true), ChatRun("a few warm feeds bring it back to life."))),
    ),
)

/** The same answer as a real model writes it: full of digits, each one tripping the emoji guard. */
internal val AI_CHAT_DIGITS_ANSWER: ChatAnswer = ChatAnswer(
    question = "How do I keep my sourdough starter alive while I travel?",
    blocks = listOf(
        ChatBlock(ChatBlockKind.Heading, listOf(ChatRun("Keeping your starter alive"))),
        ChatBlock(ChatBlockKind.Paragraph, listOf(ChatRun("Good news: it can sleep in the fridge for up to 2 weeks."))),
        ChatBlock(ChatBlockKind.Bullet, listOf(ChatRun("Before you go: ", bold = true), ChatRun("feed it 1:1:1 by weight."))),
        ChatBlock(ChatBlockKind.Bullet, listOf(ChatRun("While you’re away: ", bold = true), ChatRun("keep it at about 4 °C."))),
        ChatBlock(ChatBlockKind.Bullet, listOf(ChatRun("When you’re back: ", bold = true), ChatRun("2–3 feeds over 24 hours."))),
    ),
)

/** An answer with an inline code chip and a Hebrew phrase, for the RenderEffect tail-mask failure modes. */
internal val AI_CHAT_HEBREW_ANSWER: ChatAnswer = ChatAnswer(
    question = "How do I say hello in Hebrew?",
    blocks = listOf(
        ChatBlock(ChatBlockKind.Heading, listOf(ChatRun("Saying hello in Hebrew"))),
        ChatBlock(
            ChatBlockKind.Paragraph,
            listOf(ChatRun("Switch to the "), ChatRun("he-IL", chip = true), ChatRun(" keyboard layout, then type:")),
        ),
        ChatBlock(
            ChatBlockKind.Bullet,
            listOf(ChatRun("שלום עליכם", rtl = true), ChatRun(" means “peace be upon you”.")),
        ),
        ChatBlock(ChatBlockKind.Bullet, listOf(ChatRun("It works for hello, and for goodbye too."))),
    ),
)

/** Where the frozen RenderEffect stream rests for failure frames 2 (chip), 3 (bidi) and 4 (ghost copy). */
internal fun aiChatFailureHeads(answer: ChatAnswer): IntArray {
    val chip = answer.runRanges { it.chip }.first()
    val rtl = answer.runRanges { it.rtl }.first()
    val lastBlock = answer.blockStarts.last()
    return intArrayOf(
        0,
        0,
        chip.last + 2,
        rtl.last + 1,
        lastBlock + 30,
    )
}

/** First time on [schedule] at which the paced reveal reaches [head] characters. */
internal fun pacedTimeForHead(schedule: PacedTailMaskSchedule, head: Int): Double {
    var t = 0.0
    while (t < schedule.endRevealMs) {
        if (schedule.stateAt(t).pacedLen >= head) return t
        t += schedule.gridMs
    }
    return schedule.endRevealMs
}

private const val AI_CHAT_SEED: Int = 1_234
private const val AI_CHAT_SETTLED_MS: Double = 7_000.0

/** The bidi failure replays its RTL run this many times slower than real time. */
private const val BIDI_SLOW_FACTOR: Double = 5.0

/** Minimum length of the slowed bidi replay inside the 8 s loop; the rest holds the settled frame. */
private const val BIDI_REPLAY_MS: Double = 5_500.0

/** How long the replayed bullet fades out before the slowed bidi loop wraps around. */
private const val BIDI_WRAP_FADE_MS: Double = 450.0

/**
 * A large streaming AI chat answer (question bubble plus a markdown answer) using the deck's two
 * fade strategies: per-phrase `ShaderBrush` fades with the `0..9 # *` emoji guard (`shaderBrush`
 * and `digitTrap`), or the paced `RenderEffect(DST_OUT)` tail mask (`renderEffect`), whose
 * failure modes the `chipMark`, `bidiMark` and `ghostMark` params point out while `freeze` and
 * `failure` (2..4) hold the stream on the frame that shows each one.
 */
internal fun SpecimenBuilder.registerAiChatAnswerSpecimen() {
    val mode = choice(
        name = "mode",
        default = "shaderBrush",
        choices = listOf("shaderBrush", "digitTrap", "renderEffect"),
        label = "Fade Strategy",
    )
    val sizeSp = float(name = "sizeSp", default = 22f, range = 10f..48f, step = 1f, label = "Body Size")
    val marks = float(name = "marks", default = 1f, range = 0f..1f, label = "Guard Marks")
    val freeze = float(name = "freeze", default = 0f, range = 0f..1f, label = "Freeze Stream")
    val failure = float(name = "failure", default = 2f, range = 2f..4f, label = "Failure Frame")
    val chipMark = float(name = "chipMark", default = 0f, range = 0f..1f, label = "Chip Erase Mark")
    val bidiMark = float(name = "bidiMark", default = 0f, range = 0f..1f, label = "Bidi Sweep Mark")
    val bidiLoop = float(name = "bidiLoop", default = 0f, range = 0f..1f, label = "Bidi Slow Loop")
    val ghostMark = float(name = "ghostMark", default = 0f, range = 0f..1f, label = "Ghost Selection")
    val time = loop(name = "time", label = "AI Chat Stream", periodMs = STREAM_PREVIEW_LOOP_MS)

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val activeMode = mode()
        val answer = when (activeMode) {
            "digitTrap" -> AI_CHAT_DIGITS_ANSWER
            "renderEffect" -> AI_CHAT_HEBREW_ANSWER
            else -> AI_CHAT_PROSE_ANSWER
        }
        val tail = activeMode == "renderEffect"
        val phraseSchedule = remember(answer) {
            buildPhraseTweenSchedule(answer.flatText, buildDeterministicChunks(answer.flatText, seed = AI_CHAT_SEED))
        }
        val tailSchedule = remember(answer) {
            buildPacedTailMaskSchedule(answer.flatText, buildDeterministicChunks(answer.flatText, seed = AI_CHAT_SEED))
        }
        val freezeTimes = remember(answer) {
            if (tail) aiChatFailureHeads(answer).map { pacedTimeForHead(tailSchedule, it) } else emptyList()
        }
        // Stream-time window in which the first RTL run arrives and its tail fade settles, for the slowed bidi loop.
        val bidiWindow = remember(answer) {
            val run = answer.runRanges { it.rtl }.firstOrNull()
            if (!tail || run == null) {
                null
            } else {
                // Start at the bullet that holds the run, so the replay shows the sweep reach the Hebrew.
                val blockStart = answer.blockStarts.last { it <= run.first }
                val from = pacedTimeForHead(tailSchedule, blockStart)
                val to = pacedTimeForHead(tailSchedule, min(answer.flatText.length, run.last + 1 + tailSchedule.tailChars))
                from to to
            }
        }
        // Head positions the slowed bidi replay sweeps between: from the bullet start to past the RTL run's tail.
        val bidiHeads = remember(answer) {
            val run = answer.runRanges { it.rtl }.firstOrNull()
            if (!tail || run == null) {
                null
            } else {
                val blockStart = answer.blockStarts.last { it <= run.first }
                blockStart to min(answer.flatText.length, run.last + 1 + tailSchedule.tailChars)
            }
        }
        val bidiReplayFrom = remember(answer) {
            answer.runRanges { it.rtl }.firstOrNull()?.let { run -> answer.blockStarts.last { it <= run.first } } ?: 0
        }
        val phraseHits = remember(answer) {
            phraseSchedule.phrases.map { phraseTriggersDigitGuard(answer.flatText.substring(it.start, it.end)) }
        }
        val measurer = rememberTextMeasurer(cacheSize = 24)
        val bodySp = sizeSp()
        val styles = remember(tokens.ink, bodySp) { AiChatStyles(tokens.ink, bodySp) }
        val chips = remember(answer) { answer.runRanges { it.chip } }
        val rtlRuns = remember(answer) { answer.runRanges { it.rtl } }
        val blockAnnotateds = remember(answer, styles) {
            answer.blocks.map { block ->
                buildAnnotatedString {
                    for (run in block.runs) {
                        if (run.bold || run.chip) {
                            withStyle(
                                SpanStyle(
                                    fontWeight = if (run.bold) FontWeight.Bold else null,
                                    fontFamily = if (run.chip) styles.mono.fontFamily else null,
                                    fontSize = if (run.chip) styles.mono.fontSize else TextUnit.Unspecified,
                                ),
                            ) { append(run.text) }
                        } else {
                            append(run.text)
                        }
                    }
                }
            }
        }
        val layoutCache = remember(answer, styles) { AiChatLayoutCache() }
        val scratch = remember(answer) { AiChatFrameScratch(answer.flatText.length, answer.blocks.size) }

        ProvideSurfaceBackground(surfaceBg) {
            Canvas(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                if (bodySp <= 0f || this.size.width <= 1f || this.size.height <= 1f) return@Canvas
                val width = this.size.width
                val unit = 1.dp.toPx()

                // Defer animated param/clock reads into draw, and skip the loop clock when frozen.
                val freezeAmount = if (tail) freeze().coerceIn(0f, 1f) else 0f
                val nowMs = if (freezeAmount >= 1f) {
                    frozenTimeAt(freezeTimes, failure())
                } else {
                    val liveMs = when {
                        // Reduced motion shows the finished answer; stills catch it mid-stream so the fade shows.
                        reducedMotion -> AI_CHAT_SETTLED_MS
                        purpose == RenderPurpose.Still -> when (activeMode) {
                            "digitTrap" -> 2_300.0
                            "renderEffect" -> 1_750.0
                            else -> 2_300.0
                        }
                        else -> (time.declaredLoopMillis() % STREAM_PREVIEW_LOOP_MS).toDouble()
                    }
                    if (freezeAmount > 0f) {
                        val frozen = frozenTimeAt(freezeTimes, failure())
                        liveMs + (frozen - liveMs) * freezeAmount
                    } else {
                        liveMs
                    }
                }
                val slowLoop = bidiWindow != null && bidiLoop() >= 0.5f
                var replayFade = 1f
                val streamMs = if (slowLoop) {
                    val (from, to) = bidiWindow!!
                    if (purpose == RenderPurpose.Still || reducedMotion) {
                        to
                    } else {
                        val phase = (time.declaredLoopMillis() % STREAM_PREVIEW_LOOP_MS).toDouble()
                        // Fade the replayed bullet out just before the loop wraps, so it restarts from empty
                        // instead of snapping.
                        val toWrap = STREAM_PREVIEW_LOOP_MS - phase
                        if (toWrap < BIDI_WRAP_FADE_MS) replayFade = (toWrap / BIDI_WRAP_FADE_MS).toFloat().coerceIn(0f, 1f)
                        // At least 5x slower, and slow enough that the replay fills most of the loop.
                        val factor = max(BIDI_SLOW_FACTOR, BIDI_REPLAY_MS / (to - from).coerceAtLeast(1.0))
                        (from + phase / factor).coerceAtMost(to)
                    }
                } else {
                    nowMs
                }
                val envelope = if (slowLoop) 1f else streamLoopEnvelopeAlpha(nowMs)
                val marksAmount = marks().coerceIn(0f, 1f)
                val chipAmount = chipMark().coerceIn(0f, 1f)
                val bidiAmount = bidiMark().coerceIn(0f, 1f)
                val ghostAmount = ghostMark().coerceIn(0f, 1f)

                val text = answer.flatText
                val alphas = scratch.alphas
                val bulletAlphas = scratch.bulletAlphas
                val hitMask = scratch.hitMask
                val rebuilding = scratch.rebuilding
                alphas.fill(0f)
                hitMask.fill(false)
                rebuilding.fill(false)

                var pacedLen = text.length
                var thinking = false
                if (tail) {
                    val state = tailSchedule.stateAt(streamMs)
                    pacedLen = state.pacedLen
                    thinking = streamMs in 80.0..<tailSchedule.thinkMs
                    if (slowLoop) {
                        // Replaying the real schedule slowed down shows its bursts (the pacer catching up
                        // with each chunk, then waiting for the next) as stalls lasting seconds. Sweep the
                        // head at an even rate across the same window instead, with the same linear tail.
                        val (fromMs, toMs) = bidiWindow!!
                        val (fromHead, toHead) = bidiHeads!!
                        val progress = ((streamMs - fromMs) / (toMs - fromMs).coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
                        val head = fromHead + (toHead - fromHead) * progress
                        val tailLen = tailSchedule.tailChars.coerceAtLeast(1)
                        pacedLen = kotlin.math.ceil(head).toInt().coerceIn(0, text.length)
                        for (i in text.indices) {
                            alphas[i] = ((head - i - 0.5) / tailLen).coerceIn(0.0, 1.0).toFloat()
                        }
                        if (replayFade < 1f) {
                            for (i in bidiReplayFrom until text.length) alphas[i] *= replayFade
                        }
                    } else {
                        for (i in text.indices) alphas[i] = tailSchedule.charAlphaAt(i, state)
                    }
                    alphas.copyInto(bulletAlphas)
                    // RenderEffect sweeps along x: inside an RTL run the ramp runs against the reading order,
                    // so mirror it over the whole run and the visually leftmost (logically last) glyphs show first.
                    for (range in rtlRuns) {
                        if (pacedLen <= range.first) continue
                        val len = range.last + 1 - range.first
                        val tmp = scratch.rtlScratch
                        for (k in 0 until len) tmp[k] = alphas[range.first + k]
                        for (k in 0 until len) alphas[range.first + k] = tmp[len - 1 - k]
                    }
                } else {
                    thinking = nowMs in 80.0..<phraseSchedule.thinkMs
                    val guard = activeMode == "digitTrap"
                    phraseSchedule.phrases.forEachIndexed { index, phrase ->
                        val a = phraseSchedule.alphaAt(phrase, nowMs)
                        val isHit = guard && phraseHits[index]
                        for (i in phrase.start until min(phrase.end, text.length)) {
                            alphas[i] = a
                            if (isHit) hitMask[i] = true
                        }
                        if (isHit && a > 0.02f && a < 0.995f) {
                            val block = answer.blockStarts.indexOfLast { it <= phrase.start }
                            if (block >= 0) rebuilding[block] = true
                        }
                    }
                    alphas.copyInto(bulletAlphas)
                }
                for (i in alphas.indices) {
                    alphas[i] *= envelope
                    bulletAlphas[i] *= envelope
                }

                // Question bubble + block layouts are measured once per (width, density) and reused every frame.
                val bubblePadH = bodySp * 0.9f * unit
                val bubblePadV = bodySp * 0.55f * unit
                val bulletIndent = bodySp * 1.25f * unit
                val widthPx = width.toInt().coerceAtLeast(1)
                if (layoutCache.widthPx != widthPx || layoutCache.unitPx != unit) {
                    layoutCache.questionLayout = measurer.measure(
                        AnnotatedString(answer.question),
                        styles.question,
                        constraints = Constraints(maxWidth = (width * 0.86f - bubblePadH * 2f).toInt().coerceAtLeast(1)),
                    )
                    layoutCache.blockLayouts = answer.blocks.mapIndexed { index, block ->
                        val style = when (block.kind) {
                            ChatBlockKind.Heading -> styles.heading
                            else -> styles.body
                        }
                        val left = if (block.kind == ChatBlockKind.Bullet) bulletIndent else 0f
                        measurer.measure(
                            blockAnnotateds[index],
                            style,
                            constraints = Constraints(maxWidth = (width - left).toInt().coerceAtLeast(1)),
                        )
                    }
                    layoutCache.widthPx = widthPx
                    layoutCache.unitPx = unit
                }

                val questionLayout = layoutCache.questionLayout ?: return@Canvas
                val bubbleW = questionLayout.size.width + bubblePadH * 2f
                val bubbleH = questionLayout.size.height + bubblePadV * 2f
                val bubbleLeft = width - bubbleW
                drawRoundRect(
                    color = tokens.ink.copy(alpha = if (tokens.isDark) 0.14f else 0.075f),
                    topLeft = Offset(bubbleLeft, 0f),
                    size = Size(bubbleW, bubbleH),
                    cornerRadius = CornerRadius(bodySp * 1.1f * unit),
                )
                drawText(questionLayout, topLeft = Offset(bubbleLeft + bubblePadH, bubblePadV))

                var y = bubbleH + bodySp * 1.5f * unit
                if (thinking) {
                    val r = bodySp * 0.42f * unit
                    val startAngle = ((nowMs * 0.36) % 360.0).toFloat()
                    drawArc(
                        color = tokens.muted.copy(alpha = 0.8f),
                        startAngle = startAngle,
                        sweepAngle = 250f,
                        useCenter = false,
                        topLeft = Offset(0f, y + r * 0.4f),
                        size = Size(r * 2f, r * 2f),
                        style = Stroke(width = bodySp * 0.12f * unit, cap = StrokeCap.Round),
                    )
                }

                val blockLayouts = layoutCache.blockLayouts
                answer.blocks.forEachIndexed { index, block ->
                    val start = answer.blockStarts[index]
                    val left = if (block.kind == ChatBlockKind.Bullet) bulletIndent else 0f
                    val layout = blockLayouts[index]
                    val origin = Offset(left, y)
                    val blockEnd = start + block.text.length

                    if (block.kind == ChatBlockKind.Bullet) {
                        val bulletA = bulletAlphas[start]
                        if (bulletA > 0.003f) {
                            val dotR = bodySp * 0.16f * unit
                            val firstLineCenter = (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f
                            drawCircle(
                                color = tokens.ink.copy(alpha = bulletA),
                                radius = dotR,
                                center = Offset(bulletIndent * 0.4f, y + firstLineCenter),
                            )
                        }
                    }

                    // Behind the text: rebuild tint, digit-guard highlights, ghost selection, chip backgrounds.
                    if (rebuilding[index] && marksAmount > 0f) {
                        drawRebuildFrame(layout, origin, unit * bodySp * 0.35f, marksAmount, fill = true, lead = left)
                    }
                    if (!tail && marksAmount > 0f) {
                        drawDigitGuardHighlights(layout, block.text, start, origin, alphas, hitMask, marksAmount)
                    }
                    if (ghostAmount > 0f && index == answer.blocks.lastIndex) {
                        // The selection runs to the end of the block: the masked tail is already laid out, so it
                        // selects (and copies) text that has not been revealed yet.
                        val selEnd = blockEnd - start
                        if (selEnd > 0) {
                            val path = layout.getPathForRange(0, selEnd)
                            path.translate(origin)
                            drawPath(path, SmoothPalette.Turquoise.copy(alpha = 0.55f * ghostAmount))
                        }
                    }
                    for (chip in chips) {
                        if (chip.first < start || chip.last >= blockEnd) continue
                        val box = rangeBounds(layout, chip.first - start, chip.last - start + 1)?.translate(origin) ?: continue
                        // Narrow side padding so the chip keeps a visible gap to the words around it.
                        val pad = bodySp * 0.22f * unit
                        val padX = bodySp * 0.1f * unit
                        val chipRect = Rect(box.left - padX, box.top + pad * 0.3f, box.right + padX, box.bottom - pad * 0.3f)
                        val bg = if (tokens.isDark) Color(0xFF55615A) else Color(0xFFC3CCDC)
                        drawRoundRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(bg.copy(alpha = alphas[chip.first]), bg.copy(alpha = alphas[chip.last])),
                                startX = chipRect.left,
                                endX = chipRect.right,
                            ),
                            topLeft = chipRect.topLeft,
                            size = chipRect.size,
                            cornerRadius = CornerRadius(bodySp * 0.3f * unit),
                        )
                        if (chipAmount > 0f && pacedLen > chip.first) {
                            // An arrow draws in from below right and points at the chip's erased end.
                            val b = bodySp * unit
                            drawArrow(
                                from = Offset(chipRect.right + b * 3.2f, chipRect.bottom + b * 2.6f),
                                to = Offset(chipRect.right - b * 0.15f, chipRect.bottom + b * 0.3f),
                                color = SmoothPalette.StrawberryRed,
                                stroke = b * 0.13f,
                                head = b * 0.42f,
                                progress = chipAmount,
                            )
                        }
                    }

                    drawBlockTextWithAlphas(layout, start, block.text.length, origin, alphas)

                    if (rebuilding[index] && marksAmount > 0f) {
                        drawRebuildFrame(layout, origin, unit * bodySp * 0.35f, marksAmount, fill = false, lead = left)
                    }
                    if (bidiAmount > 0f) {
                        for (run in rtlRuns) {
                            if (run.first < start || run.last >= blockEnd || pacedLen <= run.first) continue
                            // In the slow loop the arrows draw in step with the run's reveal.
                            val runProgress = if (slowLoop) {
                                var sum = 0f
                                for (k in run.first..run.last) sum += alphas[k]
                                (sum / (run.last + 1 - run.first) / replayFade.coerceAtLeast(0.001f)).coerceIn(0f, 1f)
                            } else {
                                1f
                            }
                            val box = rangeBounds(layout, run.first - start, run.last - start + 1)?.translate(origin) ?: continue
                            val gap = bodySp * 0.18f * unit
                            val stroke = bodySp * 0.13f * unit
                            // Reading order (olive, right to left) above; the mask's sweep (red, left to right) below.
                            drawArrow(
                                from = Offset(box.right, box.top - gap),
                                to = Offset(box.left, box.top - gap),
                                color = SmoothPalette.OliveSlate.copy(alpha = bidiAmount * replayFade),
                                stroke = stroke,
                                head = bodySp * 0.38f * unit,
                                progress = runProgress,
                            )
                            drawArrow(
                                from = Offset(box.left, box.bottom + gap),
                                to = Offset(box.right, box.bottom + gap),
                                color = SmoothPalette.StrawberryRed.copy(alpha = bidiAmount * replayFade),
                                stroke = stroke,
                                head = bodySp * 0.38f * unit,
                                progress = runProgress,
                            )
                        }
                    }

                    y += layout.size.height + when (block.kind) {
                        ChatBlockKind.Heading -> bodySp * 0.55f * unit
                        else -> bodySp * 0.45f * unit
                    }
                }
            }
        }
    }
}

private fun frozenTimeAt(freezeTimes: List<Double>, failureValue: Float): Double {
    val v = failureValue.coerceIn(2f, 4f)
    val lo = v.toInt().coerceIn(2, 3)
    val f = (v - lo).coerceIn(0f, 1f)
    return freezeTimes[lo] + (freezeTimes[lo + 1] - freezeTimes[lo]) * f
}

private class AiChatLayoutCache {
    var widthPx: Int = -1
    var unitPx: Float = -1f
    var questionLayout: TextLayoutResult? = null
    var blockLayouts: List<TextLayoutResult> = emptyList()
}

private class AiChatFrameScratch(textLen: Int, blockCount: Int) {
    val alphas: FloatArray = FloatArray(textLen)
    val bulletAlphas: FloatArray = FloatArray(textLen)
    val hitMask: BooleanArray = BooleanArray(textLen)
    val rebuilding: BooleanArray = BooleanArray(blockCount)
    val rtlScratch: FloatArray = FloatArray(textLen)
}

/** Paints BananaCream highlights for digit-guard hits directly from the cached layout boxes. */
private fun DrawScope.drawDigitGuardHighlights(
    layout: TextLayoutResult,
    blockText: String,
    start: Int,
    origin: Offset,
    alphas: FloatArray,
    hitMask: BooleanArray,
    marksAmount: Float,
) {
    val len = min(blockText.length, layout.layoutInput.text.length)
    for (line in 0 until layout.lineCount) {
        val lineStart = layout.getLineStart(line)
        val lineEnd = min(layout.getLineEnd(line, visibleEnd = true), len)
        var runOpen = false
        var runAlpha = 0f
        var runLeft = 0f
        var runTop = 0f
        var runRight = 0f
        var runBottom = 0f

        fun flush() {
            if (!runOpen) return
            drawRect(
                color = SmoothPalette.BananaCream.copy(alpha = runAlpha * marksAmount),
                topLeft = Offset(origin.x + runLeft, origin.y + runTop),
                size = Size(runRight - runLeft, runBottom - runTop),
            )
            runOpen = false
        }

        for (i in lineStart until lineEnd) {
            val pos = start + i
            val a = alphas[pos]
            if (!hitMask[pos] || blockText[i].isWhitespace() || a <= 0.004f) {
                flush()
                continue
            }
            val b = layout.getBoundingBox(i)
            if (b.right <= b.left) {
                flush()
                continue
            }
            if (runOpen && abs(a - runAlpha) <= 0.004f && b.left <= runRight + 2f && b.right >= runLeft - 2f) {
                runLeft = min(runLeft, b.left)
                runTop = min(runTop, b.top)
                runRight = max(runRight, b.right)
                runBottom = max(runBottom, b.bottom)
            } else {
                flush()
                runOpen = true
                runAlpha = a
                runLeft = b.left
                runTop = b.top
                runRight = b.right
                runBottom = b.bottom
            }
        }
        flush()
    }
}

/** Paints a pre-measured block with per-phrase / per-char alpha in draw, with zero re-measurement. */
private fun DrawScope.drawBlockTextWithAlphas(
    layout: TextLayoutResult,
    start: Int,
    blockLength: Int,
    origin: Offset,
    alphas: FloatArray,
) {
    val len = min(blockLength, layout.layoutInput.text.length)
    if (len <= 0) return

    var minA = 1f
    var maxA = 0f
    for (i in 0 until len) {
        val a = alphas[start + i]
        if (a < minA) minA = a
        if (a > maxA) maxA = a
    }
    if (maxA <= 0.003f) return
    if (maxA - minA <= 0.004f) {
        drawText(layout, topLeft = origin, alpha = maxA)
        return
    }

    for (line in 0 until layout.lineCount) {
        val lineStart = layout.getLineStart(line)
        val lineEnd = min(layout.getLineEnd(line, visibleEnd = true), len)
        val lineTop = layout.getLineTop(line)
        val lineBottom = layout.getLineBottom(line)
        val lineLeft = layout.getLineLeft(line)
        val lineRight = layout.getLineRight(line)

        var runOpen = false
        var runAlpha = 0f
        var runLeft = 0f
        var runRight = 0f

        fun flush() {
            if (!runOpen) return
            val clipL = if (runLeft <= lineLeft + 1f) runLeft - 4f else runLeft
            val clipR = if (runRight >= lineRight - 1f) runRight + 4f else runRight
            clipRect(
                left = origin.x + clipL,
                top = origin.y + lineTop,
                right = origin.x + clipR,
                bottom = origin.y + lineBottom,
            ) {
                drawText(layout, topLeft = origin, alpha = runAlpha)
            }
            runOpen = false
        }

        for (i in lineStart until lineEnd) {
            val a = alphas[start + i]
            if (a <= 0.003f) {
                flush()
                continue
            }
            val b = layout.getBoundingBox(i)
            if (b.right <= b.left) continue
            if (runOpen && abs(a - runAlpha) <= 0.004f && b.left <= runRight + 2f && b.right >= runLeft - 2f) {
                runLeft = min(runLeft, b.left)
                runRight = max(runRight, b.right)
            } else {
                flush()
                runOpen = true
                runAlpha = a
                runLeft = b.left
                runRight = b.right
            }
        }
        flush()
    }
}

private class AiChatStyles(ink: Color, sizeSp: Float) {
    val question: TextStyle = SmoothFonts.googleSansStyle(sizeSp * 0.92f, FontWeight.Normal, color = ink, lineHeightSp = sizeSp * 0.92f * 1.32f)
    val heading: TextStyle = SmoothFonts.googleSansStyle(sizeSp * 1.2f, FontWeight.Bold, color = ink, lineHeightSp = sizeSp * 1.2f * 1.25f)
    val body: TextStyle = SmoothFonts.googleSansStyle(sizeSp, FontWeight.Normal, color = ink, lineHeightSp = sizeSp * 1.38f)
    val mono: TextStyle = SmoothFonts.monoStyle(sizeSp * 0.9f, FontWeight.Medium, color = ink)
}

private fun rangeBounds(layout: TextLayoutResult, start: Int, end: Int): Rect? {
    if (end <= start) return null
    var out: Rect? = null
    for (i in start until min(end, layout.layoutInput.text.length)) {
        val b = layout.getBoundingBox(i)
        out = out?.let { Rect(min(it.left, b.left), min(it.top, b.top), max(it.right, b.right), max(it.bottom, b.bottom)) } ?: b
    }
    return out
}

private fun DrawScope.drawRebuildFrame(layout: TextLayoutResult, origin: Offset, pad: Float, amount: Float, fill: Boolean, lead: Float) {
    var right = 0f
    for (line in 0 until layout.lineCount) right = max(right, layout.getLineRight(line))
    val rect = Rect(origin.x - lead - pad, origin.y - pad * 0.5f, origin.x + right + pad, origin.y + layout.size.height + pad * 0.5f)
    val corner = CornerRadius(pad * 0.8f)
    if (fill) {
        drawRoundRect(SmoothPalette.StrawberryRed.copy(alpha = 0.07f * amount), rect.topLeft, rect.size, corner)
    } else {
        drawRoundRect(
            SmoothPalette.StrawberryRed.copy(alpha = amount),
            rect.topLeft,
            rect.size,
            corner,
            style = Stroke(width = pad * 0.3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(pad * 1.1f, pad * 0.7f))),
        )
    }
}

/** Draws an arrow from [from] towards [to]; [progress] below 1 draws only the leading part of the shaft, head first at its tip. */
private fun DrawScope.drawArrow(from: Offset, to: Offset, color: Color, stroke: Float, head: Float, progress: Float = 1f) {
    val p = progress.coerceIn(0f, 1f)
    if (p <= 0.001f) return
    val dir = (to - from).let { d -> val len = d.getDistance().coerceAtLeast(0.001f); Offset(d.x / len, d.y / len) }
    val total = (to - from).getDistance()
    val tip = from + (to - from) * p
    // Keep the head size until the shaft is shorter than it, then shrink it with the shaft.
    val h = min(head, total * p)
    drawArrowHead(from, tip, dir, color, stroke, h)
}

private fun DrawScope.drawArrowHead(from: Offset, to: Offset, dir: Offset, color: Color, stroke: Float, head: Float) {
    drawLine(color, from, to - dir * (head * 0.6f), strokeWidth = stroke, cap = StrokeCap.Round)
    val normal = Offset(-dir.y, dir.x)
    val path = Path().apply {
        moveTo(to.x + dir.x * head * 0.2f, to.y + dir.y * head * 0.2f)
        lineTo(to.x - dir.x * head + normal.x * head * 0.55f, to.y - dir.y * head + normal.y * head * 0.55f)
        lineTo(to.x - dir.x * head - normal.x * head * 0.55f, to.y - dir.y * head - normal.y * head * 0.55f)
        close()
    }
    drawPath(path, color)
}

package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import dev.sebastiano.ciacola.inspector.LocalEffectiveBackgroundColor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

const val SMOOTH_WORD_FADE_TEXT_REF: String = "smooth.wordFadeText"
const val SMOOTH_CHAT_STREAM_REF: String = "smooth.chatStream"
const val SMOOTH_STREAMING_PREVIEW_REF: String = "smooth.streamingPreview"

private val STREAM_TRACE_WORDS: List<String> = listOf(
    "Streaming", "text", "feels", "effortless", "when", "each", "incoming", "token", "settles",
    "gently", "into", "place", "without", "shaking", "paragraphs", "around", "it.", "Yet",
    "behind", "that", "quiet", "fade", "sits", "shaping,", "line", "breaking,", "bidi",
    "reordering,", "and", "glyph", "rasterization", "working", "together", "at", "120", "Hz.",
)

private val FOUR_HUNDRED_WORD_SAMPLE: List<String> = buildList {
    val base = listOf(
        "Every", "incoming", "token", "in", "a", "long", "streaming", "response", "forces",
        "Compose", "to", "check", "whether", "the", "paragraph", "key", "changed.", "When",
        "SpanStyle", "alpha", "updates", "on", "every", "animation", "frame,", "AnnotatedString",
        "equality", "fails", "and", "MultiParagraphLayoutCache", "discards", "its", "shaped",
        "runs.", "HarfBuzz", "re-runs", "bidi", "classification,", "fallback", "lookup,", "and",
        "line", "wrapping", "for", "all", "four", "hundred", "words", "again.",
    )
    while (size < 78) {
        addAll(base)
    }
}.take(78)

/**
 * Atomic Attempt #9 layered `MultiParagraph` word-by-word fade-in text block. Timing (`beat`,
 * `delayMs`, `durationMs`) lives natively on each node's `entrance` track in `.deck.json`.
 */
internal fun SpecimenBuilder.registerWordFadeTextSpecimen() {
    val entrance = track(name = "entrance", beat = 1, durationMs = 700)
    val text = string(name = "text", default = "Smooth entrance", label = "Text")
    val variant = choice(
        name = "variant",
        default = "display",
        choices = listOf("display", "editorial"),
        label = "Text Variant",
    )
    val textColor = color(name = "textColor", default = SmoothPalette.GhostWhite, label = "Text Color")
    val wordStaggerMs = int(
        name = "wordStaggerMs",
        default = 170,
        range = 20..400,
        step = 10,
        label = "Word Stagger (ms)",
    )
    val wordFadeMs = int(
        name = "wordFadeMs",
        default = 340,
        range = 80..800,
        step = 10,
        label = "Word Fade (ms)",
    )

    content {
        val currentText = text()
        val currentVariant = variant()
        val resolvedColor = textColor()
        val stagger = wordStaggerMs().toLong()
        val fade = wordFadeMs().toLong()
        val wordCount = remember(currentText) { findWordRanges(currentText).size.coerceAtLeast(1) }
        val totalSpanMs = maxOf((wordCount - 1L) * stagger + fade, 1L)
        val progress = when {
            purpose == RenderPurpose.Still -> 1f
            reducedMotion -> if (beat >= 1 || entrance() >= 0.5f) 1f else 0f
            else -> entrance().coerceIn(0f, 1f)
        }
        val elapsedMs = (progress * totalSpanMs).toLong()
        val surfaceBg = effectiveBackground ?: SmoothPalette.StrawberryRed
        val isDisplay = currentVariant == "display"
        val style = if (isDisplay) {
            SmoothFonts.displayStyle(
                sizeSp = 64f,
                weight = FontWeight.Black,
                color = resolvedColor,
                lineHeightSp = 74f,
                letterSpacingSp = -1.2f,
            )
        } else {
            SmoothFonts.editorialStyle(
                sizeSp = 36f,
                weight = FontWeight.Medium,
                italic = true,
                color = resolvedColor,
                lineHeightSp = 46f,
            )
        }

        ProvideSurfaceBackground(surfaceBg) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier())
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                AttemptNineTitleFade(
                    text = currentText,
                    style = style,
                    elapsedMs = elapsedMs,
                    startDelayMs = 0L,
                    wordStaggerMs = stagger,
                    wordFadeMs = fade,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (isDisplay) 90.dp else 56.dp),
                )
            }
        }
    }
}

/** Burst-mode chunks as (landing time in ms, words shown from then on): four uneven jumps. */
internal val CHAT_BURST_CHUNKS: List<Pair<Long, Int>> = listOf(
    1_250L to 9,
    2_350L to 17,
    3_500L to 27,
    4_700L to 36,
)

/**
 * Alpha of typing dot [dot] (0..2) at [ms]: each dot swells in turn and rests between, a slow
 * 1.4 s wave rather than all three pulsing together.
 */
internal fun chatTypingDotAlpha(ms: Long, dot: Int, still: Boolean = false): Float {
    if (still) return 0.6f
    val period = 1_400f
    val phase = (((ms - dot * 220L).toFloat() % period) + period) % period / period
    val bump = if (phase < 0.45f) sin(PI.toFloat() * phase / 0.45f) else 0f
    return 0.22f + 0.68f * bump
}

/**
 * Atomic live streaming chat paragraph (`mode = "smooth"` for 220 ms per-token fade, `"burst"` for
 * four uneven chunk jumps, with sequential typing dots until the first one lands). Headings and
 * dividers belong in `.deck.json`.
 */
internal fun SpecimenBuilder.registerChatStreamSpecimen() {
    val mode = choice(
        name = "mode",
        default = "smooth",
        choices = listOf("smooth", "burst"),
        label = "Stream Mode",
    )
    // Settled hold (6200..7750 ms) and 250 ms wrap fade-out live inside the 8 s cycle so the loop
    // clock keeps advancing through the fade instead of clamping flat across pauseMs. Each node owns
    // its clock, so a stream that enters on a later beat can start from t = 0 (`loopConfigs` start).
    val time = loop(name = "time", label = "Chat Stream", periodMs = 8_000L, perNode = true)

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val activeMode = mode()
        val cycleMs = if (reducedMotion || purpose == RenderPurpose.Still) {
            3_950L
        } else {
            time.declaredLoopMillis().coerceIn(0L, 7_999L)
        }
        val activeMs = cycleMs.coerceAtMost(6_200L)
        val envelope = if (reducedMotion || purpose == RenderPurpose.Still) {
            1f
        } else {
            loopWrapEnvelopeAlpha(
                cycleMs = cycleMs.toDouble(),
                periodMs = 8_000.0,
                fadeMs = 250.0,
            )
        }

        // Shared 115 ms/word arrival schedule so side-by-side placements stay in exact lockstep.
        val tokenIntervalMs = 115L
        val arrivedCount = ((activeMs / tokenIntervalMs).toInt() + 1).coerceIn(1, STREAM_TRACE_WORDS.size)
        // Burst mode lands the same words in four uneven chunks, each a little behind the smooth
        // stream; typing dots wait in place of the reply until the first chunk lands.
        val burstCount = CHAT_BURST_CHUNKS.lastOrNull { activeMs >= it.first }?.second ?: 0
        val enterFade = if (reducedMotion || purpose == RenderPurpose.Still) 1f else (activeMs / 160f).coerceIn(0f, 1f)

        val annotated = buildAnnotatedString {
            if (activeMode == "burst") {
                for (i in 0 until burstCount) {
                    if (length > 0) append(" ")
                    withStyle(SpanStyle(color = tokens.ink.copy(alpha = envelope))) {
                        append(STREAM_TRACE_WORDS[i])
                    }
                }
                // The typing dots only stand in for the reply until its first chunk lands.
                if (burstCount == 0) {
                    for (dot in 0 until 3) {
                        if (dot > 0) append(" ")
                        val alpha = chatTypingDotAlpha(activeMs, dot, still = reducedMotion || purpose == RenderPurpose.Still)
                        withStyle(SpanStyle(color = tokens.muted.copy(alpha = alpha * enterFade * envelope))) {
                            append("•")
                        }
                    }
                }
            } else {
                for (i in STREAM_TRACE_WORDS.indices) {
                    val alpha = (if (i >= arrivedCount) {
                        0f
                    } else {
                        val age = (activeMs - i * tokenIntervalMs).toFloat()
                        easeOutCubic(age / 220f)
                    }.coerceIn(0f, 1f)) * envelope
                    if (alpha <= 0.005f) continue
                    if (length > 0) append(" ")
                    withStyle(SpanStyle(color = tokens.ink.copy(alpha = alpha))) {
                        append(STREAM_TRACE_WORDS[i])
                    }
                }
            }
        }

        ProvideSurfaceBackground(surfaceBg) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier()),
                contentAlignment = Alignment.TopStart,
            ) {
                BasicText(
                    text = annotated,
                    style = SmoothFonts.bodyStyle(24f, FontWeight.Normal, color = tokens.ink, lineHeightSp = 34f),
                )
            }
        }
    }
}

/**
 * Atomic live streaming text preview (Attempt #0 at 5 and 400 words, plus the legacy Option A/B modes).
 */
internal fun SpecimenBuilder.registerStreamingPreviewSpecimen() {
    val mode = choice(
        name = "mode",
        default = "5w",
        choices = listOf("5w", "400w", "shaderBrush", "digitTrap", "renderEffect"),
        label = "Preview Mode",
    )
    val time = loop(name = "time", label = "Streaming Preview", periodMs = STREAM_PREVIEW_LOOP_MS)

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val activeMode = mode()
        val stillMs = when (activeMode) {
            "shaderBrush" -> 1_650L
            "digitTrap" -> 1_850L
            "renderEffect" -> 1_750L
            else -> 4_200L
        }
        val elapsedMs = when {
            purpose == RenderPurpose.Still -> stillMs
            reducedMotion -> if (activeMode == "5w" || activeMode == "400w") stillMs else 4_500L
            else -> time.declaredLoopMillis()
        }

        val animateWrap = !reducedMotion && purpose != RenderPurpose.Still

        ProvideSurfaceBackground(surfaceBg) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier()),
                contentAlignment = Alignment.CenterStart,
            ) {
                when (activeMode) {
                    "5w" -> AttemptZeroPreview(
                        words = listOf("I", "can", "fade", "text", "smoothly", "now!"),
                        elapsedMs = elapsedMs,
                        staggerMs = 180L,
                        animateWrap = animateWrap,
                        ink = tokens.ink,
                        surfaceBg = surfaceBg,
                        fadeBottom = false,
                        bodyStyle = SmoothFonts.bodyStyle(28f, FontWeight.Medium, color = tokens.ink, lineHeightSp = 38f),
                    )
                    "400w" -> AttemptZeroPreview(
                        words = FOUR_HUNDRED_WORD_SAMPLE,
                        elapsedMs = elapsedMs,
                        staggerMs = 45L,
                        animateWrap = animateWrap,
                        ink = tokens.ink,
                        surfaceBg = surfaceBg,
                        fadeBottom = true,
                        bodyStyle = SmoothFonts.bodyStyle(16f, FontWeight.Normal, color = tokens.ink, lineHeightSp = 22f),
                    )
                    "shaderBrush" -> OptionAPreview(
                        elapsedMs = elapsedMs,
                        digitTrap = false,
                        tokens = tokens,
                        surfaceBg = surfaceBg,
                        reducedMotion = reducedMotion,
                    )
                    "digitTrap" -> OptionAPreview(
                        elapsedMs = elapsedMs,
                        digitTrap = true,
                        tokens = tokens,
                        surfaceBg = surfaceBg,
                        reducedMotion = reducedMotion,
                    )
                    else -> OptionBPreview(
                        elapsedMs = elapsedMs,
                        tokens = tokens,
                        surfaceBg = surfaceBg,
                        reducedMotion = reducedMotion,
                    )
                }
            }
        }
    }
}

@Composable
private fun AttemptZeroPreview(
    words: List<String>,
    elapsedMs: Long,
    staggerMs: Long,
    animateWrap: Boolean,
    ink: Color,
    surfaceBg: Color,
    fadeBottom: Boolean,
    bodyStyle: TextStyle,
) {
    val localMs = elapsedMs % 4_000L
    val envelope = if (animateWrap) {
        loopWrapEnvelopeAlpha(cycleMs = localMs.toDouble(), periodMs = 4_000.0, fadeMs = 250.0)
    } else {
        1f
    }
    val annotated = buildAnnotatedString {
        words.forEachIndexed { idx, w ->
            val rawAlpha = easeOutCubic(((localMs - idx * staggerMs).toFloat() / 240f).coerceIn(0f, 1f))
            val alpha = 0.08f + (rawAlpha - 0.08f).coerceAtLeast(0f) * envelope
            if (idx > 0) append(" ")
            withStyle(SpanStyle(color = ink.copy(alpha = alpha))) {
                append(w)
            }
        }
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize().clipToBounds()) {
        // Only whole lines: a line cut by the bottom edge would peek out as a row of glyph tops.
        val lineHeightPx = with(LocalDensity.current) { bodyStyle.lineHeight.toPx() }
        val maxHeightPx = with(LocalDensity.current) { maxHeight.toPx() }
        val wholeLines = if (lineHeightPx > 0f) (maxHeightPx / lineHeightPx).toInt().coerceAtLeast(1) else Int.MAX_VALUE
        BasicText(
            text = annotated,
            style = bodyStyle,
            maxLines = wholeLines,
            overflow = TextOverflow.Clip,
        )
        if (fadeBottom) {
            // Fades the last whole line out, hinting that the wall keeps going.
            val density = LocalDensity.current
            val fadeTop = with(density) { (lineHeightPx * wholeLines - 40.dp.toPx()).coerceAtLeast(0f).toDp() }
            Box(
                modifier = Modifier
                    .offset(y = fadeTop)
                    .fillMaxWidth()
                    .height(40.dp)
                    .background(Brush.verticalGradient(colors = listOf(Color.Transparent, surfaceBg))),
            )
        }
    }
}

@Composable
private fun OptionAPreview(
    elapsedMs: Long,
    digitTrap: Boolean,
    tokens: SmoothCanvasTokens,
    surfaceBg: Color,
    reducedMotion: Boolean,
) {
    val doc = if (digitTrap) OPTION_A_DIGIT_TRAP_DOC else SHARED_OPTION_PREVIEW_DOC
    val schedule = remember(digitTrap) {
        val stream = buildDeterministicChunks(doc.flatText, seed = 1_234)
        buildPhraseTweenSchedule(fullText = doc.flatText, stream = stream)
    }
    val nowMs = (elapsedMs % STREAM_PREVIEW_LOOP_MS).toDouble()
    val envelope = streamLoopEnvelopeAlpha(nowMs)
    val isThinking = !reducedMotion && nowMs in 80.0..<schedule.thinkMs
    val isStreaming = schedule.isStreamingAt(nowMs) && envelope > 0.25f

    val cardShape = RoundedCornerShape(14.dp)
    val headingStyle = SmoothFonts.googleSansStyle(17f, FontWeight.Bold, color = tokens.ink, lineHeightSp = 21f)
    val bodyStyle = SmoothFonts.googleSansStyle(14f, FontWeight.Normal, color = tokens.ink, lineHeightSp = 19f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(cardShape)
            .background(surfaceBg, cardShape)
            .border(1.dp, tokens.hairline, cardShape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Monochrome header vibe
            Row(
                modifier = Modifier.fillMaxWidth().height(20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Canvas(modifier = Modifier.size(18.dp)) {
                    drawCircle(color = tokens.ink)
                    drawCircle(
                        color = surfaceBg,
                        radius = size.minDimension * 0.24f,
                        style = Stroke(width = 1.6f),
                    )
                }
                BasicText(
                    text = "Option A",
                    maxLines = 1,
                    softWrap = false,
                    style = SmoothFonts.googleSansStyle(14f, FontWeight.SemiBold, color = tokens.ink, lineHeightSp = 18f),
                )
                Spacer(modifier = Modifier.weight(1f))
                if (isThinking) {
                    ThinkingRingIndicator(
                        nowMs = nowMs,
                        color = tokens.muted,
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Per-phrase FastOutSlowIn (250 ms) with power-law backpressure stagger (40 ms, exp 0.7)
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                var pos = 0
                for (block in doc.blocks) {
                    var firstPhraseAlpha = 0f
                    var sawFirstPhrase = false
                    val annotated = buildAnnotatedString {
                        for (run in block.runs) {
                            val r0 = pos
                            val r1 = pos + run.text.length
                            pos = r1
                            for (phrase in schedule.phrases) {
                                if (phrase.end <= r0 || phrase.start >= r1) continue
                                val sliceStart = maxOf(phrase.start, r0)
                                val sliceEnd = minOf(phrase.end, r1)
                                if (sliceEnd <= sliceStart) continue
                                val slice = doc.flatText.substring(sliceStart, sliceEnd)
                                val rawAlpha = schedule.alphaAt(phrase, nowMs) * envelope
                                if (!sawFirstPhrase) {
                                    firstPhraseAlpha = rawAlpha
                                    sawFirstPhrase = true
                                }
                                val isDigitHit = digitTrap &&
                                    rawAlpha > 0.04f &&
                                    phraseTriggersDigitGuard(doc.flatText.substring(phrase.start, phrase.end))
                                withStyle(
                                    SpanStyle(
                                        color = if (isDigitHit) {
                                            SmoothPalette.OliveInk.copy(alpha = rawAlpha)
                                        } else {
                                            tokens.ink.copy(alpha = rawAlpha)
                                        },
                                        background = if (isDigitHit) {
                                            SmoothPalette.BananaCream.copy(alpha = rawAlpha)
                                        } else {
                                            Color.Unspecified
                                        },
                                        fontWeight = if (run.bold) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                ) {
                                    append(slice)
                                }
                            }
                        }
                    }
                    pos += 1 // trailing newline in flatText
                    when (block.kind) {
                        StreamBlockKind.Heading -> BasicText(
                            text = annotated,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = headingStyle,
                        )
                        StreamBlockKind.Paragraph -> BasicText(
                            text = annotated,
                            maxLines = 2,
                            style = bodyStyle,
                        )
                        StreamBlockKind.Bullet -> Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                        ) {
                            BasicText(
                                text = "•",
                                style = bodyStyle.copy(color = tokens.ink.copy(alpha = firstPhraseAlpha)),
                                modifier = Modifier.width(12.dp),
                            )
                            BasicText(
                                text = annotated,
                                maxLines = 2,
                                style = bodyStyle,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Compact pill composer with monochrome circular action button
            StreamComposerPill(
                isStreaming = isStreaming,
                accentColor = tokens.ink,
                onAccentColor = surfaceBg,
                hairlineColor = tokens.hairline,
                mutedColor = tokens.muted,
                hintStyle = SmoothFonts.googleSansStyle(14f, FontWeight.Normal, color = tokens.muted, lineHeightSp = 16f),
            )
        }
    }
}

@Composable
private fun OptionBPreview(
    elapsedMs: Long,
    tokens: SmoothCanvasTokens,
    surfaceBg: Color,
    reducedMotion: Boolean,
) {
    val doc = SHARED_OPTION_PREVIEW_DOC
    val schedule = remember {
        val stream = buildDeterministicChunks(doc.flatText, seed = 1_234)
        buildPacedTailMaskSchedule(fullText = doc.flatText, stream = stream)
    }
    val nowMs = (elapsedMs % STREAM_PREVIEW_LOOP_MS).toDouble()
    val envelope = streamLoopEnvelopeAlpha(nowMs)
    val state = schedule.stateAt(nowMs)
    val isThinking = !reducedMotion && nowMs in 80.0..<schedule.thinkMs
    val isStreaming = state.isStreaming && envelope > 0.25f

    val cardShape = RoundedCornerShape(14.dp)
    val headingStyle = SmoothFonts.editorialStyle(
        sizeSp = 18f,
        weight = FontWeight.SemiBold,
        italic = false,
        color = tokens.ink,
        lineHeightSp = 22f,
    )
    val bodyStyle = SmoothFonts.bodyStyle(
        sizeSp = 14f,
        weight = FontWeight.Normal,
        color = tokens.ink,
        lineHeightSp = 19.5f,
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(cardShape)
            .background(surfaceBg, cardShape)
            .border(1.dp, tokens.hairline, cardShape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Warm accent star-emblem header vibe
            Row(
                modifier = Modifier.fillMaxWidth().height(20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Canvas(modifier = Modifier.size(18.dp)) {
                    drawCircle(color = SmoothPalette.StrawberryRed)
                    val cx = size.width * 0.5f
                    val cy = size.height * 0.5f
                    val r = size.minDimension * 0.27f
                    for (ray in 0 until 4) {
                        val angle = ray * (PI.toFloat() / 4f)
                        val dx = cos(angle) * r
                        val dy = sin(angle) * r
                        drawLine(
                            color = SmoothPalette.GhostWhite,
                            start = Offset(cx - dx, cy - dy),
                            end = Offset(cx + dx, cy + dy),
                            strokeWidth = 1.5f,
                            cap = StrokeCap.Round,
                        )
                    }
                }
                BasicText(
                    text = "Option B",
                    maxLines = 1,
                    softWrap = false,
                    style = SmoothFonts.bodyStyle(14f, FontWeight.Bold, color = tokens.ink, lineHeightSp = 18f),
                )
                Spacer(modifier = Modifier.weight(1f))
                if (isThinking) {
                    ThinkingRingIndicator(
                        nowMs = nowMs,
                        color = tokens.muted,
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // 33 ms pacing + 200 ms easeOutCubic boundary + 24-char linear tail ramp
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                var pos = 0
                for (block in doc.blocks) {
                    val bulletCharIndex = pos
                    val annotated = buildAnnotatedString {
                        for (run in block.runs) {
                            val weight = if (run.bold) FontWeight.Bold else FontWeight.Normal
                            for (ch in run.text) {
                                val alpha = schedule.charAlphaAt(pos, state) * envelope
                                withStyle(
                                    SpanStyle(
                                        color = tokens.ink.copy(alpha = alpha),
                                        fontWeight = weight,
                                    ),
                                ) {
                                    append(ch)
                                }
                                pos += 1
                            }
                        }
                    }
                    pos += 1 // trailing newline in flatText
                    val bulletAlpha = schedule.charAlphaAt(bulletCharIndex, state) * envelope
                    when (block.kind) {
                        StreamBlockKind.Heading -> BasicText(
                            text = annotated,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = headingStyle,
                        )
                        StreamBlockKind.Paragraph -> BasicText(
                            text = annotated,
                            maxLines = 2,
                            style = bodyStyle,
                        )
                        StreamBlockKind.Bullet -> Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                        ) {
                            BasicText(
                                text = "•",
                                style = bodyStyle.copy(color = tokens.ink.copy(alpha = bulletAlpha)),
                                modifier = Modifier.width(12.dp),
                            )
                            BasicText(
                                text = annotated,
                                maxLines = 2,
                                style = bodyStyle,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Compact pill composer with warm accent circular action button
            StreamComposerPill(
                isStreaming = isStreaming,
                accentColor = SmoothPalette.StrawberryRed,
                onAccentColor = SmoothPalette.GhostWhite,
                hairlineColor = tokens.hairline,
                mutedColor = tokens.muted,
                hintStyle = SmoothFonts.bodyStyle(14f, FontWeight.Normal, color = tokens.muted, lineHeightSp = 16f),
            )
        }
    }
}

@Composable
private fun ThinkingRingIndicator(
    nowMs: Double,
    color: Color,
) {
    Canvas(modifier = Modifier.size(12.dp)) {
        val sweep = 250f
        val startAngle = ((nowMs * 0.36) % 360.0).toFloat()
        drawArc(
            color = color.copy(alpha = 0.72f),
            startAngle = startAngle,
            sweepAngle = sweep,
            useCenter = false,
            style = Stroke(width = 1.8f, cap = StrokeCap.Round),
        )
    }
}

@Composable
private fun StreamComposerPill(
    isStreaming: Boolean,
    accentColor: Color,
    onAccentColor: Color,
    hairlineColor: Color,
    mutedColor: Color,
    hintStyle: TextStyle,
) {
    val pillShape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp)
            .clip(pillShape)
            .border(1.dp, hairlineColor, pillShape)
            .padding(start = 10.dp, end = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = if (isStreaming) "" else "Ask follow-up…",
            maxLines = 1,
            softWrap = false,
            style = hintStyle.copy(color = mutedColor.copy(alpha = 0.72f)),
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(CircleShape)
                .background(accentColor),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(10.dp)) {
                if (isStreaming) {
                    val side = size.minDimension * 0.56f
                    val off = (size.minDimension - side) * 0.5f
                    drawRoundRect(
                        color = onAccentColor,
                        topLeft = Offset(off, off),
                        size = Size(side, side),
                        cornerRadius = CornerRadius(1.5f, 1.5f),
                    )
                } else {
                    val cx = size.width * 0.5f
                    drawLine(
                        color = onAccentColor,
                        start = Offset(cx, size.height * 0.80f),
                        end = Offset(cx, size.height * 0.22f),
                        strokeWidth = 1.6f,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = onAccentColor,
                        start = Offset(cx - size.width * 0.25f, size.height * 0.45f),
                        end = Offset(cx, size.height * 0.20f),
                        strokeWidth = 1.6f,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = onAccentColor,
                        start = Offset(cx + size.width * 0.25f, size.height * 0.45f),
                        end = Offset(cx, size.height * 0.20f),
                        strokeWidth = 1.6f,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}

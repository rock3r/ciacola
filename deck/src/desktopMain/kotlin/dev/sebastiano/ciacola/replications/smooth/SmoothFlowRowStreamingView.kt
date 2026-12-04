package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** The sentence the streaming FlowRow receives, long enough to wrap onto a few rows. */
private const val STREAMING_SENTENCE: String =
    "Freshly brewed coffee warms the quiet morning desk beside the open window while the city slowly wakes up outside"

/** One loop: the stream (about 4 s), a hold on the full sentence, then a fade before it restarts. */
internal const val FLOW_STREAMING_CYCLE_MS: Long = 6_000L
private const val STREAM_START_MS: Double = 300.0
private const val HOLD_END_MS: Double = 5_500.0
private const val WORD_FADE_MS: Float = 260f
private const val FLASH_MS: Double = 380.0

/**
 * `s17`: the per-word FlowRow while an answer streams in. Chunks arrive on the shared deterministic
 * chunk clock and rarely end on a word boundary, so a partial word waits in a dashed, empty box
 * until the chunk that completes it arrives; then it becomes a real `Text` box and fades in. Every
 * chunk that arrives changes the FlowRow's children, so the "recomposition" label flashes each time.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StreamingFlowRowView(
    elapsedMs: Long,
    isStill: Boolean,
    tokens: SmoothCanvasTokens,
) {
    val stream = remember {
        buildDeterministicChunks(STREAMING_SENTENCE, minGapMs = 110, extraGapMs = 150)
    }
    // Words with their [start, end) offsets in the sentence.
    val words = remember {
        Regex("\\S+").findAll(STREAMING_SENTENCE).map { it.range.first to it.range.last + 1 }.toList()
    }
    // The shared loop keeps running from the previous slide; restart this one from its first frame.
    val anchor = remember { FlowStreamAnchor() }
    if (anchor.ms < 0L) anchor.ms = elapsedMs
    val localMs = if (isStill) 2_600.0 else Math.floorMod(elapsedMs - anchor.ms, FLOW_STREAMING_CYCLE_MS).toDouble()
    val streamMs = localMs - STREAM_START_MS

    val arrived = stream.chunks.lastOrNull { it.arrivalMs <= streamMs }?.end ?: 0
    fun arrivalOf(offset: Int): Double = stream.chunks.first { it.end >= offset }.arrivalMs
    val envelope = if (localMs > HOLD_END_MS) {
        (1.0 - (localMs - HOLD_END_MS) / (FLOW_STREAMING_CYCLE_MS - HOLD_END_MS)).coerceIn(0.0, 1.0).toFloat()
    } else {
        1f
    }
    // A flash per arrived chunk; overlapping flashes keep the brightest one.
    var flash = 0f
    if (!isStill) {
        for (chunk in stream.chunks) {
            val age = streamMs - chunk.arrivalMs
            if (age < 0.0) break
            if (age < FLASH_MS) flash = maxOf(flash, (1.0 - age / FLASH_MS).toFloat())
        }
    } else {
        flash = 1f
    }

    // The label sits at a fixed spot under the rows, so the growing FlowRow never pushes it around.
    Box(modifier = Modifier.fillMaxSize().alpha(envelope)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().align(Alignment.TopStart),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.Start),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            for ((start, end) in words) {
                when {
                    // A complete word: its own Text, fading in from when its last chunk arrived.
                    arrived >= end && (end == STREAMING_SENTENCE.length || arrived > end) -> {
                        val age = (streamMs - arrivalOf(minOf(end + 1, STREAMING_SENTENCE.length))).toFloat()
                        val alpha = if (isStill) 1f else easeOutCubic((age / WORD_FADE_MS).coerceIn(0f, 1f))
                        StreamingWordBox(STREAMING_SENTENCE.substring(start, end), alpha, tokens)
                    }
                    // A partial word: buffered until the chunk that completes it arrives.
                    arrived > start -> PendingWordBox(STREAMING_SENTENCE.substring(start, arrived), tokens)
                    else -> Unit
                }
            }
        }
        BasicText(
            text = "recomposition",
            modifier = Modifier.align(Alignment.BottomStart).alpha(flash),
            style = SmoothFonts.monoStyle(26f, FontWeight.Bold, SmoothPalette.StrawberryRed),
        )
    }
}

private class FlowStreamAnchor {
    var ms: Long = -1L
}

@Composable
private fun StreamingWordBox(word: String, alpha: Float, tokens: SmoothCanvasTokens) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .border(1.dp, tokens.hairline, shape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        BasicText(
            text = word,
            modifier = Modifier.alpha(alpha),
            style = SmoothFonts.bodyStyle(22f, FontWeight.Medium, color = tokens.ink),
        )
    }
}

/** A dashed grey box holding the buffered partial word, shown in grey until the word completes. */
@Composable
private fun PendingWordBox(partial: String, tokens: SmoothCanvasTokens) {
    val dash = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 6f)) }
    Box(
        modifier = Modifier
            .drawBehind {
                drawRoundRect(
                    color = tokens.muted.copy(alpha = tokens.muted.alpha * 0.55f),
                    cornerRadius = CornerRadius(6.dp.toPx()),
                    style = Stroke(width = 1.5.dp.toPx(), pathEffect = dash),
                )
            }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        BasicText(
            text = partial,
            style = SmoothFonts.bodyStyle(22f, FontWeight.Medium, color = tokens.muted.copy(alpha = tokens.muted.alpha * 0.7f)),
        )
    }
}

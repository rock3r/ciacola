package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.withFrameNanos
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.timeline.PreviewPoint

/** How a preview plays its range. */
internal sealed interface PreviewPlay {
    /** Rest on one frame, [fraction] of the way through. */
    data class Still(val fraction: Float) : PreviewPlay

    /** Repeat with a short lead-in and a hold at the end. */
    data object Loop : PreviewPlay

    /** Play once, hold the end briefly, then return. */
    data object Once : PreviewPlay
}

/**
 * Plays [animatic] from Build Step [from] to Build Step [to] (which may be on the next slide, for
 * a transition), seeking it the way the timeline scrubber does, so the preview is the motion as it
 * plays on stage. Each segment in the range gets its measured share of the time; when nothing can
 * be measured the range lasts [sweepMs]. Returns at once for a missing step, and after one sweep
 * for [PreviewPlay.Once]; a loop runs until cancelled.
 */
internal suspend fun playRange(animatic: Animatic, from: PreviewPoint, to: PreviewPoint, sweepMs: Int, play: PreviewPlay) {
    fun stateOf(point: PreviewPoint) = animatic.stateDescriptors.firstOrNull {
        it.sceneIndex == point.scene && it.frameIndex == point.frame && !it.isBoundaryStart && !it.isBoundaryEnd
    }?.stateIndex
    val first = stateOf(from) ?: return
    val last = stateOf(to) ?: return
    if (last <= first) return
    val segments = (first until last).toList()
    val weights = segments.map { segment ->
        animatic.seekToSegment(segment, 0.5f, rebuildScene = false)
        (animatic.effectiveDurationNanos() / 1_000_000L).coerceAtLeast(0L)
    }
    val measured = weights.sum()
    val shares = if (measured > 0) weights.map { it.toDouble() / measured } else segments.map { 1.0 / segments.size }
    val sweep = (if (measured > 0) measured else sweepMs.toLong()).coerceIn(MIN_SWEEP_MS, MAX_SWEEP_MS)

    suspend fun seek(fraction: Float) {
        var rest = fraction.toDouble().coerceIn(0.0, 1.0)
        for ((i, share) in shares.withIndex()) {
            val isLast = i == shares.lastIndex
            if (rest <= share || isLast) {
                val local = if (share <= 0.0) 1f else (rest / share).toFloat().coerceIn(0f, 1f)
                animatic.seekToSegment(segments[i], local, rebuildScene = false)
                return
            }
            rest -= share
        }
    }

    when (play) {
        is PreviewPlay.Still -> seek(play.fraction)
        PreviewPlay.Once -> {
            seek(0f)
            val start = withFrameNanos { it }
            while (true) {
                val elapsedMs = (withFrameNanos { it } - start) / 1_000_000L
                seek((elapsedMs.toFloat() / sweep).coerceIn(0f, 1f))
                if (elapsedMs >= sweep + ONCE_HOLD_MS) return
            }
        }
        PreviewPlay.Loop -> {
            val cycleMs = LEAD_MS + sweep + HOLD_MS
            val start = withFrameNanos { it }
            while (true) {
                val elapsedMs = ((withFrameNanos { it } - start) / 1_000_000L) % cycleMs
                seek(((elapsedMs - LEAD_MS).toFloat() / sweep).coerceIn(0f, 1f))
            }
        }
    }
}

private const val LEAD_MS = 250L
private const val HOLD_MS = 700L
private const val ONCE_HOLD_MS = 350L
private const val MIN_SWEEP_MS = 300L
private const val MAX_SWEEP_MS = 4000L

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
 * be measured the range lasts [sweepMs]. Time runs on a [PlayClock], so a slow frame never skips
 * part of the motion. Returns at once for a missing step, and after one sweep
 * for [PreviewPlay.Once]; a loop runs until cancelled.
 *
 * With [onPrimed], a playing preview first draws one frame half-way through the range, which the
 * caller keeps hidden: the first time a transition moves, the slides it brings in are composed
 * and laid out, and that can take several frames' time. Paid here, it delays the start a little
 * instead of stalling the motion. [onPrimed] is called when the preview is back at its start and
 * ready to show.
 */
internal suspend fun playRange(
    animatic: Animatic,
    from: PreviewPoint,
    to: PreviewPoint,
    sweepMs: Int,
    play: PreviewPlay,
    onPrimed: (() -> Unit)? = null,
) {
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

    if (onPrimed != null && play !is PreviewPlay.Still) {
        seek(PRIME_FRACTION)
        withFrameNanos { } // The frame that draws the primed state starts.
        withFrameNanos { } // It has been drawn.
        seek(0f)
        onPrimed()
    }

    when (play) {
        is PreviewPlay.Still -> seek(play.fraction)
        PreviewPlay.Once -> {
            seek(0f)
            val clock = PlayClock()
            while (true) {
                val elapsedMs = clock.tick()
                seek((elapsedMs.toFloat() / sweep).coerceIn(0f, 1f))
                if (elapsedMs >= sweep + ONCE_HOLD_MS) return
            }
        }
        PreviewPlay.Loop -> {
            seek(0f)
            val cycleMs = LEAD_MS + sweep + HOLD_MS
            val clock = PlayClock()
            while (true) {
                val elapsedMs = clock.tick() % cycleMs
                seek(((elapsedMs - LEAD_MS).toFloat() / sweep).coerceIn(0f, 1f))
            }
        }
    }
}

/**
 * The time a preview has played, from its first frame. It moves on by the time between frames,
 * but by at most [MAX_FRAME_STEP_NANOS] per frame: after a slow frame (the first frames of a new
 * preview, or the app busy elsewhere) the motion goes on from where it was, instead of skipping
 * the part the slow frame missed.
 */
private class PlayClock {
    private var lastFrameNanos = -1L
    private var playedNanos = 0L

    /** Waits for the next frame and returns the milliseconds played up to it. */
    suspend fun tick(): Long = withFrameNanos { now ->
        if (lastFrameNanos >= 0) playedNanos += (now - lastFrameNanos).coerceIn(0L, MAX_FRAME_STEP_NANOS)
        lastFrameNanos = now
        playedNanos / 1_000_000L
    }
}

/** Two frames at 60 Hz. */
private const val MAX_FRAME_STEP_NANOS = 33_400_000L
private const val PRIME_FRACTION = 0.5f
private const val LEAD_MS = 250L
private const val HOLD_MS = 700L
private const val ONCE_HOLD_MS = 350L
private const val MIN_SWEEP_MS = 300L
private const val MAX_SWEEP_MS = 4000L

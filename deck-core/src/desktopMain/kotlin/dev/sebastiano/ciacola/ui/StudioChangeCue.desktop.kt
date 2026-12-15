package dev.sebastiano.ciacola.ui

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.graphics.Color
import org.jetbrains.jewel.foundation.theme.JewelTheme

/**
 * A short, soft highlight on the part of Studio that a change moved, when the user did not change
 * that part directly (#514). Studio uses it for the inspector tab that a timeline click opens and
 * for the build steps that Add Build Step, Undo or Redo re-plan.
 *
 * The cue only draws: it takes no layout space, never moves anything and never takes input. It
 * fades in with [StudioMotionValues.quick], stays for [StudioMotionValues.changeCueHoldMs], and fades
 * out with [StudioMotionValues.quick]. With Reduce motion on, `quick` is `snap()`, so the cue shows
 * still for the hold time and then goes, with no fade.
 *
 * [show] starts the cue on [target]. A new [show] while a cue runs restarts it on the new target.
 * A [StudioChangeCueDriver] in the composition runs it, and the surface reads [alpha] in its draw
 * phase only, so a running cue redraws without recomposing.
 */
@Stable
class StudioChangeCue<T : Any> {
    /** What the latest cue highlights, or `null` before the first one. It stays after the cue ends. */
    var target: T? by mutableStateOf(null)
        private set

    /** Number of cues started so far. Each increment restarts the cue. */
    var requestCount: Int by mutableIntStateOf(0)
        private set

    /** Strength of the running cue in `0..1`. It is 0 when no cue runs. */
    var alpha: Float by mutableFloatStateOf(0f)
        internal set

    /** The last request a driver ran: a driver that leaves and joins the composition does not replay it. */
    private var startedRequest = 0

    /** Starts a cue on [target]. */
    fun show(target: T) {
        this.target = target
        requestCount++
    }

    /** Returns `true` once for each new [request], and `false` for one that already ran. */
    internal fun claim(request: Int): Boolean {
        if (request <= startedRequest) return false
        startedRequest = request
        return true
    }

    companion object {
        /** How strong the accent fill is at full cue strength: soft, so the content under it stays legible. */
        const val FILL_ALPHA: Float = 0.24f

        /** The cue's strength [elapsedMs] after it started, with the window's [motion] values. */
        fun alphaAt(elapsedMs: Long, motion: StudioMotionValues): Float {
            val fadeIn = fade(motion.quick, from = 0f, to = 1f)
            val inMs = fadeIn.durationMs()
            if (elapsedMs < inMs) return fadeIn.valueAt(elapsedMs)
            val holdEndMs = inMs + motion.changeCueHoldMs
            if (elapsedMs < holdEndMs) return 1f
            val fadeOut = fade(motion.quick, from = 1f, to = 0f)
            val outMs = fadeOut.durationMs()
            return if (elapsedMs < holdEndMs + outMs) fadeOut.valueAt(elapsedMs - holdEndMs) else 0f
        }

        /** How long a whole cue lasts with [motion]: fade in, hold and fade out. */
        fun durationMs(motion: StudioMotionValues): Long =
            fade(motion.quick, 0f, 1f).durationMs() + motion.changeCueHoldMs + fade(motion.quick, 1f, 0f).durationMs()

        private fun fade(spec: FiniteAnimationSpec<Float>, from: Float, to: Float) =
            TargetBasedAnimation(spec, Float.VectorConverter, initialValue = from, targetValue = to)

        private fun TargetBasedAnimation<Float, *>.durationMs(): Long = durationNanos / 1_000_000L

        private fun TargetBasedAnimation<Float, *>.valueAt(ms: Long): Float =
            getValueFromNanos(ms * 1_000_000L).coerceIn(0f, 1f)
    }
}

/**
 * Runs [cue] each time [StudioChangeCue.show] is called, with the window's [LocalStudioMotion]
 * values. Mount it once, next to the surface that draws the cue.
 */
@Composable
fun <T : Any> StudioChangeCueDriver(cue: StudioChangeCue<T>) {
    val motion = LocalStudioMotion.current
    val request = cue.requestCount
    LaunchedEffect(cue, request) {
        if (request == 0 || !cue.claim(request)) return@LaunchedEffect
        try {
            val start = withFrameMillis { it }
            val total = StudioChangeCue.durationMs(motion)
            while (true) {
                val elapsed = withFrameMillis { it } - start
                cue.alpha = StudioChangeCue.alphaAt(elapsed, motion)
                if (elapsed >= total) break
            }
        } finally {
            cue.alpha = 0f
        }
    }
    DisposableEffect(cue) { onDispose { cue.alpha = 0f } }
}

/** The accent colour of a change cue: the Jewel focus outline, the same accent as the reload border. */
@Composable
fun studioChangeCueAccent(): Color = JewelTheme.globalColors.outlines.focused

package dev.sebastiano.ciacola.timeline

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import dev.sebastiano.ciacola.ui.LocalStudioMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** One zoom and horizontal scroll of a timeline surface. */
internal data class TimelineViewportFrame(val dpPerMs: Float, val scrollDp: Float)

/**
 * Drives the moves that Studio starts on one timeline surface ([TimelineViewportState.animated]).
 * It animates with [spec], which is `StudioMotion.Layout` from `LocalStudioMotion`. With Reduce
 * motion on, [animates] is false and every move applies at once.
 */
internal class TimelineViewportMotion(
    private val viewport: TimelineViewportState,
    private val scope: CoroutineScope,
    private val spec: FiniteAnimationSpec<Float>,
    val animates: Boolean,
) {
    private var job: Job? = null
    private var movingSurface: TimelineSurface? = null

    /** Where the running move ends, or null when nothing moves. */
    var target: TimelineViewportFrame? = null
        private set

    val isRunning: Boolean get() = job?.isActive == true

    fun start(surface: TimelineSurface, from: TimelineViewportFrame, to: TimelineViewportFrame) {
        stop()
        target = to
        movingSurface = surface
        val widthDp = viewport.viewportWidthDp(surface)
        val move = scope.launch(start = CoroutineStart.LAZY) {
            try {
                Animatable(0f).animateTo(1f, spec) {
                    val frame = interpolateTimelineFrame(from, to, widthDp, value)
                    viewport.applyFrame(surface, frame.dpPerMs, frame.scrollDp)
                }
                viewport.applyFrame(surface, to.dpPerMs, to.scrollDp)
            } finally {
                if (job === coroutineContext[Job]) {
                    job = null
                    target = null
                }
            }
        }
        job = move
        move.start()
    }

    /** Stops the move where it is drawn now. */
    fun stop() {
        val running = job
        job = null
        target = null
        running?.cancel()
    }

    /** Stops the move at its end, for a surface that leaves the composition mid-move. */
    fun finishNow() {
        val end = target
        val surface = movingSurface
        stop()
        if (end != null && surface != null) viewport.applyFrame(surface, end.dpPerMs, end.scrollDp)
    }
}

/**
 * The frame [fraction] of the way from [from] to [to]. It moves the visible time window's two edges
 * in a straight line, so a zoom keeps its anchor time still and a scroll moves at one speed. With no
 * known width it moves zoom and scroll in a straight line.
 */
internal fun interpolateTimelineFrame(
    from: TimelineViewportFrame,
    to: TimelineViewportFrame,
    widthDp: Float,
    fraction: Float,
): TimelineViewportFrame {
    if (fraction >= 1f) return to
    if (widthDp <= 0f || from.dpPerMs <= 0f || to.dpPerMs <= 0f) {
        return TimelineViewportFrame(
            dpPerMs = from.dpPerMs + (to.dpPerMs - from.dpPerMs) * fraction,
            scrollDp = from.scrollDp + (to.scrollDp - from.scrollDp) * fraction,
        )
    }
    val fromStart = (from.scrollDp - TIMELINE_LEFT_PAD_DP) / from.dpPerMs
    val fromEnd = fromStart + widthDp / from.dpPerMs
    val toStart = (to.scrollDp - TIMELINE_LEFT_PAD_DP) / to.dpPerMs
    val toEnd = toStart + widthDp / to.dpPerMs
    val start = fromStart + (toStart - fromStart) * fraction
    val end = fromEnd + (toEnd - fromEnd) * fraction
    val dpPerMs = widthDp / (end - start).coerceAtLeast(1e-3f)
    return TimelineViewportFrame(dpPerMs = dpPerMs, scrollDp = TIMELINE_LEFT_PAD_DP + start * dpPerMs)
}

/**
 * Lets Studio-started moves on [surface] animate with `StudioMotion.Layout`, or snap with Reduce
 * motion on. Every composable that measures a timeline surface calls it once.
 */
@Composable
internal fun TimelineViewportMotionEffect(viewport: TimelineViewportState, surface: TimelineSurface) {
    val motion = LocalStudioMotion.current
    val scope = rememberCoroutineScope()
    DisposableEffect(viewport, surface, scope, motion) {
        val driver = TimelineViewportMotion(viewport, scope, motion.layout, animates = !motion.isReduced)
        viewport.attachMotion(surface, driver)
        onDispose { viewport.detachMotion(surface, driver) }
    }
}

package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.LocalStudioMotion
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.theme.JewelTheme

/**
 * State of the passive cue Studio shows after a clean external reload: one quick, low-contrast
 * sweep of light along a thin border just inside the window. It replaces the old reload banner.
 *
 * [observe] turns the sync engine's reload count into sweeps. The first count it sees is only a
 * baseline, so opening a deck or returning from presenting never flashes. Several reloads that
 * arrive together, or while a sweep runs, restart the one sweep instead of stacking new ones.
 */
@Stable
class ExternalReloadShimmerState {
    private var lastSeenCount: Long? = null

    /** Number of sweeps started so far. Each increment restarts the sweep from the beginning. */
    var sweepCount: Int by mutableIntStateOf(0)
        private set

    /** Progress of the running sweep in `0..1`, or [IDLE] when nothing is drawn. */
    var progress: Float by mutableFloatStateOf(IDLE)
        internal set

    val isSweeping: Boolean
        get() = progress != IDLE

    /** Records the latest reload [count]; starts a sweep when it grew since the last call. */
    fun observe(count: Long) {
        val previous = lastSeenCount
        lastSeenCount = count
        if (previous != null && count > previous) sweepCount++
    }

    /** The last sweep the driver started. It survives the driver leaving composition. */
    private var startedSweep: Int = 0

    /** Returns `true` once for each new [sweep], and `false` for a sweep that already ran. */
    internal fun claimSweep(sweep: Int): Boolean {
        if (sweep <= startedSweep) return false
        startedSweep = sweep
        return true
    }

    /** Forgets the baseline, so the next [observe] call does not start a sweep. */
    fun forgetBaseline() {
        lastSeenCount = null
        progress = IDLE
    }

    companion object {
        const val IDLE: Float = -1f
        const val SWEEP_MILLIS: Int = 650
    }
}

/**
 * Watches [reloadCount] and runs the sweep animation. Mount it only while Studio is not presenting,
 * so presenting reads no reload state and runs no animation.
 */
@Composable
fun ExternalReloadShimmerDriver(reloadCount: () -> Long, state: ExternalReloadShimmerState) {
    val count = reloadCount()
    LaunchedEffect(state, count) { state.observe(count) }
    DisposableEffect(state) { onDispose { state.forgetBaseline() } }
    val sweep = state.sweepCount
    val reducedMotion = LocalStudioMotion.current.isReduced
    LaunchedEffect(state, sweep) {
        // Remounting the driver (for example, after presenting) must not replay a sweep it already ran.
        if (!state.claimSweep(sweep)) return@LaunchedEffect
        try {
            if (reducedMotion) {
                // Reduce motion: the border shows still, with its light at the middle, for as long as a sweep.
                state.progress = REDUCED_MOTION_PROGRESS
                delay(ExternalReloadShimmerState.SWEEP_MILLIS.toLong())
            } else {
                // No StudioMotion value fits a light that travels around the window: it keeps its own duration.
                animate(0f, 1f, animationSpec = tween(ExternalReloadShimmerState.SWEEP_MILLIS, easing = LinearEasing)) { value, _ ->
                    state.progress = value
                }
            }
        } finally {
            state.progress = ExternalReloadShimmerState.IDLE
        }
    }
}

/** Where the still border's light sits with Reduce motion on: the middle, at full strength. */
private const val REDUCED_MOTION_PROGRESS = 0.5f

/**
 * Draws the reload sweep over the content as a thin border just inside the bounds. It only draws,
 * so it takes no layout space and never receives input. Pass the Jewel focus outline as [accent]
 * (see [rememberExternalReloadShimmerAccent]).
 */
fun Modifier.externalReloadShimmer(state: ExternalReloadShimmerState, accent: Color): Modifier =
    drawWithContent {
        drawContent()
        val t = state.progress
        if (t == ExternalReloadShimmerState.IDLE) return@drawWithContent
        val strokePx = SHIMMER_STROKE.toPx()
        val inset = strokePx / 2f
        // Fade in and out over the sweep, so the border never pops on or off.
        val envelope = sin(PI * t).toFloat().coerceIn(0f, 1f)
        val base = accent.copy(alpha = BASE_ALPHA * envelope)
        val glint = accent.copy(alpha = GLINT_ALPHA * envelope)
        // The bright band travels along the diagonal, from top left to bottom right. The gradient
        // line runs past both corners by the band width, so the band enters and leaves off-window.
        val overshoot = GLINT_HALF_WIDTH / (1f - 2f * GLINT_HALF_WIDTH)
        val brush = Brush.linearGradient(
            0f to base,
            (t - GLINT_HALF_WIDTH).coerceAtLeast(0f) to base,
            t to glint,
            (t + GLINT_HALF_WIDTH).coerceAtMost(1f) to base,
            1f to base,
            start = Offset(-overshoot * size.width, -overshoot * size.height),
            end = Offset((1f + overshoot) * size.width, (1f + overshoot) * size.height),
        )
        drawRect(
            brush = brush,
            topLeft = Offset(inset, inset),
            size = Size(size.width - strokePx, size.height - strokePx),
            style = Stroke(width = strokePx),
        )
    }

/** The current Jewel theme's focus outline colour, used for the reload sweep in light and dark themes. */
@Composable
fun rememberExternalReloadShimmerAccent(): Color = JewelTheme.globalColors.outlines.focused

private val SHIMMER_STROKE = 2.dp
private const val BASE_ALPHA = 0.22f
private const val GLINT_ALPHA = 0.75f
private const val GLINT_HALF_WIDTH = 0.18f

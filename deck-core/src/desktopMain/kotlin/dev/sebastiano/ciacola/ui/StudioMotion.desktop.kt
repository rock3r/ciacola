package dev.sebastiano.ciacola.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalWindowInfo
import dev.sebastiano.ciacola.theme.SystemReducedMotionDetector
import dev.sebastiano.ciacola.theme.rememberSystemReducedMotion

/**
 * The motion values Studio chrome may use (#507). Slide content has its own motion in the deck theme.
 *
 * Call sites read them from [LocalStudioMotion], never from this object, so Reduce motion reaches
 * every one of them: each window root provides [StudioMotion.Reduced] when it is on.
 *
 * | Value | Spec | Use |
 * |---|---|---|
 * | [Instant] | `snap()` | Selection, tabs, panels, menus, tooltips, popups and the theme switch |
 * | [Quick] | 125 ms linear | Opacity only: the Present reveal bar, a soft hover |
 * | [Layout] | 200 ms, fast out, slow in | Timeline and list scrolls that Studio starts, not the user |
 * | [Affordance] | spring 0.56, 420 | A small control that grows under the pointer. Never a panel |
 * | [HoverIntentMs] | 150 ms | How long the pointer rests before a hover starts a stage preview |
 * | [ChangeCueHoldMs] | 600 ms | How long a change cue stays at full strength (see [StudioChangeCue]) |
 */
object StudioMotion {
    val Instant: FiniteAnimationSpec<Float> = snap()
    val Quick: FiniteAnimationSpec<Float> = tween(durationMillis = 125, easing = LinearEasing)
    val Layout: FiniteAnimationSpec<Float> = tween(durationMillis = 200, easing = FastOutSlowInEasing)
    val Affordance: FiniteAnimationSpec<Float> = spring(dampingRatio = 0.56f, stiffness = 420f)

    /** A delay, not a motion: it stays the same with Reduce motion on. */
    const val HoverIntentMs: Long = 150L

    /**
     * How long a change cue stays at full strength between its [Quick] fade in and fade out. A
     * duration, not a motion: with Reduce motion on, the cue shows still for this long.
     */
    const val ChangeCueHoldMs: Long = 600L

    /** Motion as designed. */
    val Full: StudioMotionValues = StudioMotionValues(
        instant = Instant,
        quick = Quick,
        layout = Layout,
        affordance = Affordance,
        hoverIntentMs = HoverIntentMs,
        changeCueHoldMs = ChangeCueHoldMs,
        isReduced = false,
    )

    /** Reduce motion is on: every value is [Instant]. */
    val Reduced: StudioMotionValues = StudioMotionValues(
        instant = Instant,
        quick = Instant,
        layout = Instant,
        affordance = Instant,
        hoverIntentMs = HoverIntentMs,
        changeCueHoldMs = ChangeCueHoldMs,
        isReduced = true,
    )

    fun values(reducedMotion: Boolean): StudioMotionValues = if (reducedMotion) Reduced else Full
}

/** One set of [StudioMotion] values, as a window provides them. See [StudioMotion] for when to use each. */
@Immutable
class StudioMotionValues internal constructor(
    val instant: FiniteAnimationSpec<Float>,
    val quick: FiniteAnimationSpec<Float>,
    val layout: FiniteAnimationSpec<Float>,
    val affordance: FiniteAnimationSpec<Float>,
    val hoverIntentMs: Long,
    val changeCueHoldMs: Long,
    /** Whether Reduce motion is on. For motion that is not a spec, like the reload border sweep. */
    val isReduced: Boolean,
) {
    /** Every spec, for tests that check them all. */
    val specs: List<FiniteAnimationSpec<Float>>
        get() = listOf(instant, quick, layout, affordance)
}

/** The motion values of the current Studio window. [ProvideStudioMotion] sets it at each window root. */
val LocalStudioMotion: ProvidableCompositionLocal<StudioMotionValues> = staticCompositionLocalOf { StudioMotion.Full }

/**
 * Whether Studio runs with reduced motion: the macOS setting, or the app's own Reduce Motion choice.
 * The application root provides it; with no value, windows follow the macOS setting.
 */
val LocalStudioReducedMotion: ProvidableCompositionLocal<Boolean?> = compositionLocalOf { null }

/**
 * Provides [LocalStudioMotion] for one window, from [LocalStudioReducedMotion] or the macOS
 * setting. Each Studio window root calls it, so no call site checks Reduce motion itself.
 *
 * It also reads the macOS setting again each time the window gains focus: the JVM gets no
 * notification when the setting changes.
 */
@Composable
fun ProvideStudioMotion(content: @Composable () -> Unit) {
    val system = rememberSystemReducedMotion()
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) {
        if (focused) SystemReducedMotionDetector.refresh()
    }
    val reduced = LocalStudioReducedMotion.current ?: system
    CompositionLocalProvider(LocalStudioMotion provides StudioMotion.values(reduced), content = content)
}

/**
 * Scrolls item [index] to the top of the list with [StudioMotionValues.layout], for scrolls that
 * Studio starts. With Reduce motion on it jumps. An item that is not laid out yet is reached by an
 * estimate from the visible items' size, then placed exactly.
 */
suspend fun LazyListState.studioScrollToItem(index: Int, motion: StudioMotionValues) {
    if (motion.isReduced) {
        scrollToItem(index)
        return
    }
    val info = layoutInfo
    val visible = info.visibleItemsInfo
    val target = visible.firstOrNull { it.index == index }
    if (target != null) {
        animateScrollBy(target.offset.toFloat(), motion.layout)
        return
    }
    val first = visible.firstOrNull()
    if (first != null) {
        val average = visible.sumOf { it.size }.toFloat() / visible.size + info.mainAxisItemSpacing
        animateScrollBy((index - first.index) * average + first.offset, motion.layout)
    }
    scrollToItem(index)
}

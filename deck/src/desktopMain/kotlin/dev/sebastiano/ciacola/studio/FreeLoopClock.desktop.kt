package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.window.MenuScope
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.easel.EaselWindow

/**
 * The free-running ambient loop clock, ticked by [FreeLoopClockTicker] in the composition that
 * calls it. Use it only inside a window: see [rememberFreeLoopClockWindow].
 */
@Composable
internal fun rememberFreeLoopClockMillis(
    deckKey: String,
    animate: Boolean,
): LongState {
    val clock = rememberFreeLoopClock(deckKey)
    FreeLoopClockTicker(clock, animate)
    return clock.millis
}

/** The ambient loop clock, reset for each deck. Each window that shows loops ticks it. */
@Composable
internal fun rememberFreeLoopClock(deckKey: String): FreeLoopClock = remember(deckKey) { FreeLoopClock() }

/**
 * The ambient loop clock's elapsed milliseconds, shared by every window that shows ambient loops.
 *
 * Several windows can tick it at the same time, each from its own frame clock. The Story window
 * and the Presenter window both do. The clock counts each stretch of frame time only once, so two
 * windows that draw at the same moment do not make loops run twice as fast. When one window stops
 * drawing (for example, when it is minimised), the clock keeps advancing while any other window
 * still ticks it.
 */
@Stable
internal class FreeLoopClock {
    private val millisState = mutableLongStateOf(0L)

    /** Elapsed milliseconds. Loop renderers read this. */
    val millis: LongState get() = millisState

    private var elapsedNanos = 0L
    private var latestFrameNanos = Long.MIN_VALUE

    /**
     * Records one frame of one ticker. [previousFrameNanos] is that ticker's own previous frame
     * time, or a negative value on its first frame. A first frame adds nothing, so a ticker that
     * starts or resumes never makes the loops jump.
     */
    fun onFrame(previousFrameNanos: Long, frameNanos: Long) {
        if (previousFrameNanos >= 0L) {
            // Another ticker already counted the time up to latestFrameNanos. Frame times share
            // one base (System.nanoTime). If a ticker is ever more than a second behind, count
            // from its own previous frame instead, so the clock can never stall.
            val counted = latestFrameNanos
            val from = if (counted > frameNanos + MAX_SKEW_NANOS) {
                previousFrameNanos
            } else {
                maxOf(previousFrameNanos, counted)
            }
            if (frameNanos > from) {
                elapsedNanos += frameNanos - from
                millisState.longValue = elapsedNanos / NANOS_PER_MILLI
            }
        }
        if (frameNanos > latestFrameNanos) latestFrameNanos = frameNanos
    }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
        const val MAX_SKEW_NANOS = 1_000_000_000L
    }
}

/**
 * Advances [clock] on every frame of the calling window while [animate] is `true`.
 *
 * It must run in a window's composition, whose frame clock waits for the display. The application's
 * own composition (outside every window) has a frame clock that only yields to the event queue, so a
 * `withFrameNanos` loop there resumes as soon as the event thread is free: it measured about 930,000
 * ticks per second, kept the event thread about 85% busy, and slowed down the macOS menu bar.
 */
@Composable
internal fun FreeLoopClockTicker(clock: FreeLoopClock, animate: Boolean) {
    LaunchedEffect(clock, animate) {
        if (!animate) return@LaunchedEffect
        var prevNanos = -1L
        while (true) {
            withFrameNanos { nanos ->
                clock.onFrame(prevNanos, nanos)
                prevNanos = nanos
            }
        }
    }
}

/** Wraps a window's content so that the window ticks [clock] while [animate] is `true`. */
internal class FreeLoopClockDecorator(
    clock: FreeLoopClock? = null,
    animate: Boolean = false,
) : ContentDecorator {
    // Snapshot state, so the decorator follows a change that [rememberFreeLoopClockDecorator] and
    // [rememberFreeLoopClockWindow] make once the frame is applied (#228). They compare by identity.
    var clock: FreeLoopClock? by mutableStateOf(clock, referentialEqualityPolicy())
    var animate: Boolean by mutableStateOf(animate, referentialEqualityPolicy())

    @Composable
    override fun decorate(content: @Composable () -> Unit) {
        clock?.let { FreeLoopClockTicker(it, animate) }
        content()
    }
}

/**
 * A window with no menu and no content of its own. Its decorator ticks the ambient loop clock
 * inside the Story window, once per displayed frame.
 */
internal class FreeLoopClockWindow(clock: FreeLoopClock? = null, animate: Boolean = false) : EaselWindow {
    override val name: String = "FreeLoopClock"
    override var visible: Boolean = false

    val ticker = FreeLoopClockDecorator(clock, animate)

    override val decorator: ContentDecorator = ticker

    @Composable
    override fun MenuScope.Menu() = Unit

    @Composable
    override fun Content() = Unit
}

/**
 * A [FreeLoopClockWindow] that ticks [clock] while [animate] is `true`.
 *
 * The window takes the arguments of its first composition in its constructor. Later arguments reach
 * it once the frame is applied, never while composing (#228).
 */
@Composable
internal fun rememberFreeLoopClockWindow(clock: FreeLoopClock, animate: Boolean): FreeLoopClockWindow {
    val window = remember { FreeLoopClockWindow(clock, animate) }
    SideEffect { window.ticker.applyArguments(clock, animate) }
    return window
}

/**
 * A [FreeLoopClockDecorator] for another window that shows ambient loops, such as the Presenter.
 *
 * The decorator takes the arguments of its first composition in its constructor. Later arguments
 * reach it once the frame is applied, never while composing (#228).
 */
@Composable
internal fun rememberFreeLoopClockDecorator(clock: FreeLoopClock, animate: Boolean): FreeLoopClockDecorator {
    val decorator = remember { FreeLoopClockDecorator(clock, animate) }
    SideEffect { decorator.applyArguments(clock, animate) }
    return decorator
}

/** Copies the arguments of a `rememberX` call to the fields. The snapshot policy skips unchanged values. */
private fun FreeLoopClockDecorator.applyArguments(clock: FreeLoopClock, animate: Boolean) {
    this.clock = clock
    this.animate = animate
}

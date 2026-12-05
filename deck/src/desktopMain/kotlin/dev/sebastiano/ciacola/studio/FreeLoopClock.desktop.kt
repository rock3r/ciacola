package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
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
    val freeClockMs = rememberFreeLoopClockState(deckKey)
    FreeLoopClockTicker(freeClockMs, animate)
    return freeClockMs
}

/** The ambient loop clock's milliseconds, reset for each deck. [FreeLoopClockTicker] advances it. */
@Composable
internal fun rememberFreeLoopClockState(deckKey: String): MutableLongState = remember(deckKey) { mutableLongStateOf(0L) }

/**
 * Advances [clock] by the time between frames while [animate] is `true`.
 *
 * It must run in a window's composition, whose frame clock waits for the display. The application's
 * own composition (outside every window) has a frame clock that only yields to the event queue, so a
 * `withFrameNanos` loop there resumes as soon as the event thread is free: it measured about 930,000
 * ticks per second, kept the event thread about 85% busy, and slowed down the macOS menu bar.
 */
@Composable
internal fun FreeLoopClockTicker(clock: MutableLongState, animate: Boolean) {
    LaunchedEffect(clock, animate) {
        if (!animate) return@LaunchedEffect
        var prevNanos = -1L
        while (true) {
            withFrameNanos { nanos ->
                if (prevNanos >= 0L) {
                    clock.longValue += ((nanos - prevNanos) / 1_000_000L).coerceAtLeast(0L)
                }
                prevNanos = nanos
            }
        }
    }
}

/**
 * A window with no menu and no content of its own. Its decorator runs [FreeLoopClockTicker] inside
 * the Story window, so the ambient loop clock advances once per displayed frame.
 */
internal class FreeLoopClockWindow : EaselWindow {
    override val name: String = "FreeLoopClock"
    override var visible: Boolean = false

    var clock: MutableLongState? by mutableStateOf(null)
    var animate: Boolean by mutableStateOf(false)

    override val decorator: ContentDecorator = ContentDecorator { content ->
        clock?.let { FreeLoopClockTicker(it, animate) }
        content()
    }

    @Composable
    override fun MenuScope.Menu() = Unit

    @Composable
    override fun Content() = Unit
}

/** A [FreeLoopClockWindow] that ticks [clock] while [animate] is `true`. */
@Composable
internal fun rememberFreeLoopClockWindow(clock: MutableLongState, animate: Boolean): EaselWindow =
    remember { FreeLoopClockWindow() }.also {
        it.clock = clock
        it.animate = animate
    }

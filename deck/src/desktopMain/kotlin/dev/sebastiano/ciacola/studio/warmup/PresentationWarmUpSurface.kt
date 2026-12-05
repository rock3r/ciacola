package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.awt.Frame
import java.awt.Window
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent

/** A gap between frames longer than this counts as slow: the window gets frames only now and then. */
internal const val WARM_UP_SLOW_FRAME_MS = 200L

/** No frame for this long while one is due means the window gets no frames at all. */
internal const val WARM_UP_NO_FRAME_MS = 1_000L

/**
 * Tells whether the window that draws the warm-up still gets frames, and how long it did not.
 *
 * On macOS, a window that is minimised, fully covered, or on another Space gets few frames or none:
 * the renderer waits up to about 300 ms after each frame while the window is occluded, and a
 * minimised window draws nothing. The warm-up must not draw then, and the time must not count as
 * work, or the estimate grows while nothing is done.
 *
 * Two signals set [hidden]:
 * - The window reports it is minimised or not showing ([setWindowHidden]). This is immediate.
 * - The frames slow down or stop ([onFrame], [check]). This covers occlusion and other Spaces, which
 *   AWT does not report. [slowFramesToPause] slow gaps in a row, or no frame for [noFrameNanos]
 *   while one is due, pause the work. [fastFramesToResume] fast gaps in a row resume it.
 *
 * [pausedNanos] adds up the hidden time. A frame-gap pause counts from the last frame before the
 * gaps, so the time spent waiting for the slow frames is left out too.
 *
 * Call everything on the UI thread. Pure apart from the [onHiddenChanged] callback, so it can be
 * tested with a fake clock.
 */
@Stable
class WarmUpSurfaceWatch(
    private val slowFrameNanos: Long = WARM_UP_SLOW_FRAME_MS * 1_000_000L,
    private val noFrameNanos: Long = WARM_UP_NO_FRAME_MS * 1_000_000L,
    private val slowFramesToPause: Int = 2,
    private val fastFramesToResume: Int = 3,
    private val onHiddenChanged: (Boolean) -> Unit = {},
) {
    /** `true` while the window is minimised or not showing. */
    var windowHidden: Boolean by mutableStateOf(false)
        private set

    /** `true` while the frames are too slow or missing. */
    var stalled: Boolean by mutableStateOf(false)
        private set

    /** `true` while the warm-up must not draw. */
    val hidden: Boolean get() = windowHidden || stalled

    private var expectingFrames = false
    private var lastFrameNanos = NONE
    private var slowStreak = 0
    private var slowSinceNanos = NONE
    private var fastStreak = 0
    private var fastSinceNanos = NONE
    private var pausedTotalNanos = 0L
    private var hiddenSinceNanos = NONE
    private var shownAgainNanos = NONE

    /** The warm-up starts to wait for frames at [nowNanos]. */
    fun beginFrames(nowNanos: Long) {
        expectingFrames = true
        lastFrameNanos = nowNanos
        slowStreak = 0
    }

    /** The warm-up stopped drawing for another reason (a hold): gaps from now on mean nothing. */
    fun endFrames() {
        expectingFrames = false
    }

    /** A frame was delivered at [nowNanos]. */
    fun onFrame(nowNanos: Long) {
        val last = lastFrameNanos
        lastFrameNanos = nowNanos
        if (last == NONE) return
        val gap = nowNanos - last
        if (gap > slowFrameNanos) {
            fastStreak = 0
            if (slowStreak == 0) slowSinceNanos = last
            slowStreak++
            if (!stalled && slowStreak >= slowFramesToPause) setStalled(true, slowSinceNanos)
        } else {
            slowStreak = 0
            if (stalled) {
                if (fastStreak == 0) fastSinceNanos = last
                fastStreak++
                if (fastStreak >= fastFramesToResume) setStalled(false, fastSinceNanos)
            }
        }
    }

    /** Called now and then while the warm-up waits for a frame: notices frames that stopped. */
    fun check(nowNanos: Long) {
        val last = lastFrameNanos
        if (!expectingFrames || stalled || last == NONE) return
        if (nowNanos - last > noFrameNanos) setStalled(true, last)
    }

    /** The window was minimised or hidden ([hidden] `true`), or shown again, at [nowNanos]. */
    fun setWindowHidden(hidden: Boolean, nowNanos: Long) {
        if (windowHidden == hidden) return
        val wasHidden = this.hidden
        windowHidden = hidden
        // A window that comes back must show it gets frames again before the work resumes.
        if (!hidden && expectingFrames) {
            stalled = true
            fastStreak = 0
            lastFrameNanos = NONE
        }
        update(wasHidden, nowNanos)
    }

    /** All the time [hidden] was `true` up to [nowNanos]. */
    fun pausedNanos(nowNanos: Long): Long =
        pausedTotalNanos + if (hiddenSinceNanos == NONE) 0L else (nowNanos - hiddenSinceNanos).coerceAtLeast(0L)

    /**
     * Time from [startNanos] to [nowNanos] that was not hidden, given [pausedAtStart], the
     * [pausedNanos] read at [startNanos].
     */
    fun activeNanos(startNanos: Long, pausedAtStart: Long, nowNanos: Long): Long =
        ((nowNanos - startNanos) - (pausedNanos(nowNanos) - pausedAtStart)).coerceIn(0L, (nowNanos - startNanos).coerceAtLeast(0L))

    private fun setStalled(value: Boolean, atNanos: Long) {
        val wasHidden = hidden
        stalled = value
        if (value) {
            fastStreak = 0
        } else {
            slowStreak = 0
        }
        update(wasHidden, atNanos)
    }

    private fun update(wasHidden: Boolean, atNanos: Long) {
        val isHidden = hidden
        if (isHidden == wasHidden) return
        if (isHidden) {
            // Never count the same time twice: a backdated pause starts after the last resume.
            hiddenSinceNanos = if (shownAgainNanos == NONE) atNanos else maxOf(atNanos, shownAgainNanos)
        } else {
            val since = hiddenSinceNanos
            if (since != NONE) pausedTotalNanos += (atNanos - since).coerceAtLeast(0L)
            hiddenSinceNanos = NONE
            shownAgainNanos = atNanos
        }
        onHiddenChanged(isHidden)
    }

    private companion object {
        const val NONE = Long.MIN_VALUE
    }
}

/**
 * Feeds [watch] from AWT: minimised, restored, shown and hidden. Returns a function that removes the
 * listeners.
 */
internal fun Window.watchWarmUpSurface(watch: WarmUpSurfaceWatch): () -> Unit {
    fun sync() {
        val minimised = this is Frame && (extendedState and Frame.ICONIFIED) != 0
        watch.setWindowHidden(minimised || !isShowing, System.nanoTime())
    }
    val windowListener = object : WindowAdapter() {
        override fun windowIconified(e: WindowEvent) = sync()

        override fun windowDeiconified(e: WindowEvent) = sync()

        override fun windowStateChanged(e: WindowEvent) = sync()
    }
    val hierarchyListener = HierarchyListener { e ->
        if (e.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) sync()
    }
    addWindowListener(windowListener)
    addWindowStateListener(windowListener)
    addHierarchyListener(hierarchyListener)
    sync()
    return {
        removeWindowListener(windowListener)
        removeWindowStateListener(windowListener)
        removeHierarchyListener(hierarchyListener)
    }
}

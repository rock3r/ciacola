package dev.sebastiano.ciacola.presenter

import androidx.compose.ui.window.WindowPlacement
import java.awt.Dimension
import java.awt.GraphicsDevice
import java.awt.Rectangle

/** A window whose full screen changes can take time, as macOS animates them. */
internal class FakeWindowTarget(
    override val title: String,
    initialBounds: Rectangle,
    initialPlacement: WindowPlacement = WindowPlacement.Floating,
    override val minimumSize: Dimension? = Dimension(640, 420),
) : DisplayWindowTarget {
    override val key: Any = this
    override var isShowing: Boolean = true
    override var isDisplayable: Boolean = true
    override val screenDevice: GraphicsDevice? = null

    private var _placement: WindowPlacement = initialPlacement
    private var _bounds: Rectangle = Rectangle(initialBounds)

    /** Optional macOS-style fullscreen exit latency in ms after [placement] switches to Floating. */
    var simulatedFullscreenExitDurationMs: Long = 0L

    /** Simulates macOS reporting `placement == Fullscreen` until the Space exit animation completes. */
    var keepPlacementFullscreenDuringExit: Boolean = true

    /** Whether the window ignores a request to go full screen until the exit before it has ended, as AppKit does. */
    var ignoresEnterDuringExit: Boolean = false

    /** Optional number of initial [setBounds] calls to ignore (e.g. window-manager clamping). */
    var clampSetBoundsCount: Int = 0

    var fullscreenEnteredOnBounds: Rectangle? = null
    val setBoundsCalls = mutableListOf<Rectangle>()
    val placementChanges = mutableListOf<WindowPlacement>()

    private var floatingRestoreBounds: Rectangle = Rectangle(120, 80, 1280, 720)
    private var exitStartedAtMs: Long? = null
    var nowMsProvider: () -> Long = { 0L }

    /** The screens a maximized window fills. Empty: maximizing leaves the bounds alone. */
    var maximizesOn: List<Rectangle> = emptyList()

    /** The screens a full screen window fills. Empty: going full screen leaves the bounds alone. */
    var fullscreenFills: List<Rectangle> = emptyList()

    /** How long going full screen takes. Until then the window ignores a request to leave, as AppKit does. */
    var simulatedFullscreenEnterDurationMs: Long = 0L

    /** Whether [placement] is already `Fullscreen` during that time. If not, the window reports its old place. */
    var reportsFullscreenDuringEnter: Boolean = true
    private var enterStartedAtMs: Long? = null
    private var boundsBeforeEnter: Rectangle = Rectangle(initialBounds)

    private val isEntering: Boolean
        get() = enterStartedAtMs?.let { nowMsProvider() - it < simulatedFullscreenEnterDurationMs } == true
    private val hidesEnter: Boolean
        get() = isEntering && !reportsFullscreenDuringEnter

    fun setFloatingRestoreBounds(bounds: Rectangle) {
        floatingRestoreBounds = Rectangle(bounds)
    }

    private fun syncAsyncExitIfComplete() {
        val exitStart = exitStartedAtMs ?: return
        if ((nowMsProvider() - exitStart) >= simulatedFullscreenExitDurationMs) {
            _placement = WindowPlacement.Floating
            _bounds = Rectangle(floatingRestoreBounds)
            exitStartedAtMs = null
        }
    }

    override var placement: WindowPlacement
        get() {
            syncAsyncExitIfComplete()
            return if (hidesEnter) WindowPlacement.Floating else _placement
        }
        set(value) {
            syncAsyncExitIfComplete()
            val previous = _placement
            placementChanges += value
            if (isEntering) return
            if (ignoresEnterDuringExit && exitStartedAtMs != null && value == WindowPlacement.Fullscreen) return
            if (previous == WindowPlacement.Fullscreen && value == WindowPlacement.Floating) {
                if (simulatedFullscreenExitDurationMs > 0L) {
                    exitStartedAtMs = nowMsProvider()
                    if (!keepPlacementFullscreenDuringExit) {
                        _placement = WindowPlacement.Floating
                    }
                } else {
                    _placement = WindowPlacement.Floating
                    _bounds = Rectangle(floatingRestoreBounds)
                    exitStartedAtMs = null
                }
            } else {
                _placement = value
                if (value == WindowPlacement.Maximized) {
                    val centerX = _bounds.x + _bounds.width / 2
                    val centerY = _bounds.y + _bounds.height / 2
                    maximizesOn.firstOrNull { it.contains(centerX, centerY) }?.let { _bounds = Rectangle(it) }
                }
                if (value == WindowPlacement.Fullscreen) {
                    exitStartedAtMs = null
                    fullscreenEnteredOnBounds = Rectangle(_bounds)
                    enterStartedAtMs = nowMsProvider()
                    boundsBeforeEnter = Rectangle(_bounds)
                    val centerX = _bounds.x + _bounds.width / 2
                    val centerY = _bounds.y + _bounds.height / 2
                    fullscreenFills.firstOrNull { it.contains(centerX, centerY) }?.let { _bounds = Rectangle(it) }
                } else if (value == WindowPlacement.Floating && previous == WindowPlacement.Maximized) {
                    _bounds = Rectangle(floatingRestoreBounds)
                }
            }
        }

    override val bounds: Rectangle
        get() {
            syncAsyncExitIfComplete()
            return Rectangle(if (hidesEnter) boundsBeforeEnter else _bounds)
        }

    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        syncAsyncExitIfComplete()
        val next = Rectangle(x, y, width, height)
        setBoundsCalls += next
        if (clampSetBoundsCount > 0) {
            clampSetBoundsCount--
            return
        }
        // Simulate Cocoa clamping setBounds while a Space exit animation is still active or Maximized/Fullscreen.
        if (exitStartedAtMs == null && _placement == WindowPlacement.Floating) {
            _bounds = next
            floatingRestoreBounds = Rectangle(next)
        }
    }
}

/** Runs the scheduled steps on a clock that the test moves. */
internal class VirtualTransitionScheduler : DisplayTransitionScheduler {
    private data class ScheduledTask(
        val runAtMs: Long,
        val order: Long,
        val block: () -> Unit,
        var cancelled: Boolean = false,
    )

    var nowMs: Long = 0L
        private set
    private var nextOrder = 0L
    private val tasks = mutableListOf<ScheduledTask>()

    val activeTaskCount: Int
        get() = tasks.count { !it.cancelled }

    override fun runOnEdt(block: () -> Unit) {
        block()
    }

    override fun scheduleOnce(delayMs: Int, block: () -> Unit): ScheduledHandle {
        val task = ScheduledTask(
            runAtMs = nowMs + delayMs.coerceAtLeast(0),
            order = nextOrder++,
            block = block,
        )
        tasks += task
        return ScheduledHandle { task.cancelled = true }
    }

    fun advanceBy(deltaMs: Long) {
        val targetMs = nowMs + deltaMs.coerceAtLeast(0L)
        while (true) {
            val next = tasks
                .filter { !it.cancelled && it.runAtMs <= targetMs }
                .minWithOrNull(compareBy<ScheduledTask> { it.runAtMs }.thenBy { it.order })
                ?: break
            nowMs = next.runAtMs
            tasks.remove(next)
            next.block()
        }
        nowMs = targetMs
    }

    fun drain(maxAdvanceMs: Long = 10_000L) {
        val limit = nowMs + maxAdvanceMs
        while (true) {
            val next = tasks
                .filter { !it.cancelled && it.runAtMs <= limit }
                .minWithOrNull(compareBy<ScheduledTask> { it.runAtMs }.thenBy { it.order })
                ?: break
            nowMs = next.runAtMs
            tasks.remove(next)
            next.block()
        }
    }
}

package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Gives the viewport the deck's length, [totalMs]. While an edit gesture is open the length only grows: a
 * drag that shortens the end of the deck would otherwise scroll the view back under the pointer, and the
 * next move would read a time further off. When the gesture ends, the surfaces call it again.
 */
internal fun DocumentTimelineController.updateViewportLength(totalMs: Int) {
    val atLeast = if (hasActiveGesture) viewport.contentDurationMs else 1
    viewport.contentDurationMs = totalMs.coerceAtLeast(atLeast)
}

internal val EDGE_AUTO_PAN_HOT_ZONE_DP = 24.dp
private const val AXIS_LOCK_WINDOW_MS = 80L
private const val AXIS_DOMINANCE_RATIO = 0.35f

/**
 * Clamps [pointerX] into `[0, canvasWidthPx]` and seeks the playhead smoothly while scrubbing, so
 * overshooting past the edge during auto-pan keeps the playhead pinned at the visible edge.
 */
internal fun seekAtClampedPointerX(
    controller: DocumentTimelineController,
    surface: TimelineSurface,
    pointerX: Float,
    canvasWidthPx: Float,
) {
    val clampedX = pointerX.coerceIn(0f, canvasWidthPx.coerceAtLeast(1f))
    controller.seekToMs(
        controller.viewport.timeForX(clampedX, surface).roundToInt(),
        isTimelineScrub = true,
    )
}

internal fun computeEdgeAutoPanSpeedPxPerSec(
    pointerX: Float,
    canvasWidthPx: Float,
    hotZonePx: Float,
    minSpeedPxPerSec: Float,
    maxSpeedPxPerSec: Float,
): Float {
    val width = canvasWidthPx.coerceAtLeast(1f)
    val effectiveHotZone = minOf(hotZonePx, width * 0.25f).coerceAtLeast(1f)
    return when {
        pointerX < effectiveHotZone -> {
            val depth = effectiveHotZone - pointerX
            -(minSpeedPxPerSec + depth * 6f).coerceAtMost(maxSpeedPxPerSec)
        }
        pointerX > width - effectiveHotZone -> {
            val depth = pointerX - (width - effectiveHotZone)
            (minSpeedPxPerSec + depth * 6f).coerceAtMost(maxSpeedPxPerSec)
        }
        else -> 0f
    }
}

internal fun canEdgeAutoPanInDirection(
    controller: DocumentTimelineController,
    surface: TimelineSurface,
    density: Density,
    canvasWidthPx: Float,
    speedPxPerSec: Float,
): Boolean {
    if (speedPxPerSec == 0f) return false
    val vp = controller.viewport
    if (speedPxPerSec < 0f) {
        if (vp.scrollDp(surface) <= 0.01f) return false
        if (controller.playCurrentSlideOnly) {
            val own = controller.activeSlideOwnTimeRange() ?: return false
            val padPx = with(density) { TIMELINE_LEFT_PAD_DP.dp.toPx() }
            return vp.xForTime(own.first.toFloat(), surface) < padPx - 0.5f
        }
        return true
    } else {
        if (vp.scrollDp(surface) >= vp.maxScrollDp(surface) - 0.01f) return false
        if (controller.playCurrentSlideOnly) {
            val own = controller.activeSlideOwnTimeRange() ?: return false
            val padPx = with(density) { TIMELINE_LEFT_PAD_DP.dp.toPx() }
            return vp.xForTime(own.second.toFloat(), surface) > (canvasWidthPx - padPx) + 0.5f
        }
        return true
    }
}

internal class EdgeAutoPanGate(
    private val downX: Float,
    private val dragSlopPx: Float,
    private val hotZonePx: Float,
    @Suppress("UNUSED_PARAMETER") widthPx: Float,
) {
    private var prevX: Float = downX
    var dragStarted: Boolean = false
        private set
    private var leftArmed: Boolean = false
    private var rightArmed: Boolean = false

    fun update(pointerX: Float, canvasWidthPx: Float) {
        val w = canvasWidthPx.coerceAtLeast(1f)
        val effectiveHotZone = minOf(hotZonePx, w * 0.25f).coerceAtLeast(1f)
        if (!dragStarted && abs(pointerX - downX) >= dragSlopPx) {
            dragStarted = true
        }
        if (dragStarted) {
            if (pointerX < 0f ||
                (pointerX < effectiveHotZone && (leftArmed || prevX >= effectiveHotZone || pointerX < downX - dragSlopPx))
            ) {
                leftArmed = true
            } else if (pointerX >= effectiveHotZone) {
                leftArmed = false
            }

            if (pointerX > w ||
                (pointerX > w - effectiveHotZone && (rightArmed || prevX <= w - effectiveHotZone || pointerX > downX + dragSlopPx))
            ) {
                rightArmed = true
            } else if (pointerX <= w - effectiveHotZone) {
                rightArmed = false
            }
        }
        prevX = pointerX
    }

    fun isZoneArmed(speedPxPerSec: Float): Boolean = when {
        speedPxPerSec < 0f -> leftArmed
        speedPxPerSec > 0f -> rightArmed
        else -> false
    }
}

internal fun updateEdgeAutoPanJob(
    existingJob: Job?,
    scope: CoroutineScope,
    controller: DocumentTimelineController,
    surface: TimelineSurface,
    density: Density,
    pointerX: () -> Float,
    canvasWidthPx: () -> Float,
    gate: EdgeAutoPanGate,
): Job? {
    val w = canvasWidthPx().coerceAtLeast(1f)
    val hotZonePx = with(density) { EDGE_AUTO_PAN_HOT_ZONE_DP.toPx() }
    val minSpeed = with(density) { 96.dp.toPx() }
    val maxSpeed = with(density) { 1200.dp.toPx() }
    val speed = computeEdgeAutoPanSpeedPxPerSec(pointerX(), w, hotZonePx, minSpeed, maxSpeed)
    val needsPan = gate.isZoneArmed(speed) &&
        canEdgeAutoPanInDirection(controller, surface, density, w, speed)
    return if (needsPan) {
        if (existingJob?.isActive == true) {
            existingJob
        } else {
            scope.launch {
                runTimelineEdgeAutoPanLoop(controller, surface, density, pointerX, canvasWidthPx, gate)
            }
        }
    } else {
        existingJob?.cancel()
        null
    }
}

/**
 * Frame-clock auto-pan loop while dragging inside the 24dp inner edge hot zones or outside
 * `[0, canvasWidthPx]`, proportional to hot-zone depth plus overshoot and re-seeking each frame.
 * When [DocumentTimelineController.playCurrentSlideOnly] is active, panning stops once the active
 * slide's own time range is inside view.
 */
internal suspend fun runTimelineEdgeAutoPanLoop(
    controller: DocumentTimelineController,
    surface: TimelineSurface,
    density: Density,
    pointerX: () -> Float,
    canvasWidthPx: () -> Float,
    gate: EdgeAutoPanGate,
) {
    var lastFrameNanos = -1L
    val hotZonePx = with(density) { EDGE_AUTO_PAN_HOT_ZONE_DP.toPx() }
    val minSpeedPxPerSec = with(density) { 96.dp.toPx() }
    val maxSpeedPxPerSec = with(density) { 1200.dp.toPx() }
    val ownPadPx = with(density) { TIMELINE_LEFT_PAD_DP.dp.toPx() }
    while (true) {
        val nowNanos = withFrameNanos { it }
        if (lastFrameNanos < 0L) {
            lastFrameNanos = nowNanos
            continue
        }
        val dtSec = ((nowNanos - lastFrameNanos).coerceIn(0L, 100_000_000L)) / 1_000_000_000f
        lastFrameNanos = nowNanos
        val width = canvasWidthPx().coerceAtLeast(1f)
        val px = pointerX()
        val speedPxPerSec = computeEdgeAutoPanSpeedPxPerSec(px, width, hotZonePx, minSpeedPxPerSec, maxSpeedPxPerSec)
        if (!gate.isZoneArmed(speedPxPerSec) ||
            !canEdgeAutoPanInDirection(controller, surface, density, width, speedPxPerSec)
        ) {
            break
        }
        if (dtSec <= 0f) continue

        val rawDeltaPx = speedPxPerSec * dtSec
        val clampedDeltaPx = if (controller.playCurrentSlideOnly) {
            val own = controller.activeSlideOwnTimeRange()
            if (own == null) {
                0f
            } else if (rawDeltaPx < 0f) {
                val xStart = controller.viewport.xForTime(own.first.toFloat(), surface)
                val maxLeftPan = (ownPadPx - xStart).coerceAtLeast(0f)
                rawDeltaPx.coerceAtLeast(-maxLeftPan)
            } else {
                val xEnd = controller.viewport.xForTime(own.second.toFloat(), surface)
                val maxRightPan = (xEnd - (width - ownPadPx)).coerceAtLeast(0f)
                rawDeltaPx.coerceAtMost(maxRightPan)
            }
        } else {
            rawDeltaPx
        }
        if (clampedDeltaPx != 0f) {
            val moved = controller.viewport.userScrollHorizontallyBy(clampedDeltaPx, surface)
            if (moved != 0f) {
                seekAtClampedPointerX(controller, surface, px, width)
            }
        }
    }
}

internal data class TimelineScrollAxisState(
    val lastVerticalAbs: Float = 0f,
    val lastVerticalUptimeMs: Long = Long.MIN_VALUE,
    val lastHorizontalAbs: Float = 0f,
    val lastHorizontalUptimeMs: Long = Long.MIN_VALUE,
)

internal data class TimelineScrollResult(
    val consumed: Boolean,
    val axisState: TimelineScrollAxisState,
)

internal fun handleTimelineScrollDelta(
    viewport: TimelineViewportState,
    surface: TimelineSurface,
    delta: Offset,
    positionX: Float,
    originX: Float,
    canvasWidthPx: Float,
    onHeaderOrRuler: Boolean,
    altPressed: Boolean,
    ctrlPressed: Boolean,
    metaPressed: Boolean,
    shiftPressed: Boolean,
    uptimeMillis: Long,
    axisState: TimelineScrollAxisState,
    panStepPx: Float,
): TimelineScrollResult {
    val isZoom = (altPressed && !ctrlPressed && !metaPressed && !shiftPressed) ||
        (ctrlPressed && !altPressed && !metaPressed && !shiftPressed)
    val isShiftScroll = shiftPressed && !altPressed && !metaPressed && !ctrlPressed
    val unmodified = !altPressed && !ctrlPressed && !metaPressed && !shiftPressed

    if (isZoom) {
        val rawSteps = if (delta.y != 0f) delta.y else delta.x
        val steps = rawSteps.coerceIn(-3f, 3f)
        if (steps == 0f) return TimelineScrollResult(consumed = false, axisState = axisState)
        viewport.markSurfaceActive(surface)
        val anchorX = (positionX - originX).coerceIn(0f, canvasWidthPx)
        viewport.zoomBy(exp(-steps * 0.15f), anchorX, surface)
        return TimelineScrollResult(consumed = true, axisState = axisState)
    }

    val verticalOwnsAxis = !onHeaderOrRuler &&
        axisState.lastVerticalUptimeMs != Long.MIN_VALUE &&
        (uptimeMillis - axisState.lastVerticalUptimeMs) in 0L..AXIS_LOCK_WINDOW_MS
    val horizontalOwnsAxis = !onHeaderOrRuler &&
        axisState.lastHorizontalUptimeMs != Long.MIN_VALUE &&
        (uptimeMillis - axisState.lastHorizontalUptimeMs) in 0L..AXIS_LOCK_WINDOW_MS

    if (isShiftScroll) {
        val rawSteps = if (delta.x != 0f) delta.x else delta.y
        val steps = rawSteps.coerceIn(-3f, 3f)
        if (steps == 0f) return TimelineScrollResult(consumed = false, axisState = axisState)
        val mag = abs(rawSteps)
        val suppressedByVertical = verticalOwnsAxis && mag < axisState.lastVerticalAbs * AXIS_DOMINANCE_RATIO
        val verticalDominant = !onHeaderOrRuler &&
            delta.y != 0f &&
            delta.x != 0f &&
            abs(delta.x) < abs(delta.y) * AXIS_DOMINANCE_RATIO
        if (suppressedByVertical || verticalDominant) {
            val nextState = if (delta.y != 0f) {
                axisState.copy(lastVerticalAbs = abs(delta.y), lastVerticalUptimeMs = uptimeMillis)
            } else {
                axisState
            }
            return TimelineScrollResult(consumed = false, axisState = nextState)
        }
        viewport.markSurfaceActive(surface)
        viewport.userScrollHorizontallyBy(steps * panStepPx, surface)
        return TimelineScrollResult(
            consumed = true,
            axisState = axisState.copy(lastHorizontalAbs = mag, lastHorizontalUptimeMs = uptimeMillis),
        )
    }

    if (unmodified && delta.x != 0f) {
        val dxAbs = abs(delta.x)
        val dyAbs = abs(delta.y)
        val suppressedByVertical = verticalOwnsAxis && delta.y == 0f && dxAbs < axisState.lastVerticalAbs * AXIS_DOMINANCE_RATIO
        if ((!onHeaderOrRuler && delta.y != 0f && dxAbs < dyAbs * AXIS_DOMINANCE_RATIO) || suppressedByVertical) {
            val nextVert = if (delta.y != 0f) axisState.copy(lastVerticalAbs = dyAbs, lastVerticalUptimeMs = uptimeMillis) else axisState
            return TimelineScrollResult(consumed = false, axisState = nextVert)
        }
        viewport.markSurfaceActive(surface)
        val steps = delta.x.coerceIn(-3f, 3f)
        viewport.userScrollHorizontallyBy(steps * panStepPx, surface)
        val consume = onHeaderOrRuler || delta.y == 0f || dxAbs > dyAbs * 1.2f
        val nextState = axisState.copy(
            lastHorizontalAbs = dxAbs,
            lastHorizontalUptimeMs = uptimeMillis,
            lastVerticalAbs = if (consume) axisState.lastVerticalAbs else dyAbs,
            lastVerticalUptimeMs = if (consume) axisState.lastVerticalUptimeMs else uptimeMillis,
        )
        return TimelineScrollResult(consumed = consume, axisState = nextState)
    }

    if (unmodified && !onHeaderOrRuler && delta.y != 0f) {
        val dyAbs = abs(delta.y)
        if (horizontalOwnsAxis && dyAbs < axisState.lastHorizontalAbs * AXIS_DOMINANCE_RATIO) {
            // Horizontal pan owns the gesture: swallow small vertical jitter so the track list
            // neither creeps nor re-arms the vertical lock.
            return TimelineScrollResult(consumed = true, axisState = axisState)
        }
        return TimelineScrollResult(
            consumed = false,
            axisState = axisState.copy(lastVerticalAbs = dyAbs, lastVerticalUptimeMs = uptimeMillis),
        )
    }

    return TimelineScrollResult(consumed = false, axisState = axisState)
}

/**
 * Handles horizontal scroll (trackpad/wheel `delta.x` and `Shift + scroll`) and pointer-anchored
 * time zoom (`Alt + scroll` / `Ctrl + scroll`) once per timeline surface hierarchy on the `Initial`
 * pass, leaving plain vertical scroll untouched for track list `LazyColumn` scrolling. A press stops
 * a running Studio-started move ([TimelineViewportState.stopMotion]) without consuming the press.
 */
internal fun Modifier.timelineScrollAndZoom(
    controller: DocumentTimelineController,
    surface: TimelineSurface,
    densityKey: Float = 1f,
    canvasOriginXPx: Density.() -> Float,
    headerAndRulerBottomPx: Density.() -> Float,
    alwaysOnHeaderOrRuler: Boolean = false,
): Modifier = pointerInput(controller, surface, densityKey) {
    val panStepPx = 48.dp.toPx()
    var axisState = TimelineScrollAxisState()
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            // A press starts a direct gesture (a scrub, a clip or marker drag, a marquee). On the
            // Initial pass it stops a running zoom, Fit or reveal before the gesture reads the time
            // under the pointer, so that time stays put while the pointer is held (#506).
            if (event.type == PointerEventType.Press) {
                controller.viewport.stopMotion()
                continue
            }
            if (event.type != PointerEventType.Scroll) continue
            val change = event.changes.firstOrNull() ?: continue
            if (change.isConsumed) continue
            val delta = change.scrollDelta
            if (delta.x == 0f && delta.y == 0f) continue

            val originX = canvasOriginXPx()
            val canvasWidth = (size.width.toFloat() - originX).coerceAtLeast(1f)
            val onHeaderOrRuler = alwaysOnHeaderOrRuler || change.position.y <= headerAndRulerBottomPx()
            val mods = event.keyboardModifiers
            val result = handleTimelineScrollDelta(
                viewport = controller.viewport,
                surface = surface,
                delta = delta,
                positionX = change.position.x,
                originX = originX,
                canvasWidthPx = canvasWidth,
                onHeaderOrRuler = onHeaderOrRuler,
                altPressed = mods.isAltPressed,
                ctrlPressed = mods.isCtrlPressed,
                metaPressed = mods.isMetaPressed,
                shiftPressed = mods.isShiftPressed,
                uptimeMillis = change.uptimeMillis,
                axisState = axisState,
                panStepPx = panStepPx,
            )
            axisState = result.axisState
            if (result.consumed) {
                event.changes.forEach { it.consume() }
            }
        }
    }
}

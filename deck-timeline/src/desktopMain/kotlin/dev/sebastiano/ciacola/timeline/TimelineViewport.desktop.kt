package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.StudioSplitterKeyCue
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** Which timeline studio surface owns a canvas viewport measurement. */
enum class TimelineSurface {
    Docked,
    Detached,
}

/** Left padding (dp) before time 0 in the timeline canvas. */
internal const val TIMELINE_LEFT_PAD_DP = 16f

/** Right padding (dp) after the last frame in the timeline canvas. */
internal const val TIMELINE_RIGHT_PAD_DP = 48f

/** Frame-level zoom for the `;` toggle: one 60 fps frame spans ~12 dp. */
/** Playhead follow keeps the playhead this fraction of the timeline width away from the edges. */
internal const val PLAYHEAD_FOLLOW_MARGIN_FRACTION = 0.12f

const val FRAME_LEVEL_DP_PER_MS = 0.72f
const val MIN_DP_PER_MS = 0.0005f
const val MAX_DP_PER_MS = 3f
const val DEFAULT_LAYER_COLUMN_WIDTH_DP = 236f
const val MIN_LAYER_COLUMN_WIDTH_DP = 180f
const val MAX_LAYER_COLUMN_WIDTH_DP = 420f

/**
 * Density-independent horizontal time zoom (`dpPerMs`) + 2D scroll position of the timeline canvas.
 * Viewport width and horizontal scroll are isolated per [TimelineSurface] so opening both docked
 * and detached Timeline windows simultaneously never clips or locks scrolling on either surface.
 */
@Stable
class TimelineViewportState {
    /** Density-independent zoom in `dp` per millisecond, preserved across 1x/2x DPI changes. */
    var dpPerMs by mutableFloatStateOf(0.12f)
        private set

    /** Whether zoom should automatically re-fit on window resize or snapshot duration updates. */
    var isFitLocked by mutableStateOf(true)
        private set

    var density by mutableFloatStateOf(1f)
        private set

    private val surfaceWidthsDp = mutableStateMapOf<TimelineSurface, Float>()
    private val surfaceScrollsDp = mutableStateMapOf<TimelineSurface, Float>()
    private val surfaceDensities = mutableStateMapOf<TimelineSurface, Float>()

    var activeSurface by mutableStateOf<TimelineSurface?>(null)
        private set

    val verticalScroll = ScrollState(0)
    var contentDurationMs by mutableIntStateOf(1)

    /** User-resizable layer header column width in dp (`180.dp .. 420.dp`). */
    var layerColumnWidthDp by mutableFloatStateOf(DEFAULT_LAYER_COLUMN_WIDTH_DP)
        private set

    fun resizeLayerColumnBy(deltaDp: Float) {
        layerColumnWidthDp = (layerColumnWidthDp + deltaDp).coerceIn(
            MIN_LAYER_COLUMN_WIDTH_DP,
            MAX_LAYER_COLUMN_WIDTH_DP,
        )
    }

    fun resetLayerColumnWidth() {
        layerColumnWidthDp = DEFAULT_LAYER_COLUMN_WIDTH_DP
    }

    /** Lights the layer column splitter while a Resize Panel key moves it (#200). */
    val layerColumnKeyCue = StudioSplitterKeyCue()

    /** Sets the layer column width to [widthDp], within its limits, and lights its splitter. */
    fun keyResizeLayerColumnTo(widthDp: Float) {
        layerColumnKeyCue.pulse()
        resizeLayerColumnBy(widthDp - layerColumnWidthDp)
    }

    /**
     * Counts the scroll and zoom changes that the user made by hand: wheel and trackpad panning,
     * zoom controls, Fit, and the overview strip. Playhead follow compares it to stop following
     * once the user takes over. It is a plain field, not snapshot state, because nothing draws it.
     */
    var userNavigationCount: Int = 0
        private set

    /** Records a scroll or zoom change made by the user; see [userNavigationCount]. */
    fun noteUserNavigation() {
        userNavigationCount++
    }

    /** Track id whose row should be scrolled into view by the canvas (consumed once). */
    var pendingRevealTrackId by mutableStateOf<String?>(null)

    private val transportBarWidths = HashMap<TimelineSurface, TransportBarWidth>()

    /** The animation driver of each composed surface; see [animated]. */
    private val motions = HashMap<TimelineSurface, TimelineViewportMotion>()

    /** Above zero while [animated] runs its block, so the moves inside it do not stop the animation. */
    private var programMoveDepth = 0

    internal fun attachMotion(surface: TimelineSurface, motion: TimelineViewportMotion) {
        motions.put(surface, motion)?.finishNow()
    }

    internal fun detachMotion(surface: TimelineSurface, motion: TimelineViewportMotion) {
        if (motions[surface] !== motion) return
        motion.finishNow()
        motions.remove(surface)
    }

    /** Whether a move that Studio started is still animating on [surface]. */
    fun isMoving(surface: TimelineSurface? = activeSurface): Boolean =
        surface != null && motions[surface]?.isRunning == true

    /** Whether a move that Studio started is still animating on any surface. */
    val isMovingAnywhere: Boolean get() = motions.values.any { it.isRunning }

    /** The zoom that the running move on [surface] ends at, or the current zoom when nothing moves. */
    fun targetDpPerMs(surface: TimelineSurface? = activeSurface): Float =
        surface?.let { motions[it]?.target?.dpPerMs } ?: dpPerMs

    /** The scroll that the running move on [surface] ends at, or the current scroll when nothing moves. */
    fun targetScrollDp(surface: TimelineSurface? = activeSurface): Float =
        surface?.let { motions[it]?.target?.scrollDp } ?: scrollDp(surface)

    /**
     * Runs [block], a zoom or scroll that Studio starts (Fit, a zoom button, a reveal), and animates
     * the change with the surface's [TimelineViewportMotion]. The block always computes from where a
     * running move ends, so a second move retargets the first and never queues behind it. With no
     * composed surface, or with Reduce motion on, the change applies at once.
     *
     * The values the canvas draws and hit-tests with ([dpPerMs], [scrollDp], [xForTime]) are the
     * displayed ones. [targetDpPerMs] and [targetScrollDp] give the end of the move.
     */
    fun animated(surface: TimelineSurface? = activeSurface, block: TimelineViewportState.() -> Unit) {
        val s = surface ?: activeSurface
        val motion = s?.let { motions[it] }
        if (s == null || motion == null || programMoveDepth > 0) {
            if (programMoveDepth == 0) interruptMotion()
            block()
            return
        }
        val fromDp = dpPerMs
        val fromScroll = scrollDp(s)
        val previousTarget = motion.target
        previousTarget?.let { applyFrame(s, it.dpPerMs, it.scrollDp) }
        programMoveDepth++
        try {
            block()
        } finally {
            programMoveDepth--
        }
        val to = TimelineViewportFrame(dpPerMs, scrollDp(s))
        if (!motion.animates || (to.dpPerMs == fromDp && to.scrollDp == fromScroll)) {
            motion.stop()
            return
        }
        applyFrame(s, fromDp, fromScroll)
        // The same end again (a sticky Fit re-applied mid-move) keeps the running animation.
        if (motion.isRunning && previousTarget == to) return
        motion.start(s, TimelineViewportFrame(fromDp, fromScroll), to)
    }

    /** Writes one displayed frame of a move. */
    internal fun applyFrame(surface: TimelineSurface, newDpPerMs: Float, newScrollDp: Float) {
        dpPerMs = newDpPerMs
        setScrollDp(newScrollDp, surface)
    }

    /**
     * A direct change (a wheel, pinch, drag, scrub, playback follow) stops a running move where it
     * is drawn now, so the change starts from what the user sees and nothing queues.
     */
    private fun interruptMotion() {
        if (programMoveDepth > 0) return
        var stoppedMidMove = false
        for (motion in motions.values) {
            if (motion.isRunning) stoppedMidMove = true
            motion.stop()
        }
        // A move stopped part way leaves nothing that applies its end later. The only such state
        // is the sticky-Fit lock: a Fit sets it when it starts, so a Fit stopped before it lands
        // must clear it, or the next resize or gesture end would snap the view to Fit.
        if (stoppedMidMove) isFitLocked = false
    }

    /**
     * Stops a running move where it is drawn now. Every pointer press on the timeline calls it
     * before the gesture reads the time under the pointer, so a scrub, a drag or a marquee that
     * starts mid-move works on what is on screen, and the view does not keep moving under it.
     */
    fun stopMotion() = interruptMotion()

    /**
     * The transport bar's width on [surface]. It outlives the bar, which is rebuilt when the tracks
     * open or close, so the first frame of a new bar uses the last measured width (#236).
     */
    internal fun transportBarWidth(surface: TimelineSurface): TransportBarWidth =
        transportBarWidths.getOrPut(surface) { TransportBarWidth() }

    private fun densityFor(surface: TimelineSurface?): Float =
        if (surface != null) surfaceDensities[surface] ?: density else density

    fun updateSurfaceMetrics(surface: TimelineSurface, widthPx: Float, surfaceDensity: Float) {
        val safeDensity = surfaceDensity.coerceAtLeast(0.5f)
        surfaceDensities[surface] = safeDensity
        surfaceWidthsDp[surface] = (widthPx / safeDensity).coerceAtLeast(0f)
        density = safeDensity
        if (activeSurface == null) {
            activeSurface = surface
        }
        val currentScrollDp = surfaceScrollsDp[surface] ?: 0f
        surfaceScrollsDp[surface] = currentScrollDp.coerceIn(0f, maxScrollDp(surface))
    }

    fun markSurfaceActive(surface: TimelineSurface) {
        activeSurface = surface
        surfaceDensities[surface]?.let { density = it }
    }

    fun unregisterSurface(surface: TimelineSurface) {
        surfaceWidthsDp.remove(surface)
        surfaceScrollsDp.remove(surface)
        surfaceDensities.remove(surface)
        if (activeSurface == surface) {
            activeSurface = surfaceWidthsDp.keys.firstOrNull()
        }
    }

    fun viewportWidthDp(surface: TimelineSurface? = activeSurface): Float =
        if (surface != null) surfaceWidthsDp[surface] ?: 0f else 0f

    fun viewportWidthPx(surface: TimelineSurface? = activeSurface): Float =
        viewportWidthDp(surface) * densityFor(surface)

    val viewportWidthPx: Float
        get() = viewportWidthPx(activeSurface)

    fun scrollDp(surface: TimelineSurface? = activeSurface): Float =
        if (surface != null) surfaceScrollsDp[surface] ?: 0f else 0f

    private fun setScrollDp(dp: Float, surface: TimelineSurface? = activeSurface) {
        val s = surface ?: TimelineSurface.Docked
        val clamped = dp.coerceIn(0f, maxScrollDp(s))
        surfaceScrollsDp[s] = clamped
    }

    val pxPerMs: Float get() = pxPerMs(activeSurface)
    fun pxPerMs(surface: TimelineSurface? = activeSurface): Float = dpPerMs * densityFor(surface)

    val scrollX: Float get() = scrollX(activeSurface)
    fun scrollX(surface: TimelineSurface? = activeSurface): Float = scrollDp(surface) * densityFor(surface)

    val contentWidthDp: Float
        get() = TIMELINE_LEFT_PAD_DP * 2 + contentDurationMs * dpPerMs + TIMELINE_RIGHT_PAD_DP

    val contentWidthPx: Float get() = contentWidthPx(activeSurface)
    fun contentWidthPx(surface: TimelineSurface? = activeSurface): Float = contentWidthDp * densityFor(surface)

    fun maxScrollDp(surface: TimelineSurface? = activeSurface): Float =
        max(0f, contentWidthDp - viewportWidthDp(surface))

    val maxScrollX: Float get() = maxScrollX(activeSurface)
    fun maxScrollX(surface: TimelineSurface? = activeSurface): Float =
        maxScrollDp(surface) * densityFor(surface)

    fun xForTime(timeMs: Float, surface: TimelineSurface? = activeSurface): Float {
        val d = densityFor(surface)
        return (TIMELINE_LEFT_PAD_DP + timeMs * dpPerMs - scrollDp(surface)) * d
    }

    fun timeForX(x: Float, surface: TimelineSurface? = activeSurface): Float {
        val d = densityFor(surface)
        val xDp = x / d
        return (xDp + scrollDp(surface) - TIMELINE_LEFT_PAD_DP) / dpPerMs
    }

    fun fitDpPerMs(surface: TimelineSurface? = activeSurface): Float {
        val usableDp = (viewportWidthDp(surface) - TIMELINE_LEFT_PAD_DP * 2 - TIMELINE_RIGHT_PAD_DP).coerceAtLeast(80f)
        return (usableDp / contentDurationMs.coerceAtLeast(1)).coerceIn(MIN_DP_PER_MS, MAX_DP_PER_MS)
    }

    fun fitPxPerMs(surface: TimelineSurface? = activeSurface): Float =
        fitDpPerMs(surface) * densityFor(surface)

    fun minZoomDpPerMs(surface: TimelineSurface? = activeSurface): Float =
        if (viewportWidthDp(surface) > 0f) fitDpPerMs(surface) else MIN_DP_PER_MS

    /** Scrolls horizontally by [deltaPx] (positive = later in time); returns the consumed delta. */
    fun scrollHorizontallyBy(deltaPx: Float, surface: TimelineSurface? = activeSurface): Float {
        interruptMotion()
        val d = densityFor(surface)
        val beforePx = scrollX(surface)
        setScrollDp((beforePx + deltaPx) / d, surface)
        return scrollX(surface) - beforePx
    }

    /** [scrollHorizontallyBy] for a scroll the user made by hand; see [userNavigationCount]. */
    fun userScrollHorizontallyBy(deltaPx: Float, surface: TimelineSurface? = activeSurface): Float {
        noteUserNavigation()
        return scrollHorizontallyBy(deltaPx, surface)
    }

    /** Scrolls to [px]. Only user gestures call it, so it counts as user navigation. */
    fun scrollHorizontallyTo(px: Float, surface: TimelineSurface? = activeSurface) {
        noteUserNavigation()
        interruptMotion()
        val d = densityFor(surface)
        setScrollDp(px / d, surface)
    }

    /** Zooms by [factor] keeping the time under [anchorX] fixed (Alt+wheel). */
    fun zoomBy(factor: Float, anchorX: Float, surface: TimelineSurface? = activeSurface) {
        setZoomDpPerMs(dpPerMs * factor, anchorX, surface)
    }

    /**
     * Sets density-independent zoom ([newDpPerMs]), keeping the time at [anchorX] fixed and
     * clamping minimum zoom to fit so the timeline never shrinks to an unusable sliver. Only user
     * gestures call it (directly or through [zoomBy]), so it counts as user navigation.
     */
    fun setZoomDpPerMs(newDpPerMs: Float, anchorX: Float, surface: TimelineSurface? = activeSurface) {
        noteUserNavigation()
        interruptMotion()
        val s = surface ?: activeSurface
        val d = densityFor(s)
        val anchorTime = timeForX(anchorX, s)
        val minZoom = minZoomDpPerMs(s)
        dpPerMs = newDpPerMs.coerceIn(minZoom, MAX_DP_PER_MS)
        isFitLocked = false
        val newScrollDp = TIMELINE_LEFT_PAD_DP + anchorTime * dpPerMs - (anchorX / d)
        setScrollDp(newScrollDp, s)
    }

    /** Fits the whole content. Only user commands call it, so it counts as user navigation. */
    fun zoomToFit(surface: TimelineSurface? = activeSurface) {
        noteUserNavigation()
        interruptMotion()
        val s = surface ?: activeSurface
        dpPerMs = fitDpPerMs(s)
        setScrollDp(0f, s)
        isFitLocked = true
    }

    /**
     * Zooms and horizontally frames the time interval `[startMs, endMs]` (with optional padding
     * fraction on either side) so a single slide or beat's tracks span ~75-85% of the canvas width
     * even inside 136-slide / 177s presentations.
     */
    fun zoomToRange(
        startMs: Int,
        endMs: Int,
        paddingFraction: Float = 0.08f,
        minSpanMs: Int = 200,
        surface: TimelineSurface? = activeSurface,
    ) {
        interruptMotion()
        val s = surface ?: activeSurface
        val safeStart = startMs.coerceAtLeast(0)
        val safeEnd = endMs.coerceAtLeast(safeStart)
        val rawSpan = (safeEnd - safeStart).coerceAtLeast(minSpanMs)
        val padMs = (rawSpan * paddingFraction.coerceIn(0f, 0.4f))
        val paddedSpanMs = (rawSpan + padMs * 2f).coerceAtLeast(minSpanMs.toFloat())
        val viewW = viewportWidthDp(s)
        val usableDp = if (viewW > 0f) {
            (viewW - TIMELINE_LEFT_PAD_DP * 2 - TIMELINE_RIGHT_PAD_DP).coerceAtLeast(80f)
        } else {
            480f
        }
        val targetDpPerMs = (usableDp / paddedSpanMs).coerceIn(minZoomDpPerMs(s), MAX_DP_PER_MS)
        dpPerMs = targetDpPerMs
        isFitLocked = false
        val targetScrollDp = (safeStart - padMs).coerceAtLeast(0f) * dpPerMs
        setScrollDp(targetScrollDp, s)
    }

    /** Re-applies fit zoom on window resize or duration changes while in sticky fit mode. */
    fun applyStickyFitIfNeeded(surface: TimelineSurface? = activeSurface) {
        val s = surface ?: activeSurface
        if (!isFitLocked) return
        if (viewportWidthDp(s) <= 0f || contentDurationMs <= 0) return
        if (isMoving(s)) {
            // A Fit that is still animating: aim it at the new fit instead of jumping there.
            animated(s) {
                dpPerMs = fitDpPerMs(s)
                setScrollDp(0f, s)
            }
            return
        }
        interruptMotion()
        dpPerMs = fitDpPerMs(s)
        setScrollDp(0f, s)
    }

    val isNearFit: Boolean get() = isNearFit(activeSurface)
    fun isNearFit(surface: TimelineSurface? = activeSurface): Boolean {
        val fit = fitDpPerMs(surface).coerceAtLeast(1e-5f)
        return abs(dpPerMs - fit) / fit < 0.08f
    }

    /** `;` toggles between the whole composition and frame-level detail. */
    fun toggleFitAndFrames(anchorTimeMs: Float, surface: TimelineSurface? = activeSurface) {
        val s = surface ?: activeSurface
        if (isNearFit(s)) {
            val anchorX = xForTime(anchorTimeMs, s).coerceIn(0f, viewportWidthPx(s))
            setZoomDpPerMs(FRAME_LEVEL_DP_PER_MS, anchorX, s)
            ensureTimeVisible(anchorTimeMs, surface = s)
        } else {
            zoomToFit(s)
        }
    }

    fun ensureTimeVisible(
        timeMs: Float,
        marginPx: Float = 48f * density,
        surface: TimelineSurface? = activeSurface,
    ) {
        val s = surface ?: activeSurface
        val widthPx = viewportWidthPx(s)
        if (widthPx <= 0f) return
        val margin = marginPx.coerceAtMost(widthPx * 0.4f)
        val x = xForTime(timeMs, s)
        if (x < margin) {
            scrollHorizontallyBy(x - margin, s)
        } else if (x > widthPx - margin) {
            scrollHorizontallyBy(x - (widthPx - margin), s)
        }
    }

    /**
     * Page-scrolls the way video editors follow a playing playhead, and never changes zoom.
     *
     * When [timeMs] is off screen, or (unless [offscreenOnly]) inside the right-hand margin, this
     * scrolls so that [timeMs] sits [marginFraction] of the width from the left edge. Scrolling
     * clamps at both ends of the content. It returns whether the scroll position changed. It does
     * no allocation, so playback can call it on every frame.
     */
    fun pageToTimeIfNeeded(
        timeMs: Float,
        offscreenOnly: Boolean = false,
        marginFraction: Float = PLAYHEAD_FOLLOW_MARGIN_FRACTION,
        surface: TimelineSurface? = activeSurface,
    ): Boolean {
        val widthPx = viewportWidthPx(surface)
        if (widthPx <= 0f) return false
        val margin = widthPx * marginFraction
        val x = xForTime(timeMs, surface)
        val rightLimit = if (offscreenOnly) widthPx else widthPx - margin
        if (x >= 0f && x <= rightLimit) return false
        return scrollHorizontallyBy(x - margin, surface) != 0f
    }

    /**
     * Brings `[startMs, endMs]` into the horizontal viewport, preferring the start edge when the
     * range is wider than the viewport. Never changes zoom.
     */
    fun ensureRangeVisible(
        startMs: Float,
        endMs: Float,
        marginPx: Float = 32f * density,
        surface: TimelineSurface? = activeSurface,
    ) {
        val s = surface ?: activeSurface
        val widthPx = viewportWidthPx(s)
        if (widthPx <= 0f) return
        val margin = marginPx.coerceAtMost(widthPx * 0.25f)
        val x0 = xForTime(startMs, s)
        val x1 = xForTime(endMs.coerceAtLeast(startMs), s)
        when {
            x1 - x0 > widthPx - margin * 2 || x0 < margin -> scrollHorizontallyBy(x0 - margin, s)
            x1 > widthPx - margin -> scrollHorizontallyBy(x1 - (widthPx - margin), s)
        }
    }

    /**
     * Scrolls `[startMs, endMs]` into view and never changes zoom. When the range fits in the
     * viewport, it scrolls as little as possible to show all of it. When it does not fit, it shows
     * [focusMs] (clamped into the range) and keeps the viewport inside the range where it can.
     */
    fun revealRangeKeepingZoom(
        startMs: Float,
        endMs: Float,
        focusMs: Float,
        surface: TimelineSurface? = activeSurface,
    ) {
        val s = surface ?: activeSurface
        val widthPx = viewportWidthPx(s)
        if (widthPx <= 0f) return
        val margin = (32f * density).coerceAtMost(widthPx * 0.25f)
        val safeEnd = endMs.coerceAtLeast(startMs)
        if ((safeEnd - startMs) * pxPerMs(s) <= widthPx - margin * 2) {
            ensureRangeVisible(startMs, safeEnd, marginPx = margin, surface = s)
            return
        }
        ensureTimeVisible(focusMs.coerceIn(startMs, safeEnd), surface = s)
        val x0 = xForTime(startMs, s)
        val x1 = xForTime(safeEnd, s)
        when {
            x0 > margin -> scrollHorizontallyBy(x0 - margin, s)
            x1 < widthPx - margin -> scrollHorizontallyBy(x1 - (widthPx - margin), s)
        }
    }

    /** Snapshot of zoom + horizontal scroll so a scope can restore exactly where the user left it. */
    fun captureZoom(surface: TimelineSurface? = activeSurface): TimelineZoomMemento =
        TimelineZoomMemento(dpPerMs = targetDpPerMs(surface), scrollDp = targetScrollDp(surface), fitLocked = isFitLocked)

    fun restoreZoom(memento: TimelineZoomMemento, surface: TimelineSurface? = activeSurface) {
        val s = surface ?: activeSurface
        if (memento.fitLocked) {
            zoomToFit(s)
            return
        }
        interruptMotion()
        dpPerMs = memento.dpPerMs.coerceIn(minZoomDpPerMs(s), MAX_DP_PER_MS)
        isFitLocked = false
        setScrollDp(memento.scrollDp, s)
    }
}

/** Saved zoom level and horizontal scroll for one timeline scope (`Slide` or `All`). */
data class TimelineZoomMemento(
    val dpPerMs: Float,
    val scrollDp: Float,
    val fitLocked: Boolean,
)

/** Zoom/pan of the slide preview (pro compositing viewer behaviour). */
@Stable
class StagePreviewViewportState {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    var containerSize by mutableStateOf(Size.Zero)

    val isIdentity: Boolean get() = scale == 1f && offset == Offset.Zero

    fun zoomBy(factor: Float, anchor: Offset) {
        val newScale = (scale * factor).coerceIn(MIN_PREVIEW_SCALE, MAX_PREVIEW_SCALE)
        val applied = newScale / scale
        // Keep the content point under the anchor fixed: anchor = offset + p * scale.
        offset = anchor - (anchor - offset) * applied
        scale = newScale
    }

    fun panBy(delta: Offset) {
        offset += delta
    }

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    companion object {
        const val MIN_PREVIEW_SCALE = 0.25f
        const val MAX_PREVIEW_SCALE = 8f
    }
}

internal val MASTER_RULER_TICK_STEPS_MS = intArrayOf(
    50,
    100,
    250,
    500,
    1_000,
    2_000,
    5_000,
    10_000,
    15_000,
    30_000,
    60_000,
    120_000,
    300_000,
    600_000,
)

/**
 * Picks the smallest readable major ruler tick interval (in milliseconds) whose horizontal spacing
 * is at least [minSpacingDp] at [dpPerMs], adapting cleanly from frame-level zoom (`50ms`) out to
 * 136-slide / 15+ minute master decks (`10s`, `15s`, `30s`, `60s`, `120s`, `300s`, `600s`).
 */
internal fun chooseMasterRulerTickStepMs(
    dpPerMs: Float,
    minSpacingDp: Float = 84f,
): Int {
    val safeDpPerMs = dpPerMs.coerceAtLeast(MIN_DP_PER_MS)
    for (step in MASTER_RULER_TICK_STEPS_MS) {
        if (step * safeDpPerMs >= minSpacingDp) return step
    }
    return MASTER_RULER_TICK_STEPS_MS.last()
}

internal fun chooseMasterRulerMinorStepMs(majorStepMs: Int): Int = when (majorStepMs) {
    600_000 -> 120_000
    300_000 -> 60_000
    120_000 -> 30_000
    60_000 -> 15_000
    30_000 -> 10_000
    15_000 -> 5_000
    else -> (majorStepMs / 5).coerceAtLeast(1)
}

/** Master ruler tick label; delegates to the single shared [formatTimelineRulerLabel]. */
fun formatMasterTimelineTick(ms: Int, stepMs: Int, maxVisibleMs: Int = ms): String =
    formatTimelineRulerLabel(ms, stepMs, maxVisibleMs)

/**
 * Maps an x-coordinate on the bird's-eye slide minimap strip to the target 0-based slide index.
 */
internal fun minimapSlideIndexForX(
    xPx: Float,
    widthPx: Float,
    slides: List<SlideSectionBar>,
    totalDurationMs: Int,
): Int {
    if (slides.isEmpty() || widthPx <= 0f) return 0
    val frac = (xPx / widthPx).coerceIn(0f, 1f)
    if (totalDurationMs <= 0) {
        return (frac * slides.size).toInt().coerceIn(0, slides.lastIndex)
    }
    val targetMs = frac * totalDurationMs
    val idx = slides.indexOfFirst { targetMs < it.endMs }
    return if (idx >= 0) idx else slides.lastIndex
}

internal val SLIDE_MINIMAP_HEIGHT = 20.dp
internal const val SLIDE_MINIMAP_THRESHOLD = 20
internal const val LAYER_HEADER_OVERSCAN_ROWS = 4

/**
 * Computes the inclusive row index window `[first..last]` to compose for the virtualized left
 * track-header column, including [overscanRows] rows above and below the visible scroll window.
 */
internal fun computeVisibleTrackRowRange(
    totalRows: Int,
    scrollYPx: Float,
    viewportHeightPx: Float,
    rowHeightPx: Float,
    overscanRows: Int = LAYER_HEADER_OVERSCAN_ROWS,
): IntRange {
    if (totalRows <= 0 || rowHeightPx <= 0f) return IntRange.EMPTY
    val safeScrollY = scrollYPx.coerceAtLeast(0f)
    val effectiveViewportPx = if (viewportHeightPx > 0f) viewportHeightPx else rowHeightPx * 12f
    val firstVisible = floor(safeScrollY / rowHeightPx).toInt()
    val lastVisible = ceil((safeScrollY + effectiveViewportPx) / rowHeightPx).toInt()
    val start = (firstVisible - overscanRows).coerceIn(0, totalRows - 1)
    val end = (lastVisible + overscanRows).coerceIn(start, totalRows - 1)
    return start..end
}

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import kotlin.math.floor
import kotlin.math.roundToInt

/** Radius of each outline dot of the delay line. */
internal val TIMELINE_DELAY_DOT_RADIUS_DP = 2.dp

/** Distance between the centres of neighbouring delay dots, before they are spread evenly. */
internal val TIMELINE_DELAY_DOT_SPACING_DP = 8.dp

/** Radius of the filled joint dot at the end of the animation a chained bar follows. */
internal val TIMELINE_JOINT_DOT_RADIUS_DP = 3.dp

/**
 * The dotted delay line between a bar's trigger at [startPx] and the bar's start at [endPx]:
 * [dotCentersPx] are the centres of its outline dots, spread evenly so the first and last dots sit
 * just inside the two ends.
 */
internal data class TimelineDelayLine(val startPx: Float, val endPx: Float, val dotCentersPx: List<Float>)

/**
 * The delay line from [anchorPx] to [barLeftPx] with dots of [dotRadiusPx] about [spacingPx] apart,
 * or `null` when the bar starts at its trigger (no delay) or the gap is too short for one dot. The
 * dots start [leadInPx] after the anchor, to leave room for a joint dot there.
 */
internal fun timelineDelayLine(anchorPx: Float, barLeftPx: Float, dotRadiusPx: Float, spacingPx: Float, leadInPx: Float = 0f): TimelineDelayLine? {
    val span = barLeftPx - anchorPx - leadInPx - dotRadiusPx * 2f
    if (barLeftPx <= anchorPx || span < 0f) return null
    val gaps = floor(span / spacingPx).toInt()
    val step = if (gaps > 0) span / gaps else 0f
    val first = anchorPx + leadInPx + dotRadiusPx
    return TimelineDelayLine(anchorPx, barLeftPx, List(gaps + 1) { first + it * step })
}

/**
 * Shows what a timeline bar's start waits for ([TimelineBlockBar.leadAnchorMs]). When the bar starts
 * later than its trigger, a row of small outline dots runs from the trigger at [anchorPx] to the
 * bar's left edge at [barLeftPx], so the delay is visible. A [chained] bar also gets a filled joint
 * dot at the end of the animation it follows. The dots use the muted info colour and the joint the
 * normal text colour, so both read in light and dark themes. It draws in one canvas and takes no
 * input, so the bar keeps its drags.
 *
 * [anchorPx] and [barLeftPx] are read in the layout and draw phases, so a scroll or a zoom moves the
 * line without recomposing it. Only a change in whether a line shows at all recomposes (#226).
 */
@Composable
internal fun TimelineLeadLine(anchorPx: () -> Float, barLeftPx: () -> Float, chained: Boolean, modifier: Modifier = Modifier, testTag: String? = null) {
    val dotColor = JewelTheme.globalColors.text.info
    val jointColor = JewelTheme.globalColors.text.normal
    val density = LocalDensity.current
    val jointRadiusPx = with(density) { TIMELINE_JOINT_DOT_RADIUS_DP.toPx() }
    val dotRadiusPx = with(density) { TIMELINE_DELAY_DOT_RADIUS_DP.toPx() }
    val spacingPx = with(density) { TIMELINE_DELAY_DOT_SPACING_DP.toPx() }
    val leadInPx = if (chained) jointRadiusPx * 2f else 0f
    val latestAnchorPx by rememberUpdatedState(anchorPx)
    val latestBarLeftPx by rememberUpdatedState(barLeftPx)
    fun line(): TimelineDelayLine? = timelineDelayLine(latestAnchorPx(), latestBarLeftPx(), dotRadiusPx, spacingPx, leadInPx = leadInPx)
    val hasLine by remember(dotRadiusPx, spacingPx, leadInPx) { derivedStateOf { line() != null } }
    if (!hasLine && !chained) return
    val strokePx = with(density) { 1.dp.toPx() }
    fun leftPx(): Float = latestAnchorPx() - jointRadiusPx
    Canvas(
        modifier = modifier
            .offset { IntOffset(leftPx().roundToInt(), 0) }
            .timelineWidthPx { (latestBarLeftPx() - leftPx()).coerceAtLeast(jointRadiusPx * 2f) }
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
    ) {
        val leftPx = leftPx()
        val y = size.height / 2f
        val stroke = Stroke(width = strokePx)
        line()?.dotCentersPx?.forEach { x ->
            drawCircle(dotColor, radius = dotRadiusPx - strokePx / 2f, center = Offset(x - leftPx, y), style = stroke)
        }
        if (chained) drawCircle(jointColor, radius = jointRadiusPx, center = Offset(jointRadiusPx, y))
    }
}

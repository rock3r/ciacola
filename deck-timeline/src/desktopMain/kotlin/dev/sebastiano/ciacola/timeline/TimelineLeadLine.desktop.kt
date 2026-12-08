package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import kotlin.math.roundToInt

/**
 * Binds a timeline bar's start to what it waits for ([TimelineBlockBar.leadAnchorMs]): a small dot at
 * [anchorPx] (the end of the animation it follows, or the start it shares before its delay) and a
 * thin line from there to the bar's left edge at [barLeftPx]. When the bar starts right at its anchor
 * only the dot shows, as a joint on the bar's edge. The line uses the muted info colour and the dot
 * the normal text colour, so the joint reads on the bars in both themes. It takes no input, so the
 * bar keeps its drags.
 */
@Composable
internal fun TimelineLeadLine(anchorPx: Float, barLeftPx: Float, modifier: Modifier = Modifier, testTag: String? = null) {
    val lineColor = JewelTheme.globalColors.text.info
    val dotColor = JewelTheme.globalColors.text.normal
    val density = LocalDensity.current
    val radiusPx = with(density) { 3.dp.toPx() }
    val lineStrokePx = with(density) { 1.dp.toPx() }
    val leftPx = anchorPx - radiusPx
    val widthPx = (barLeftPx - leftPx).coerceAtLeast(radiusPx * 2f)
    Canvas(
        modifier = modifier
            .offset { IntOffset(leftPx.roundToInt(), 0) }
            .width(with(density) { widthPx.toDp() })
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
    ) {
        val y = size.height / 2f
        if (size.width > radiusPx * 2f) {
            drawLine(lineColor, Offset(radiusPx, y), Offset(size.width, y), strokeWidth = lineStrokePx)
        }
        drawCircle(dotColor, radius = radiusPx, center = Offset(radiusPx, y))
    }
}

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.intui.standalone.styling.Slim
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.styling.ButtonMetrics
import org.jetbrains.jewel.ui.component.styling.ButtonStyle
import org.jetbrains.jewel.ui.component.styling.SegmentedControlButtonMetrics
import org.jetbrains.jewel.ui.component.styling.SegmentedControlButtonStyle
import org.jetbrains.jewel.ui.theme.outlinedButtonStyle
import org.jetbrains.jewel.ui.theme.segmentedControlButtonStyle
import org.jetbrains.jewel.ui.typography

/** Shared Studio control metrics: 24dp controls, 4dp radius, 11/12/13sp type scale. */
internal val STUDIO_CONTROL_HEIGHT: Dp = 24.dp
internal val STUDIO_CONTROL_SHAPE = RoundedCornerShape(4.dp)

@Composable
internal fun studioCaptionStyle(): TextStyle = JewelTheme.typography.regular.copy(fontSize = 11.sp)

@Composable
internal fun studioLabelStyle(): TextStyle = JewelTheme.typography.regular.copy(fontSize = 12.sp)

@Composable
internal fun studioTitleStyle(): TextStyle =
    JewelTheme.typography.regular.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold)

/** Accent shared by selection everywhere in the timeline (Jewel focus outline colour). */
@Composable
internal fun studioAccentColor(): Color = JewelTheme.globalColors.outlines.focused

/**
 * Hover tint for the timeline's hand-drawn clickable surfaces (rows, chips, ticks). They click with
 * `indication = null`, never Compose's default Material ripple, and show this tint on hover instead,
 * like Jewel's list items.
 */
@Composable
internal fun timelineHoverTint(): Color = studioAccentColor().copy(alpha = 0.10f)

/**
 * A secondary command in an inspector or timeline pane: a stock Jewel [OutlinedButton] in Jewel's
 * slim metrics, so it is as tall as the 24 dp inspector rows around it (#152). [editsDeck] is
 * `false` for a command that only navigates or changes the view, which stays usable on a read-only
 * deck; a command that edits the deck is disabled there.
 */
@Composable
internal fun CompactTextButton(
    label: String,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    editsDeck: Boolean = true,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled && (!editsDeck || LocalInspectorEnabled.current),
        style = rememberSlimOutlinedButtonStyle(),
        textStyle = studioLabelStyle(),
        modifier = modifier.testTag(tag),
    ) {
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The theme's outlined button style in Jewel's stock slim metrics (24 dp tall, 60 dp minimum width).
 * Only the metrics change; the colours and focus outline stay the theme's own.
 */
@Composable
internal fun rememberSlimOutlinedButtonStyle(): ButtonStyle {
    val base = JewelTheme.outlinedButtonStyle
    return remember(base) {
        ButtonStyle(
            colors = base.colors,
            metrics = ButtonMetrics.Slim.outlined(focusOutlineExpand = base.metrics.focusOutlineExpand),
            focusOutlineAlignment = base.focusOutlineAlignment,
        )
    }
}

/** Jewel's own segmented style with tighter segments, so a segmented row fits the narrowest pane. */
@Composable
internal fun rememberCompactSegmentedStyle(): SegmentedControlButtonStyle {
    val baseStyle = JewelTheme.segmentedControlButtonStyle
    return remember(baseStyle) {
        val padding = baseStyle.metrics.segmentedButtonPadding
        SegmentedControlButtonStyle(
            colors = baseStyle.colors,
            metrics = SegmentedControlButtonMetrics(
                cornerSize = baseStyle.metrics.cornerSize,
                segmentedButtonPadding = PaddingValues(
                    start = 8.dp,
                    top = padding.calculateTopPadding(),
                    end = 8.dp,
                    bottom = padding.calculateBottomPadding(),
                ),
                minSize = baseStyle.metrics.minSize,
                borderWidth = baseStyle.metrics.borderWidth,
            ),
        )
    }
}

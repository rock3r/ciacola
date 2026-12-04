package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.rememberInspectorSectionExpanded
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.styling.SegmentedControlButtonMetrics
import org.jetbrains.jewel.ui.component.styling.SegmentedControlButtonStyle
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
 * Selection chip/segment: tinted fill + 1dp accent border when selected (never a solid primary
 * button fill), 1dp neutral border otherwise. 24dp tall, 4dp radius.
 */
@Composable
internal fun CompactToggleChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** `false` for chips that only navigate or change the view, which stay usable on a read-only deck. */
    editsDeck: Boolean = true,
) {
    val isEnabled = enabled && (!editsDeck || LocalInspectorEnabled.current)
    val colors = JewelTheme.globalColors
    val accent = studioAccentColor()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier = modifier
            .height(STUDIO_CONTROL_HEIGHT)
            .clip(STUDIO_CONTROL_SHAPE)
            .background(
                when {
                    selected -> accent.copy(alpha = 0.16f)
                    hovered && isEnabled -> timelineHoverTint()
                    else -> Color.Transparent
                },
            )
            .border(1.dp, if (selected) accent else colors.borders.normal, STUDIO_CONTROL_SHAPE)
            .clickable(interactionSource = interaction, indication = null, enabled = isEnabled, onClick = onClick)
            .padding(horizontal = 8.dp)
            .semantics { contentDescription = if (selected) "$label (selected)" else label }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = studioLabelStyle(),
            color = if (isEnabled) colors.text.normal else colors.text.disabled,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Neutral 24dp text button with a 1dp border and 4dp radius. */
@Composable
internal fun CompactTextButton(
    label: String,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    editsDeck: Boolean = true,
) = CompactToggleChip(
    label = label,
    selected = false,
    onClick = onClick,
    tag = tag,
    modifier = modifier,
    enabled = enabled,
    editsDeck = editsDeck,
)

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

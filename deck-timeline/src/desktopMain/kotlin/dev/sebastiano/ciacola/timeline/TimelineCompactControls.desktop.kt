package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
 * Flat collapsible section matching the `Design` inspector: 1dp rule above, 24dp header with a
 * chevron and 13sp semibold title, optional trailing actions (e.g. an overflow `…` menu).
 */
@Composable
internal fun TimelineFlatSection(
    title: String,
    tag: String,
    initiallyExpanded: Boolean = true,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    // Kept by section id in the host's shared state, the same store the Design tab uses.
    var expanded by rememberInspectorSectionExpanded("ciacola-animate-section-$tag", initiallyExpanded)
    val colors = JewelTheme.globalColors
    Column(modifier = Modifier.fillMaxWidth().testTag("ciacola-animate-section-$tag")) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.borders.normal))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(STUDIO_CONTROL_HEIGHT + 4.dp)
                .clickable { expanded = !expanded }
                .testTag("ciacola-animate-section-header-$tag"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(if (expanded) "▾" else "▸", style = studioCaptionStyle(), color = colors.text.normal)
            Text(
                text = title,
                style = studioTitleStyle(),
                color = colors.text.normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            trailing?.invoke(this)
        }
        if (expanded) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                content()
            }
        }
    }
}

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
    Box(
        modifier = modifier
            .height(STUDIO_CONTROL_HEIGHT)
            .clip(STUDIO_CONTROL_SHAPE)
            .background(if (selected) accent.copy(alpha = 0.16f) else Color.Transparent)
            .border(1.dp, if (selected) accent else colors.borders.normal, STUDIO_CONTROL_SHAPE)
            .clickable(enabled = isEnabled, onClick = onClick)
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

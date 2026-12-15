package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** The accessible name of the auto-reverse icon. */
internal const val AUTO_REVERSE_LABEL = "Auto-reverse"

/** The accessible name of the manual stagger override icon. */
internal const val MANUAL_OVERRIDE_LABEL = "Manual stagger override"

/** The accessible name of the loop icon. */
internal const val LOOP_LABEL = "Loop"

/**
 * Marks an emphasis bar that plays back to its start after each pass. It is the IDE's two-way arrow
 * icon, not a text glyph, and carries its name for screen readers (#201).
 */
@Composable
internal fun TimelineAutoReverseIcon(modifier: Modifier = Modifier, testTag: String? = null) {
    Icon(
        key = AllIconsKeys.Diff.ArrowLeftRight,
        contentDescription = AUTO_REVERSE_LABEL,
        modifier = modifier.size(12.dp).then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
    )
}

/**
 * Marks a track whose stagger was placed by hand. It is the IDE's edit icon, not an `M` badge, and
 * carries its name for screen readers (#201).
 */
@Composable
internal fun TimelineManualOverrideIcon(trackId: String) {
    Icon(
        key = AllIconsKeys.Actions.Edit,
        contentDescription = MANUAL_OVERRIDE_LABEL,
        modifier = Modifier.size(14.dp).testTag("ciacola-track-manual-badge-$trackId"),
    )
}

/**
 * Marks the loop row in an opened loop's timeline. It is the IDE's refresh arrow, not a `⟳` text
 * glyph, and carries its name for screen readers (#201).
 */
@Composable
internal fun TimelineLoopIcon(modifier: Modifier = Modifier) {
    Icon(
        key = AllIconsKeys.Actions.Refresh,
        contentDescription = LOOP_LABEL,
        modifier = modifier.size(14.dp).testTag("ciacola-subcomp-track-loop-icon"),
    )
}

/** A bar tooltip: the label, an auto-reverse line when [autoReverse] is set, then [detail]. */
@Composable
internal fun TimelineBarTooltipContent(label: String, autoReverse: Boolean, detail: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label)
        if (autoReverse) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TimelineAutoReverseIcon()
                Text(AUTO_REVERSE_LABEL)
            }
        }
        Text(detail)
    }
}

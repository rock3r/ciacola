package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.ui.studioHoverFill
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltip
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography

/**
 * The App Bar's issues button: error, warning and (with Insights) insight counts, each after its
 * icon, or `Issues` before the deck has been checked. Its copy comes from [issuesBadgeCopy].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun IssuesBadgeButton(
    errorCount: Int,
    warningCount: Int,
    insightCount: Int?,
    audited: Boolean,
    copyInsightsError: String? = null,
    toggled: Boolean,
    compact: Boolean = false,
    onRestoreStageFocus: () -> Unit,
    onClick: () -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val activation = rememberPointerActivationTracker(onRestoreStageFocus)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val focusRingColor = rememberAccessibleFocusRingColor()
    val shape = RoundedCornerShape(4.dp)
    val bg = when {
        toggled -> globalColors.outlines.focused.copy(alpha = 0.16f)
        hovered -> studioHoverFill()
        else -> Color.Transparent
    }
    val hasCopyError = copyInsightsError != null
    val copy = issuesBadgeCopy(errorCount, warningCount, insightCount, audited, copyInsightsError, toggled)
    ShortcutTooltip(
        description = copy.tooltipTitle,
        // The shortcut only shows or hides the dock, so it is shown only where the click does the same.
        shortcut = if (audited) StudioKeymap.Default.shortcutText(StudioActions.Issues) else null,
        detail = copy.tooltipDetail,
    ) {
        Row(
            modifier = Modifier
                .height(26.dp)
                .clip(shape)
                .background(bg, shape)
                .accessibleFocusRing(focused, focusRingColor, cornerRadius = 4.dp)
                .trackPointerActivation(activation)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = { activation.run(onClick, onRestoreStageFocus, restoreBefore = false) },
                )
                .semantics {
                    contentDescription = copy.accessibleName
                    stateDescription = if (toggled) "Open" else "Closed"
                }
                .padding(horizontal = if (compact) 5.dp else 7.dp)
                .testTag("ciacola-app-bar-issues"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 4.dp),
        ) {
            if (audited) {
                IssueCountIcon(AllIconsKeys.General.Error, errorCount, "ciacola-app-bar-issues-errors-icon")
                Text(
                    text = errorCount.toString(),
                    style = JewelTheme.typography.regular.copy(fontFeatureSettings = "tnum"),
                    color = globalColors.text.normal,
                    modifier = Modifier.testTag("ciacola-app-bar-issues-errors"),
                )
                Text(text = "·", style = JewelTheme.typography.regular, color = globalColors.text.info)
                IssueCountIcon(AllIconsKeys.General.Warning, warningCount, "ciacola-app-bar-issues-warnings-icon")
                Text(
                    text = warningCount.toString(),
                    style = JewelTheme.typography.regular.copy(fontFeatureSettings = "tnum"),
                    color = globalColors.text.normal,
                    modifier = Modifier.testTag("ciacola-app-bar-issues-warnings"),
                )
                if (insightCount != null) {
                    Text(text = "·", style = JewelTheme.typography.regular, color = globalColors.text.info)
                    IssueCountIcon(
                        key = AllIconsKeys.General.ShowInfos,
                        count = if (hasCopyError) 1 else insightCount,
                        tag = "ciacola-app-bar-issues-insights-icon",
                    )
                    Text(
                        text = if (hasCopyError) "$insightCount!" else insightCount.toString(),
                        style = JewelTheme.typography.regular.copy(fontFeatureSettings = "tnum"),
                        color = if (hasCopyError) globalColors.text.error else globalColors.text.normal,
                        modifier = Modifier.testTag("ciacola-app-bar-issues-insights"),
                    )
                }
            } else {
                Icon(key = AllIconsKeys.General.InspectionsEye, contentDescription = null, modifier = Modifier.size(14.dp))
                Text(
                    text = ISSUES_BADGE_LABEL,
                    style = JewelTheme.typography.regular,
                    color = globalColors.text.normal,
                    modifier = Modifier.testTag("ciacola-app-bar-issues-unchecked"),
                )
            }
        }
    }
}

/**
 * Whether an issue icon for [count] items shows in its own alert colour. A zero count shows the icon
 * without colour, so a clean deck never looks like it has an alert (#516).
 */
internal fun issueIconIsColoured(count: Int): Boolean = count > 0

/** [key] in colour when [count] is above zero, otherwise with no colour (see [issueIconIsColoured]). */
@Composable
private fun IssueCountIcon(key: IconKey, count: Int, tag: String) {
    val coloured = issueIconIsColoured(count)
    Icon(
        key = key,
        contentDescription = null,
        modifier = Modifier.size(14.dp).testTag(tag).semantics { stateDescription = if (coloured) "Alert" else "Neutral" },
        colorFilter = if (coloured) null else NeutralIconColorFilter,
    )
}

/**
 * Draws an icon with no colour and at full opacity: the shape and its inner glyph stay, but a red or
 * yellow fill becomes grey, like the neutral icons around it.
 */
private val NeutralIconColorFilter by lazy { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) }

/** The badge's label before the deck has been checked: the same noun as the dock it opens (#190). */
internal const val ISSUES_BADGE_LABEL = "Issues"

/** The Issues badge's tooltip and accessible name. */
internal data class IssuesBadgeCopy(val tooltipTitle: String, val tooltipDetail: String, val accessibleName: String)

/**
 * The Issues badge's copy (#190). Before the first check, a click checks the deck and opens Issues,
 * and the tooltip says so. After a check, the tooltip spells out what each number counts.
 */
internal fun issuesBadgeCopy(
    errorCount: Int,
    warningCount: Int,
    insightCount: Int?,
    audited: Boolean,
    copyInsightsError: String?,
    open: Boolean,
): IssuesBadgeCopy {
    if (!audited) {
        return IssuesBadgeCopy(
            tooltipTitle = "Check deck",
            tooltipDetail = "Not checked yet. Click to check the whole deck and show the issues.",
            accessibleName = "Issues: not checked yet. Check deck",
        )
    }
    val counts = buildList {
        add(countOf(errorCount, "error"))
        add(countOf(warningCount, "warning"))
        if (insightCount != null) add(countOf(insightCount, "insight"))
    }.joinToString(", ")
    val detail = if (insightCount != null && copyInsightsError != null) "$counts. Copy check failed: $copyInsightsError" else counts
    return IssuesBadgeCopy(
        tooltipTitle = if (open) "Hide issues" else "Show issues",
        tooltipDetail = detail,
        accessibleName = "Issues: $detail",
    )
}

private fun countOf(count: Int, noun: String): String = if (count == 1) "1 $noun" else "$count ${noun}s"

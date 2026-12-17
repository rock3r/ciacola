package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltip
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.ToggleableIconButton
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography

/**
 * The App Bar's issues button: error, warning and (with Insights) insight counts, each after its
 * icon, or `Issues` before the deck has been checked. Its copy comes from [issuesBadgeCopy].
 *
 * It is a stock Jewel toolbar toggle (#152): on while the Issues dock is open. The counts are plain
 * icon-and-number pairs, like the IntelliJ inspection widget, with no pill and no `·` between them.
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
    item: AppBarItem? = null,
    onRestoreStageFocus: () -> Unit,
    onClick: () -> Unit,
) {
    val roving = LocalAppBarRoving.current
    val globalColors = JewelTheme.globalColors
    val activation = rememberPointerActivationTracker(onRestoreStageFocus)
    val hasCopyError = copyInsightsError != null
    val copy = issuesBadgeCopy(errorCount, warningCount, insightCount, audited, copyInsightsError, toggled)
    ShortcutTooltip(
        description = copy.tooltipTitle,
        // The shortcut only shows or hides the dock, so it is shown only where the click does the same.
        shortcut = if (audited) StudioKeymap.Default.shortcutText(StudioActions.Issues) else null,
        detail = copy.tooltipDetail,
    ) {
        ToggleableIconButton(
            value = toggled,
            onValueChange = {
                if (item != null) roving?.highlight(item)
                activation.run(onClick, onRestoreStageFocus, restoreBefore = false)
            },
            focusable = appBarItemFocusable(item),
            modifier = Modifier
                .appBarItem(item)
                .trackPointerActivation(activation)
                .height(AppBarButtonHeight)
                .semantics { contentDescription = copy.accessibleName }
                .testTag("ciacola-app-bar-issues")
                .clipDisabledFilter(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = if (compact) 1.dp else 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 4.dp),
            ) {
                if (audited) {
                    IssueCount(AllIconsKeys.General.Error, errorCount, errorCount.toString(), "ciacola-app-bar-issues-errors")
                    IssueCount(AllIconsKeys.General.Warning, warningCount, warningCount.toString(), "ciacola-app-bar-issues-warnings")
                    if (insightCount != null) {
                        IssueCount(
                            key = AllIconsKeys.General.ShowInfos,
                            count = if (hasCopyError) 1 else insightCount,
                            text = if (hasCopyError) "$insightCount!" else insightCount.toString(),
                            tag = "ciacola-app-bar-issues-insights",
                            textColor = if (hasCopyError) globalColors.text.error else Color.Unspecified,
                        )
                    }
                } else {
                    Icon(key = AllIconsKeys.General.InspectionsEye, contentDescription = null, modifier = Modifier.size(14.dp))
                    Text(
                        text = ISSUES_BADGE_LABEL,
                        style = JewelTheme.typography.regular,
                        modifier = Modifier.testTag("ciacola-app-bar-issues-unchecked"),
                    )
                }
            }
        }
    }
}

/** One count: its icon (tagged `$tag-icon`), then the number (tagged [tag]). Pairs are set apart by space. */
@Composable
private fun IssueCount(key: IconKey, count: Int, text: String, tag: String, textColor: Color = Color.Unspecified) {
    Row(
        modifier = Modifier.padding(end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        IssueCountIcon(key, count, "$tag-icon")
        Text(
            text = text,
            style = JewelTheme.typography.regular.copy(fontFeatureSettings = "tnum"),
            color = textColor,
            modifier = Modifier.testTag(tag),
        )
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
            tooltipTitle = "Check Deck",
            tooltipDetail = "Not checked yet. Click to check the whole deck and show the issues.",
            accessibleName = "Issues: not checked yet. Check Deck",
        )
    }
    val counts = buildList {
        add(countOf(errorCount, "error"))
        add(countOf(warningCount, "warning"))
        if (insightCount != null) add(countOf(insightCount, "insight"))
    }.joinToString(", ")
    val detail = if (insightCount != null && copyInsightsError != null) "$counts. Copy check failed: $copyInsightsError" else counts
    return IssuesBadgeCopy(
        tooltipTitle = if (open) "Hide Issues" else "Show Issues",
        tooltipDetail = detail,
        accessibleName = "Issues: $detail",
    )
}

private fun countOf(count: Int, noun: String): String = if (count == 1) "1 $noun" else "$count ${noun}s"

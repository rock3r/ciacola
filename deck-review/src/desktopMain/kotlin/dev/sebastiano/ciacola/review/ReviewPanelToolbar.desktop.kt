@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.review

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rovingFocusItem
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.ToggleableIconActionButton
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** The controls of the Review panel's toolbar, in the order they appear. */
internal enum class ReviewToolbarItem(val label: String) {
    SendNow("Send now"),
    CopyPrompt("Copy prompt"),
    ClearApplied("Clear applied comments"),
    AgentSettings("Agent connection"),
}

/**
 * The Review panel's toolbar: Send now as the single primary button (only while something is
 * waiting to send), then icon actions for the rarer bulk commands and the agent settings toggle.
 *
 * The toolbar is one Tab stop. The arrow keys, `Home` and `End` move the highlight between its
 * controls, skipping a disabled one, and `Enter` or `Space` runs the highlighted control.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReviewToolbar(
    hasComments: Boolean,
    queuedCount: Int,
    appliedCount: Int,
    canSend: Boolean,
    hasQueuedItems: Boolean,
    agentSettingsShown: Boolean,
    agentStatus: String,
    onSendQueued: () -> Unit,
    onCopyPrompt: () -> Unit,
    onClearApplied: () -> Unit,
    onToggleAgentSettings: () -> Unit,
) {
    // A disabled Send now only competes with the comments, so it shows only when it can
    // send. Without a push command an agent collects from the queue instead, and without a
    // Conversation ID the error banner below says what to do.
    val items = buildList {
        if (canSend) add(ReviewToolbarItem.SendNow)
        if (hasComments) {
            add(ReviewToolbarItem.CopyPrompt)
            add(ReviewToolbarItem.ClearApplied)
        }
        add(ReviewToolbarItem.AgentSettings)
    }
    fun isEnabled(item: ReviewToolbarItem): Boolean = item != ReviewToolbarItem.ClearApplied || appliedCount > 0
    var copyRequests by remember { mutableIntStateOf(0) }
    fun run(item: ReviewToolbarItem) {
        when (item) {
            ReviewToolbarItem.SendNow -> onSendQueued()
            ReviewToolbarItem.CopyPrompt -> copyRequests++
            ReviewToolbarItem.ClearApplied -> onClearApplied()
            ReviewToolbarItem.AgentSettings -> onToggleAgentSettings()
        }
    }
    val roving = rememberRovingFocusState()
    val ring = rememberAccessibleFocusRingColor()
    fun Modifier.item(item: ReviewToolbarItem): Modifier = rovingFocusItem(roving, items.indexOf(item), ring)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .padding(horizontal = InspectorTokens.SectionHorizontalPadding)
            .rovingFocusGroup(
                state = roving,
                count = items.size,
                name = "Review toolbar",
                isItemEnabled = { isEnabled(items[it]) },
                itemKeys = items,
                itemLabel = { items[it].label },
            ) { index, _ -> run(items[index]) }
            .testTag("ciacola-review-toolbar"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (canSend) {
            Tooltip(tooltip = { Text("Send the $queuedCount waiting comment(s) to the agent now") }) {
                // The ring goes around the filled button, with a gap: drawn on the button, it would vanish into the fill.
                Box(Modifier.rovingFocusItem(roving, items.indexOf(ReviewToolbarItem.SendNow), ring, cornerRadius = 7.dp).padding(3.dp)) {
                    DefaultButton(
                        onClick = {
                            roving.current = items.indexOf(ReviewToolbarItem.SendNow)
                            onSendQueued()
                        },
                        modifier = Modifier.testTag("ciacola-review-send-queued"),
                    ) {
                        Text("Send now ($queuedCount)", style = inspectorBodyStyle())
                    }
                }
            }
        }
        Box(Modifier.weight(1f))
        if (hasComments) {
            CopyPromptForAgentButton(
                testTag = "ciacola-review-copy-all-prompt",
                tooltipText = if (hasQueuedItems) {
                    "Copy prompt for waiting comments"
                } else {
                    "Copy prompt for all comments"
                },
                onCopy = {
                    roving.current = items.indexOf(ReviewToolbarItem.CopyPrompt)
                    onCopyPrompt()
                },
                focusable = false,
                copyRequests = copyRequests,
                modifier = Modifier.item(ReviewToolbarItem.CopyPrompt),
            )
            val clearLabel = "Clear applied comments ($appliedCount)"
            IconActionButton(
                key = AllIconsKeys.Actions.GC,
                contentDescription = clearLabel,
                enabled = isEnabled(ReviewToolbarItem.ClearApplied),
                focusable = false,
                onClick = {
                    roving.current = items.indexOf(ReviewToolbarItem.ClearApplied)
                    onClearApplied()
                },
                modifier = Modifier.item(ReviewToolbarItem.ClearApplied).testTag("ciacola-review-clear-applied").clipDisabledFilter(),
                tooltip = { Text(clearLabel) },
            )
            Divider(Orientation.Vertical, Modifier.height(16.dp).padding(horizontal = 2.dp))
        }
        val settingsLabel = "Agent connection ($agentStatus)"
        ToggleableIconActionButton(
            key = AllIconsKeys.General.Settings,
            contentDescription = "Agent connection",
            value = agentSettingsShown,
            focusable = false,
            onValueChange = {
                roving.current = items.indexOf(ReviewToolbarItem.AgentSettings)
                onToggleAgentSettings()
            },
            modifier = Modifier.item(ReviewToolbarItem.AgentSettings).testTag("ciacola-review-agent-config-toggle").clipDisabledFilter(),
            tooltip = { Text(settingsLabel) },
        )
    }
}

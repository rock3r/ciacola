package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.review.REVIEW_AGENT_CONNECT_HINT
import dev.sebastiano.ciacola.review.ReviewAgentSnapshot
import dev.sebastiano.ciacola.review.ReviewAgentStatus
import dev.sebastiano.ciacola.review.explanation
import dev.sebastiano.ciacola.review.label
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.rememberReviewStatusPalette
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.ActionButton
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.ui.typography

/** What the agent status menu can do. A `null` action leaves its row out. */
class AgentStatusActions(
    /** Opens the request composer at the selection ([StudioWorkspaceController.askAgentAbout]). */
    val onAskAgent: (() -> Unit)? = null,
    /** Copies a prompt that gets a coding agent listening for this deck's requests. */
    val onCopySetupPrompt: (() -> Unit)? = null,
    /** Opens the review panel, where requests and their progress are listed. */
    val onOpenReviewPanel: (() -> Unit)? = null,
)

/** The tooltip's second line: what the status means, then what a click on the dot does. */
internal fun agentTooltipDetail(explanation: String, needsConnecting: Boolean, askAgentShortcut: String? = null): String =
    explanation + (if (needsConnecting) " Click to see how to connect one." else " Click for agent options.") +
        askAgentShortcut?.let { " Press $it to ask the agent." }.orEmpty()

/** Whether [status] means nobody is picking requests up right now, so the menu explains how to connect. */
internal fun agentNeedsConnecting(status: ReviewAgentStatus): Boolean =
    status is ReviewAgentStatus.NotSeen || status is ReviewAgentStatus.Away

/**
 * The App Bar's quiet agent status: only a dot. Hovering shows Jewel's tooltip, with the status
 * ("Agent listening", "Agent working on 1 request", "No agent, 1 waiting") as the title and the
 * explanation below it. A click opens a menu with Ask Agent…, the setup prompt and the review
 * panel. The dot never moves into `⋯`.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AgentStatusAppBarButton(
    agent: ReviewAgentSnapshot,
    mode: StudioMode,
    testTag: String,
    actions: AgentStatusActions,
) {
    val status = agent.status
    val label = agent.label()
    val explanation = agent.explanation()
    val needsConnecting = agentNeedsConnecting(status)
    var expanded by remember { mutableStateOf(false) }
    val roving = LocalAppBarRoving.current
    AppBarOpenRequests(AppBarItem.Agent) { expanded = true }
    Box {
        // The tooltip wraps the button, so the name and tag sit on the stock Jewel button itself:
        // Jewel draws its hover, press and focus, and Space or Enter opens the menu.
        Tooltip(
            tooltip = {
                ShortcutTooltipContent(
                    description = label,
                    shortcut = null,
                    detail = agentTooltipDetail(
                        explanation,
                        needsConnecting,
                        askAgentShortcut = actions.onAskAgent?.let { StudioKeymap.Default.shortcutText(StudioActions.AskAgent) },
                    ),
                )
            },
        ) {
            ActionButton(
                onClick = {
                    roving?.highlight(AppBarItem.Agent)
                    expanded = !expanded
                },
                focusable = appBarItemFocusable(AppBarItem.Agent),
                modifier = Modifier
                    .appBarItem(AppBarItem.Agent)
                    .semantics { contentDescription = "Agent status: $label" }
                    .then(if (testTag.isEmpty()) Modifier else Modifier.testTag(testTag))
                    .clipDisabledFilter(),
            ) {
                Box(Modifier.padding(2.dp), contentAlignment = Alignment.Center) {
                    AgentStatusDot(status, needsAttention = agent.requests.needsAttention > 0)
                }
            }
        }
        if (expanded) {
            HoldAppBarLayout()
            AgentStatusMenu(
                explanation = explanation,
                needsConnecting = needsConnecting,
                presenting = mode == StudioMode.Present,
                actions = actions,
                onDismiss = { expanded = false },
            )
        }
    }
}

@Composable
private fun AgentStatusMenu(
    explanation: String,
    needsConnecting: Boolean,
    presenting: Boolean,
    actions: AgentStatusActions,
    onDismiss: () -> Unit,
) {
    PopupMenu(
        onDismissRequest = {
            onDismiss()
            true
        },
        horizontalAlignment = Alignment.End,
        popupProperties = PopupProperties(focusable = true),
        modifier = Modifier.widthIn(min = 240.dp, max = 320.dp).testTag("ciacola-agent-status-menu"),
    ) {
        passiveItem {
            Text(
                text = explanation,
                style = JewelTheme.typography.regular,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp).testTag("ciacola-agent-status-explanation"),
            )
        }
        if (needsConnecting) {
            passiveItem {
                Text(
                    text = REVIEW_AGENT_CONNECT_HINT,
                    style = JewelTheme.typography.regular,
                    color = JewelTheme.globalColors.text.info,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
        separator()
        actions.onAskAgent?.let { onAskAgent ->
            selectableItem(
                selected = false,
                enabled = !presenting,
                keybinding = StudioKeymap.Default.shortcutText(StudioActions.AskAgent)?.let { setOf(it) },
                onClick = {
                    onDismiss()
                    onAskAgent()
                },
            ) {
                Text(StudioActions.AskAgent.title, modifier = Modifier.testTag("ciacola-agent-status-ask"))
            }
        }
        actions.onCopySetupPrompt?.let { onCopy ->
            selectableItem(
                selected = false,
                onClick = {
                    onDismiss()
                    onCopy()
                },
            ) {
                Text("Copy Agent Setup Prompt", modifier = Modifier.testTag("ciacola-agent-status-copy-setup"))
            }
        }
        actions.onOpenReviewPanel?.let { onOpen ->
            selectableItem(
                selected = false,
                enabled = !presenting, // The panel would open over the slide.
                keybinding = StudioKeymap.Default.shortcutText(StudioActions.ReviewPanel)?.let { setOf(it) },
                onClick = {
                    onDismiss()
                    onOpen()
                },
            ) {
                Text("Open Review Panel", modifier = Modifier.testTag("ciacola-agent-status-open-panel"))
            }
        }
    }
}

/**
 * Filled green while listening, filled blue while working, muted when away, hollow when never
 * seen, and the error colour while a request needs the author's attention.
 */
@Composable
private fun AgentStatusDot(status: ReviewAgentStatus, needsAttention: Boolean) {
    val palette = rememberReviewStatusPalette()
    val muted = JewelTheme.globalColors.text.info
    val fill = when {
        needsAttention -> palette.failed
        else -> agentDotFill(status, palette.applied, palette.applying, muted)
    }
    Box(
        Modifier
            .size(8.dp)
            .background(fill, CircleShape)
            .border(1.dp, if (fill == Color.Transparent) muted else fill, CircleShape)
            .testTag("ciacola-agent-status-dot"),
    )
}

private fun agentDotFill(status: ReviewAgentStatus, listening: Color, working: Color, muted: Color): Color =
    when (status) {
        is ReviewAgentStatus.Listening -> listening
        is ReviewAgentStatus.Working -> working
        is ReviewAgentStatus.Away -> muted
        ReviewAgentStatus.NotSeen -> Color.Transparent
    }

package dev.sebastiano.ciacola.review

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.ui.iconKey
import dev.sebastiano.ciacola.ui.labelText
import dev.sebastiano.ciacola.ui.rememberReviewStatusPalette
import dev.sebastiano.ciacola.ui.shortcut.primaryShortcutText
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.GroupHeader
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.IconButton
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.component.VerticallyScrollableContainer
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography

/** Plain-language instruction for leaving a review comment (Review mode needs no modifier). */
internal fun reviewCommentHint(reviewModeActive: Boolean): String = if (reviewModeActive) {
    "Click any element or press C / ${primaryShortcutText(Key.M)} to comment."
} else {
    "Switch to Review mode (F3), then click any element or press C / ${primaryShortcutText(Key.M)} to comment."
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReviewSidecarPanel(windowController: SlideReviewWindow) {
    val store = windowController.store
    val animatic = windowController.animatic
    val scope = rememberCoroutineScope()
    val globalColors = JewelTheme.globalColors
    val statusPalette = rememberReviewStatusPalette()

    val resolvedConv = store.resolveConversationId()
    val convIdState = rememberTextFieldState(initialText = resolvedConv.id)
    val convIdFocusRequester = remember { FocusRequester() }
    LaunchedEffect(store.config.conversationId) {
        val current = store.effectiveConversationId()
        if (current != convIdState.text.toString()) {
            convIdState.setTextAndPlaceCursorAtEnd(current)
        }
    }
    LaunchedEffect(windowController.highlightAgentConfigBanner) {
        if (windowController.highlightAgentConfigBanner) {
            runCatching { convIdFocusRequester.requestFocus() }
        }
    }

    // Claimed comments are with an agent, not waiting for one: counting them here would keep
    // Send Queued live, and the missing-Conversation-ID banner up, for work already under way.
    val queuedCount = store.comments.count {
        (it.status == ReviewCommentStatus.Queued || it.status == ReviewCommentStatus.Failed) &&
            it.id !in store.claimedIds
    }
    val hasApplied = store.comments.any { it.status == ReviewCommentStatus.Applied }
    val typedConvId = convIdState.text.toString().trim()
    val effectiveConvId = typedConvId.ifEmpty { resolvedConv.id }
    val isShowingAutoDetected = resolvedConv.isAutoDetected &&
        (typedConvId.isEmpty() || typedConvId == resolvedConv.id)
    var agentConfigExpanded by remember { mutableStateOf(false) }
    val showAgentConfigDetails = store.comments.isNotEmpty() ||
        windowController.highlightAgentConfigBanner ||
        agentConfigExpanded

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(globalColors.panelBackground)
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (ev.key == Key.F3) {
                    windowController.stageCoordinator.inspectModeEnabled =
                        !windowController.stageCoordinator.inspectModeEnabled
                    return@onPreviewKeyEvent true
                }
                val coordinator = windowController.stageCoordinator
                if (coordinator.inspectModeEnabled &&
                    coordinator.pendingSelection == null &&
                    coordinator.selectedPinCommentId == null &&
                    !coordinator.isExternalTextInputActiveProvider()
                ) {
                    val unmodifiedC = ev.key == Key.C &&
                        !ev.isCtrlPressed && !ev.isMetaPressed && !ev.isAltPressed && !ev.isShiftPressed
                    val primaryModM = ev.key == Key.M &&
                        (ev.isMetaPressed || ev.isCtrlPressed) && !ev.isAltPressed && !ev.isShiftPressed
                    if ((unmodifiedC || primaryModM) && coordinator.pinCommentAtCurrentTarget(scope)) {
                        return@onPreviewKeyEvent true
                    }
                }
                false
            },
    ) {
        if (showAgentConfigDetails) {
            // Compact, always-visible header bar when comments exist or Agent Configuration is expanded.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("ciacola-review-header-bar"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Target Agent Conversation ID",
                        style = JewelTheme.typography.small.copy(fontWeight = FontWeight.SemiBold),
                        color = globalColors.text.normal,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when {
                            isShowingAutoDetected -> {
                                Tooltip(
                                    tooltip = {
                                        Text(
                                            "Auto-populated from ${resolvedConv.sourceName} because .storyboard/review-config.json has a blank conversationId."
                                        )
                                    },
                                ) {
                                    Row(
                                        modifier = Modifier.testTag("ciacola-review-conv-autodetected-badge"),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            key = AllIconsKeys.General.GreenCheckmark,
                                            contentDescription = "Auto-detected Conversation ID",
                                            modifier = Modifier.size(12.dp),
                                        )
                                        Text(
                                            text = "Auto-detected (${resolvedConv.sourceName})",
                                            style = JewelTheme.typography.small,
                                            color = statusPalette.applied,
                                        )
                                    }
                                }
                            }

                            resolvedConv.source == ConversationIdSource.Config && typedConvId == resolvedConv.id -> {
                                Text(
                                    text = "Saved in review-config.json",
                                    style = JewelTheme.typography.small,
                                    color = globalColors.text.info,
                                    modifier = Modifier.testTag("ciacola-review-conv-saved-badge"),
                                )
                            }

                            // Only a problem if there is something to push with it; with no push
                            // command the queue is the path and nothing is misconfigured.
                            effectiveConvId.isBlank() && store.agentPushAvailable() -> {
                                Text(
                                    text = "Not configured",
                                    style = JewelTheme.typography.small,
                                    color = statusPalette.failed,
                                )
                            }
                        }
                        if (store.comments.isEmpty() && !windowController.highlightAgentConfigBanner) {
                            OutlinedButton(
                                onClick = { agentConfigExpanded = false },
                                modifier = Modifier.testTag("ciacola-review-agent-config-toggle"),
                            ) {
                                Text("Hide", style = JewelTheme.typography.small)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextField(
                        state = convIdState,
                        placeholder = { Text("Target Agent Conversation ID") },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(convIdFocusRequester)
                            .trackAuthoringTextInputFocus()
                            .testTag("ciacola-review-panel-conv-id-input"),
                    )
                    OutlinedButton(
                        onClick = {
                            store.saveConfig(
                                store.config.copy(conversationId = typedConvId)
                            )
                            if (typedConvId.isNotEmpty()) {
                                windowController.highlightAgentConfigBanner = false
                            }
                        },
                        modifier = Modifier.testTag("ciacola-review-panel-save-conv-button"),
                    ) {
                        Text("Save")
                    }
                }
            }

            Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Slide Review Feedback",
                    style = JewelTheme.typography.h2TextStyle,
                    color = globalColors.text.normal,
                    modifier = Modifier.weight(1f),
                )
                if (!showAgentConfigDetails) {
                    val cfgStatus = when {
                        isShowingAutoDetected -> "Auto-detected"
                        effectiveConvId.isNotBlank() -> "Configured"
                        else -> "Not set"
                    }
                    Tooltip(tooltip = { Text("Show Target Agent Conversation ID settings ($cfgStatus)") }) {
                        OutlinedButton(
                            onClick = { agentConfigExpanded = true },
                            modifier = Modifier.testTag("ciacola-review-agent-config-toggle"),
                        ) {
                            Text("Agent Configuration", style = JewelTheme.typography.small)
                        }
                    }
                }
            }
            InfoText(
                reviewCommentHint(windowController.stageCoordinator.inspectModeEnabled),
                modifier = Modifier.testTag("ciacola-review-comment-hint"),
            )

            // A missing Conversation ID only matters if something could be pushed with it.
            if (store.agentPushAvailable() &&
                effectiveConvId.isBlank() &&
                (queuedCount > 0 || windowController.highlightAgentConfigBanner)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, statusPalette.failed, RoundedCornerShape(6.dp))
                        .padding(10.dp)
                        .testTag("ciacola-review-missing-conv-banner"),
                ) {
                    Text(
                        text = "No Conversation ID configured. Paste your target agent's Conversation ID above and click Save (or Send Queued) to dispatch comments.",
                        style = JewelTheme.typography.small,
                        color = globalColors.text.error,
                    )
                }
            }

            if (store.comments.isNotEmpty()) {
                val pushAvailable = store.agentPushAvailable()
                val queuedItems = store.comments.filter {
                    (it.status == ReviewCommentStatus.Queued ||
                        it.status == ReviewCommentStatus.Failed) &&
                        it.id !in store.claimedIds
                }
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Tooltip(
                        tooltip = {
                            Text(
                                if (pushAvailable) {
                                    "Dispatch all queued and failed comments to target agent"
                                } else {
                                    "No push command is installed — an agent on :deck:reviewWait " +
                                        "collects these from the queue"
                                },
                            )
                        },
                    ) {
                        DefaultButton(
                            enabled = queuedCount > 0 && effectiveConvId.isNotBlank() && pushAvailable,
                            onClick = {
                                if (typedConvId.isNotEmpty() && typedConvId != store.config.conversationId) {
                                    store.saveConfig(store.config.copy(conversationId = typedConvId))
                                }
                                windowController.highlightAgentConfigBanner = false
                                scope.launch { store.flushQueued() }
                            },
                        ) {
                            Text("Send Queued ($queuedCount)")
                        }
                    }
                    CopyPromptForAgentButton(
                        enabled = store.comments.isNotEmpty(),
                        testTag = "ciacola-review-copy-all-prompt",
                        tooltipText = if (queuedItems.isNotEmpty()) {
                            "Copy prompt for all queued/failed comments to clipboard"
                        } else {
                            "Copy prompt for all comments to clipboard"
                        },
                        onCopy = {
                            val targetItems = queuedItems.ifEmpty { store.comments.toList() }
                            scope.launch { store.copyPromptToClipboardAsync(targetItems) }
                        },
                    )
                    Tooltip(tooltip = { Text("Remove all applied comments from the review feed") }) {
                        OutlinedButton(
                            enabled = hasApplied,
                            onClick = { store.clearAppliedComments() },
                        ) {
                            Text("Clear Applied")
                        }
                    }
                }
            }

            val lastTrashed = store.trashedComments.lastOrNull()
            if (lastTrashed != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, statusPalette.queued, RoundedCornerShape(6.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("ciacola-review-trash-restore-banner"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Discarded (${store.trashedComments.size}): “${lastTrashed.note}”",
                        style = JewelTheme.typography.small,
                        color = globalColors.text.normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Tooltip(tooltip = { Text("Restore the most recently discarded comment") }) {
                            OutlinedButton(
                                onClick = { store.restoreLastDeleted() },
                                modifier = Modifier.testTag("ciacola-review-restore-trash-button"),
                            ) {
                                Text("Undo", style = JewelTheme.typography.small)
                            }
                        }
                        Tooltip(tooltip = { Text("Dismiss undo notice") }) {
                            IconButton(
                                onClick = { store.dismissTrashItem(lastTrashed.id) },
                                modifier = Modifier.size(20.dp),
                            ) {
                                Icon(
                                    key = AllIconsKeys.General.Close,
                                    contentDescription = "Dismiss undo notice",
                                    modifier = Modifier.size(12.dp),
                                )
                            }
                        }
                    }
                }
            }

            GroupHeader("Slide comments (${store.comments.size})")

            if (store.comments.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    InfoText("No review comments yet. ${reviewCommentHint(windowController.stageCoordinator.inspectModeEnabled)}")
                }
            } else {
                val listState = rememberLazyListState()
                VerticallyScrollableContainer(
                    scrollState = listState,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(end = 10.dp)
                            .testTag("ciacola-review-comments-list"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(
                            items = store.comments,
                            key = { _, item -> item.id },
                            contentType = { _, _ -> "review-comment-card" },
                        ) { idx, item ->
                            ReviewCommentRowCard(
                                indexNumber = idx + 1,
                                item = item,
                                statusColor = statusPalette.colorFor(item.status),
                                agentConfigured = effectiveConvId.isNotBlank(),
                                pushAvailable = store.agentPushAvailable(),
                                delivering = item.id in store.deliveringIds,
                                claimed = item.id in store.claimedIds,
                                onReleaseClaim = { scope.launch { store.releaseClaim(item.id) } },
                                onJumpToSlide = {
                                    scope.launch {
                                        val target = Storyboard.Index(item.sceneIndex, item.frameIndex)
                                        if (target in animatic.storyboard.indices) {
                                            animatic.jumpTo(target)
                                        }
                                    }
                                },
                                onMarkApplied = {
                                    store.markCommentApplied(item.id)
                                },
                                onRetry = {
                                    if (typedConvId.isNotEmpty() && typedConvId != store.config.conversationId) {
                                        store.saveConfig(store.config.copy(conversationId = typedConvId))
                                    }
                                    scope.launch { store.retryComment(item.id) }
                                },
                                onConfigureAgent = {
                                    windowController.openForAgentConfiguration()
                                },
                                onCopyPrompt = {
                                    scope.launch { store.copyPromptToClipboardAsync(listOf(item)) }
                                },
                                onResolve = {
                                    store.deleteComment(item.id)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReviewCommentRowCard(
    indexNumber: Int,
    item: SlideReviewComment,
    statusColor: Color,
    agentConfigured: Boolean,
    pushAvailable: Boolean,
    delivering: Boolean,
    claimed: Boolean,
    onReleaseClaim: () -> Unit,
    onJumpToSlide: () -> Unit,
    onMarkApplied: () -> Unit,
    onRetry: () -> Unit,
    onConfigureAgent: () -> Unit,
    onCopyPrompt: () -> Unit,
    onResolve: () -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val statusPalette = rememberReviewStatusPalette()
    val cardShape = RoundedCornerShape(6.dp)
    var confirmDiscard by remember(item.id) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, globalColors.borders.normal, cardShape)
            .clickable(onClick = onJumpToSlide)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val scenePart = if (item.sceneTitle.isNotBlank()) {
                "Slide ${item.sceneIndex + 1} (${item.sceneTitle})"
            } else {
                "Slide ${item.sceneIndex + 1}"
            }
            Text(
                text = "#$indexNumber · $scenePart · Build ${item.frameIndex + 1} (${item.target.kind})",
                style = JewelTheme.typography.medium.copy(fontWeight = FontWeight.SemiBold),
                color = globalColors.text.normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    key = item.status.iconKey(),
                    contentDescription = item.status.labelText(delivering, claimed),
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = item.status.labelText(delivering, claimed),
                    style = JewelTheme.typography.small,
                    color = statusColor,
                )
            }
        }

        if (item.target.textSnippet.isNotBlank()) {
            Tooltip(tooltip = { Text(item.target.textSnippet) }) {
                Text(
                    text = "“${item.target.textSnippet}”",
                    style = JewelTheme.typography.small,
                    color = globalColors.text.info,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Text(
            text = item.note,
            style = JewelTheme.typography.regular,
            color = globalColors.text.normal,
        )

        val deliveryError = item.deliveryError
        if (!deliveryError.isNullOrBlank()) {
            Text(
                text = deliveryError,
                style = JewelTheme.typography.small,
                color = globalColors.text.error,
            )
        }

        if (item.resolution.isNotBlank()) {
            Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    // An agent reporting that it could not do something writes a resolution too.
                    // A green tick on that reads as done.
                    key = if (item.status == ReviewCommentStatus.Applied) {
                        AllIconsKeys.General.GreenCheckmark
                    } else {
                        AllIconsKeys.General.Information
                    },
                    contentDescription = "Resolution",
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = item.resolution,
                    style = JewelTheme.typography.small,
                    color = globalColors.text.info,
                )
            }
        }

        if (confirmDiscard) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, statusPalette.queued, RoundedCornerShape(4.dp))
                    .padding(6.dp)
                    .testTag("ciacola-review-card-discard-confirm-${item.id}"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Discard unapplied feedback?",
                    style = JewelTheme.typography.small,
                    color = globalColors.text.normal,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { confirmDiscard = false }) {
                        Text("Keep", style = JewelTheme.typography.small)
                    }
                    DefaultButton(
                        onClick = onResolve,
                        modifier = Modifier.testTag("ciacola-review-card-confirm-discard-${item.id}"),
                    ) {
                        Text("Discard", style = JewelTheme.typography.small)
                    }
                }
            }
        } else {
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                modifier = Modifier.fillMaxWidth().testTag("ciacola-review-card-actions-${item.id}"),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CopyPromptForAgentButton(
                    testTag = "ciacola-review-copy-prompt-${item.id}",
                    tooltipText = "Copy formatted agent prompt for this comment to clipboard",
                    label = "Copy",
                    onCopy = onCopyPrompt,
                )
                if (item.status != ReviewCommentStatus.Applied) {
                    Tooltip(tooltip = { Text("Mark this comment as applied") }) {
                        OutlinedButton(
                            onClick = onMarkApplied,
                            modifier = Modifier.testTag("ciacola-review-mark-applied-${item.id}"),
                        ) {
                            Text("Mark Applied", style = JewelTheme.typography.small)
                        }
                    }
                    if (claimed) {
                        Tooltip(tooltip = { Text("Hand this comment back to the queue for another agent") }) {
                            OutlinedButton(
                                onClick = onReleaseClaim,
                                modifier = Modifier.testTag("ciacola-review-release-${item.id}"),
                            ) {
                                Text("Release", style = JewelTheme.typography.small)
                            }
                        }
                    } else if (!pushAvailable) {
                        // See AnchoredSelectedPinPopup: no push command, so no Send to offer.
                    } else if (agentConfigured) {
                        val isQueued = item.status == ReviewCommentStatus.Queued
                        val label = if (isQueued) "Send Now" else "Retry Send"
                        val tip = if (isQueued) {
                            "Send this queued comment to agent"
                        } else {
                            "Retry dispatching this comment to agent"
                        }
                        Tooltip(tooltip = { Text(tip) }) {
                            OutlinedButton(
                                onClick = onRetry,
                                modifier = Modifier.testTag("ciacola-review-retry-${item.id}"),
                            ) {
                                Text(label, style = JewelTheme.typography.small)
                            }
                        }
                    } else {
                        Tooltip(tooltip = { Text("Configure Target Agent Conversation ID") }) {
                            OutlinedButton(
                                onClick = onConfigureAgent,
                                modifier = Modifier.testTag("ciacola-review-set-agent-${item.id}"),
                            ) {
                                Text("Set Agent…", style = JewelTheme.typography.small)
                            }
                        }
                    }
                }
                Tooltip(
                    tooltip = {
                        Text(
                            if (item.status == ReviewCommentStatus.Applied) {
                                "Resolve and remove this comment"
                            } else {
                                "Discard this unapplied comment (confirmation required)"
                            },
                        )
                    },
                ) {
                    OutlinedButton(
                        onClick = {
                            if (item.status == ReviewCommentStatus.Applied) {
                                onResolve()
                            } else {
                                confirmDiscard = true
                            }
                        },
                        modifier = Modifier.testTag("ciacola-review-resolve-${item.id}"),
                    ) {
                        Text("Resolve", style = JewelTheme.typography.small)
                    }
                }
            }
        }
    }
}

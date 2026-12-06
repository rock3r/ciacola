@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.review

import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.iconKey
import dev.sebastiano.ciacola.ui.inspectorAccent
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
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
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.IconButton
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.InlineErrorBanner
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.component.ToggleableIconActionButton
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.component.VerticalScrollbar
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography
import org.jetbrains.jewel.foundation.shortcut.shortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioActions

/** Plain-language instruction for leaving a review comment (Review mode needs no modifier). */
internal fun reviewCommentHint(reviewModeActive: Boolean): String = if (reviewModeActive) {
    "Click any element or press C / ${primaryShortcutText(Key.M)} to comment."
} else {
    "Switch to Review mode (F3), then click any element or press C / ${primaryShortcutText(Key.M)} to comment."
}

/**
 * The Review window: a toolbar with the one primary action (Send Queued) and icon actions, the
 * agent settings behind a toolbar toggle, the comment list, and a hint footer. Laid out like the
 * Linter's Issues list so both windows read as the same app.
 */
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
    val appliedCount = store.comments.count { it.status == ReviewCommentStatus.Applied }
    val pushAvailable = store.agentPushAvailable()
    val typedConvId = convIdState.text.toString().trim()
    val effectiveConvId = typedConvId.ifEmpty { resolvedConv.id }
    val isShowingAutoDetected = resolvedConv.isAutoDetected &&
        (typedConvId.isEmpty() || typedConvId == resolvedConv.id)
    var agentConfigExpanded by remember { mutableStateOf(false) }
    // The Conversation ID is setup, not content: it stays behind the toolbar toggle unless the
    // author asked for it or something was sent to configure it.
    val showAgentSettings = windowController.highlightAgentConfigBanner || agentConfigExpanded
    val hint = reviewCommentHint(windowController.stageCoordinator.inspectModeEnabled)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(globalColors.panelBackground)
            // F3 toggles Review inspect; with it on, C or ⌘M / Ctrl+M pins a comment at the selection.
            .shortcut(StudioActions.ReviewInspect) {
                windowController.stageCoordinator.inspectModeEnabled =
                    !windowController.stageCoordinator.inspectModeEnabled
            }
            .reviewPinCommentBinding(windowController.stageCoordinator, scope),
    ) {
        ReviewToolbar(
            hasComments = store.comments.isNotEmpty(),
            queuedCount = queuedCount,
            appliedCount = appliedCount,
            canSend = queuedCount > 0 && effectiveConvId.isNotBlank() && pushAvailable,
            hasQueuedItems = queuedCount > 0,
            agentSettingsShown = showAgentSettings,
            agentStatus = when {
                isShowingAutoDetected -> "auto-detected"
                effectiveConvId.isNotBlank() -> "configured"
                else -> "not set"
            },
            onSendQueued = {
                if (typedConvId.isNotEmpty() && typedConvId != store.config.conversationId) {
                    store.saveConfig(store.config.copy(conversationId = typedConvId))
                }
                windowController.highlightAgentConfigBanner = false
                scope.launch { store.flushQueued() }
            },
            onCopyPrompt = {
                val queuedItems = store.comments.filter {
                    (it.status == ReviewCommentStatus.Queued ||
                        it.status == ReviewCommentStatus.Failed) &&
                        it.id !in store.claimedIds
                }
                val targetItems = queuedItems.ifEmpty { store.comments.toList() }
                scope.launch { store.copyPromptToClipboardAsync(targetItems) }
            },
            onClearApplied = { store.clearAppliedComments() },
            onToggleAgentSettings = {
                if (showAgentSettings) {
                    agentConfigExpanded = false
                    windowController.highlightAgentConfigBanner = false
                } else {
                    agentConfigExpanded = true
                }
            },
        )
        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())

        if (showAgentSettings) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 8.dp)
                    .testTag("ciacola-review-header-bar"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Agent Conversation ID",
                        style = inspectorBodyStyle(),
                        fontWeight = FontWeight.SemiBold,
                        color = globalColors.text.normal,
                        modifier = Modifier.weight(1f),
                    )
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
                                        style = inspectorCaptionStyle(),
                                        color = globalColors.text.info,
                                    )
                                }
                            }
                        }

                        resolvedConv.source == ConversationIdSource.Config && typedConvId == resolvedConv.id -> {
                            Text(
                                text = "Saved in review-config.json",
                                style = inspectorCaptionStyle(),
                                color = globalColors.text.info,
                                modifier = Modifier.testTag("ciacola-review-conv-saved-badge"),
                            )
                        }

                        // Only a problem if there is something to push with it; with no push
                        // command the queue is the path and nothing is misconfigured.
                        effectiveConvId.isBlank() && pushAvailable -> {
                            Text(
                                text = "Not configured",
                                style = inspectorCaptionStyle(),
                                color = globalColors.text.error,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Code focuses this field after a click: keep ⌘A from showing touch handles (CMP-8946).
                    // It adds no layout node, so the field stays the Row's weighted child.
                    NoTouchSelectionHandles {
                        TextField(
                            state = convIdState,
                            placeholder = { Text("Paste the agent's Conversation ID") },
                            textStyle = inspectorBodyStyle(),
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(convIdFocusRequester)
                                .trackAuthoringTextInputFocus()
                                .testTag("ciacola-review-panel-conv-id-input"),
                        )
                    }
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
                        Text("Save", style = inspectorBodyStyle())
                    }
                }
            }

            Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
        }

        // A missing Conversation ID only matters if something could be pushed with it.
        if (pushAvailable &&
            effectiveConvId.isBlank() &&
            (queuedCount > 0 || windowController.highlightAgentConfigBanner)
        ) {
            InlineErrorBanner(
                text = "No Conversation ID configured. Set your agent's Conversation ID in the agent " +
                    "settings and click Save to send comments.",
                textStyle = inspectorBodyStyle(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 6.dp)
                    .testTag("ciacola-review-missing-conv-banner"),
                linkActions = if (!showAgentSettings) {
                    { action("Open Agent Settings") { agentConfigExpanded = true } }
                } else {
                    null
                },
            )
        }

        val lastTrashed = store.trashedComments.lastOrNull()
        if (lastTrashed != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 6.dp)
                    .border(1.dp, globalColors.borders.normal, RoundedCornerShape(InspectorTokens.Corner))
                    .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                    .testTag("ciacola-review-trash-restore-banner"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Discarded (${store.trashedComments.size}): “${lastTrashed.note}”",
                    style = inspectorBodyStyle(),
                    color = globalColors.text.normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Tooltip(tooltip = { Text("Restore the most recently discarded comment") }) {
                    OutlinedButton(
                        onClick = { store.restoreLastDeleted() },
                        modifier = Modifier.testTag("ciacola-review-restore-trash-button"),
                    ) {
                        Text("Undo", style = inspectorBodyStyle())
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

        if (store.comments.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 16.dp)
                    .testTag("ciacola-review-empty-state"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "No review comments yet",
                    style = inspectorBodyStyle().copy(fontSize = InspectorTokens.Title),
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = hint,
                    style = inspectorBodyStyle(),
                    color = globalColors.text.info,
                    modifier = Modifier.testTag("ciacola-review-comment-hint"),
                )
            }
        } else {
            GroupHeader(
                text = "Slide comments (${store.comments.size})",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = InspectorTokens.SectionHorizontalPadding, end = InspectorTokens.SectionHorizontalPadding, top = 8.dp, bottom = 4.dp),
            )
            val listState = rememberLazyListState()
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("ciacola-review-comments-list"),
                    contentPadding = PaddingValues(
                        start = InspectorTokens.SectionHorizontalPadding,
                        end = InspectorTokens.SectionHorizontalPadding,
                        top = 2.dp,
                        bottom = 8.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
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
                            pushAvailable = pushAvailable,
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
                VerticalScrollbar(
                    scrollState = listState,
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                )
            }
            Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
            Text(
                text = hint,
                style = inspectorCaptionStyle(),
                color = globalColors.text.info,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 6.dp)
                    .testTag("ciacola-review-comment-hint"),
            )
        }
    }
}

/**
 * The Review window's toolbar: Send Queued as the single primary button (only while something is
 * waiting to send), then icon actions for the rarer bulk commands and the agent settings toggle.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReviewToolbar(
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .padding(horizontal = InspectorTokens.SectionHorizontalPadding)
            .testTag("ciacola-review-toolbar"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // A disabled Send Queued only competes with the comments, so it shows only when it can
        // send. Without a push command an agent collects from the queue instead, and without a
        // Conversation ID the error banner below says what to do.
        if (canSend) {
            Tooltip(tooltip = { Text("Dispatch all queued and failed comments to target agent") }) {
                DefaultButton(
                    onClick = onSendQueued,
                    modifier = Modifier.testTag("ciacola-review-send-queued"),
                ) {
                    Text("Send Queued ($queuedCount)", style = inspectorBodyStyle())
                }
            }
        }
        Box(Modifier.weight(1f))
        if (hasComments) {
            CopyPromptForAgentButton(
                testTag = "ciacola-review-copy-all-prompt",
                tooltipText = if (hasQueuedItems) {
                    "Copy Prompt for Waiting Comments"
                } else {
                    "Copy Prompt for All Comments"
                },
                onCopy = onCopyPrompt,
            )
            val clearLabel = "Clear Applied Comments ($appliedCount)"
            IconActionButton(
                key = AllIconsKeys.Actions.GC,
                contentDescription = clearLabel,
                enabled = appliedCount > 0,
                onClick = onClearApplied,
                modifier = Modifier.testTag("ciacola-review-clear-applied"),
                tooltip = { Text(clearLabel) },
            )
            Divider(Orientation.Vertical, Modifier.height(16.dp).padding(horizontal = 2.dp))
        }
        val settingsLabel = "Agent Settings ($agentStatus)"
        ToggleableIconActionButton(
            key = AllIconsKeys.General.Settings,
            contentDescription = "Agent Settings",
            value = agentSettingsShown,
            onValueChange = { onToggleAgentSettings() },
            modifier = Modifier.testTag("ciacola-review-agent-config-toggle"),
            tooltip = { Text(settingsLabel) },
        )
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
    val shape = RoundedCornerShape(InspectorTokens.Corner)
    val accent = inspectorAccent()
    val rowInteraction = remember { MutableInteractionSource() }
    val hovered by rowInteraction.collectIsHoveredAsState()
    var confirmDiscard by remember(item.id) { mutableStateOf(false) }
    val statusLabel = item.status.labelText(delivering, claimed)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(shape)
            .border(1.dp, globalColors.borders.normal, shape)
            .hoverable(rowInteraction)
            .background(if (hovered) accent.copy(alpha = 0.06f) else Color.Transparent)
            .clickable(
                interactionSource = rowInteraction,
                indication = null,
                role = Role.Button,
                onClick = onJumpToSlide,
            )
            .testTag("ciacola-review-card-${item.id}"),
    ) {
        // Status stripe, as on the Linter's issue rows.
        Box(Modifier.width(3.dp).fillMaxHeight().background(statusColor))
        Column(
            modifier = Modifier.weight(1f).padding(start = 10.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Slide ${item.sceneIndex + 1}",
                    style = inspectorBodyStyle(),
                    fontWeight = FontWeight.SemiBold,
                    color = globalColors.text.normal,
                    maxLines = 1,
                )
                Text(
                    text = item.sceneTitle,
                    style = inspectorBodyStyle(),
                    color = globalColors.text.info,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.testTag("ciacola-review-card-status-${item.id}"),
                ) {
                    Icon(
                        key = item.status.iconKey(),
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = statusLabel,
                        style = inspectorCaptionStyle(),
                        color = statusColor,
                        maxLines = 1,
                    )
                }
            }

            val meta = buildString {
                append("#$indexNumber · Build ${item.frameIndex + 1} · ${item.target.kind}")
                if (item.target.textSnippet.isNotBlank()) append(" · “${item.target.textSnippet}”")
            }
            if (item.target.textSnippet.isNotBlank()) {
                Tooltip(tooltip = { Text(item.target.textSnippet) }) {
                    Text(
                        text = meta,
                        style = inspectorCaptionStyle(),
                        color = globalColors.text.info,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Text(
                    text = meta,
                    style = inspectorCaptionStyle(),
                    color = globalColors.text.info,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Text(
                text = item.note,
                style = JewelTheme.typography.regular,
                color = globalColors.text.normal,
                modifier = Modifier.padding(top = 2.dp),
            )

            val deliveryError = item.deliveryError
            if (!deliveryError.isNullOrBlank()) {
                Text(
                    text = deliveryError,
                    style = inspectorCaptionStyle(),
                    color = globalColors.text.error,
                )
            }

            if (item.resolution.isNotBlank()) {
                Row(
                    modifier = Modifier.padding(top = 2.dp),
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
                        modifier = Modifier.padding(top = 1.dp).size(13.dp),
                    )
                    Text(
                        text = item.resolution,
                        style = inspectorBodyStyle(),
                        color = globalColors.text.info,
                    )
                }
            }

            if (confirmDiscard) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .border(1.dp, statusPalette.queued, shape)
                        .padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                        .testTag("ciacola-review-card-discard-confirm-${item.id}"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Discard unapplied feedback?",
                        style = inspectorBodyStyle(),
                        color = globalColors.text.normal,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = { confirmDiscard = false }) {
                        Text("Keep", style = inspectorBodyStyle())
                    }
                    DefaultButton(
                        onClick = onResolve,
                        modifier = Modifier.testTag("ciacola-review-card-confirm-discard-${item.id}"),
                    ) {
                        Text("Discard", style = inspectorBodyStyle())
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .testTag("ciacola-review-card-actions-${item.id}"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (item.status != ReviewCommentStatus.Applied) {
                        if (claimed) {
                            Tooltip(tooltip = { Text("Hand this comment back to the queue for another agent") }) {
                                OutlinedButton(
                                    onClick = onReleaseClaim,
                                    modifier = Modifier.testTag("ciacola-review-release-${item.id}"),
                                ) {
                                    Text("Release", style = inspectorBodyStyle())
                                }
                            }
                        } else if (!pushAvailable) {
                            // See AnchoredSelectedPinPopup: no push command, so no Send to offer.
                        } else if (item.status == ReviewCommentStatus.Applying) {
                            // Already with the agent: nothing to send or retry.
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
                                    Text(label, style = inspectorBodyStyle())
                                }
                            }
                        } else {
                            Tooltip(tooltip = { Text("Configure Target Agent Conversation ID") }) {
                                OutlinedButton(
                                    onClick = onConfigureAgent,
                                    modifier = Modifier.testTag("ciacola-review-set-agent-${item.id}"),
                                ) {
                                    Text("Set Agent…", style = inspectorBodyStyle())
                                }
                            }
                        }
                        Tooltip(tooltip = { Text("Mark this comment as applied") }) {
                            OutlinedButton(
                                onClick = onMarkApplied,
                                modifier = Modifier.testTag("ciacola-review-mark-applied-${item.id}"),
                            ) {
                                Text("Mark Applied", style = inspectorBodyStyle())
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
                            Text("Resolve", style = inspectorBodyStyle())
                        }
                    }
                    Box(Modifier.weight(1f))
                    IconActionButton(
                        key = AllIconsKeys.General.Locate,
                        contentDescription = "Go to Slide ${item.sceneIndex + 1}",
                        onClick = onJumpToSlide,
                        modifier = Modifier.testTag("ciacola-review-jump-${item.id}"),
                        tooltip = { Text("Go to Slide ${item.sceneIndex + 1}, Build ${item.frameIndex + 1}") },
                    )
                    CopyPromptForAgentButton(
                        testTag = "ciacola-review-copy-prompt-${item.id}",
                        tooltipText = "Copy Prompt for Agent",
                        onCopy = onCopyPrompt,
                    )
                }
            }
        }
    }
}

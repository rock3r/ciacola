@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.review

import dev.sebastiano.ciacola.ui.StudioVerticalScrollbar
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.clipDisabledFilter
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
import androidx.compose.foundation.focusable
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import dev.sebastiano.ciacola.ui.speedSearchTypingKeys
import dev.sebastiano.ciacola.ui.iconKey
import dev.sebastiano.ciacola.ui.inspectorAccent
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import dev.sebastiano.ciacola.ui.labelText
import dev.sebastiano.ciacola.ui.rememberReviewStatusPalette
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.GroupHeader
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.InlineErrorBanner
import org.jetbrains.jewel.ui.component.InlineInformationBanner
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.SpeedSearchArea
import org.jetbrains.jewel.ui.component.SpeedSearchState
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.rememberSpeedSearchState
import org.jetbrains.jewel.ui.component.styling.SearchMatchStyle
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.component.ToggleableIconActionButton
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.foundation.shortcut.shortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap

/** Plain-language instruction for leaving a review comment (Review mode needs no modifier). */
internal fun reviewCommentHint(reviewModeActive: Boolean): String {
    val pinKeys = StudioKeymap.Default.allShortcutsText(StudioActions.PinReviewComment)
    return if (reviewModeActive) {
        "Click any element or press $pinKeys to comment."
    } else {
        "${StudioKeymap.Default.labelWithShortcut("Switch to Review mode", StudioActions.SwitchReviewEdit)}, then click any element or press $pinKeys to comment."
    }
}

/**
 * The Review window: a toolbar with the one primary action (Send now) and icon actions, the
 * agent connection behind a toolbar toggle, the comment list, and a hint footer. Laid out like the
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
    // Send now live, and the missing-connection banner up, for work already under way.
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
            // F3 switches between Review and Edit; in Review, C or ⇧⌘M / Ctrl+Shift+M pins a comment at the selection.
            .shortcut(StudioActions.SwitchReviewEdit) { windowController.stageCoordinator.toggleInspectModeFromKeyboard() }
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
                        text = "Agent connection",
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
                                        "Auto-populated from ${resolvedConv.sourceName} because review-config.json has a blank conversationId."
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
                                        contentDescription = "Auto-detected conversation ID",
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
                            placeholder = { Text("Paste the agent's conversation ID") },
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
                text = "No agent connection. Paste the agent's conversation ID under Agent connection " +
                    "and click Save to send comments.",
                textStyle = inspectorBodyStyle(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 6.dp)
                    .testTag("ciacola-review-missing-conv-banner"),
                linkActions = if (!showAgentSettings) {
                    { action("Show agent connection") { agentConfigExpanded = true } }
                } else {
                    null
                },
            )
        }

        val lastTrashed = store.trashedComments.lastOrNull()
        if (lastTrashed != null) {
            // A stock Jewel inline banner (#214). Its actions read the store when clicked, because
            // Jewel 0.42 remembers banner actions from the first composition only.
            val discardedText = "Discarded (${store.trashedComments.size}): “${lastTrashed.note}”"
            InlineInformationBanner(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 6.dp)
                    .testTag("ciacola-review-trash-restore-banner"),
                linkActions = { action(TRASH_UNDO_LABEL) { store.restoreLastDeleted() } },
                iconActions = {
                    iconAction(AllIconsKeys.General.Close, TRASH_DISMISS_LABEL, TRASH_DISMISS_LABEL) {
                        store.trashedComments.lastOrNull()?.let { store.dismissTrashItem(it.id) }
                    }
                },
                textStyle = inspectorBodyStyle(),
            ) {
                Tooltip(tooltip = { Text("$discardedText\n$TRASH_UNDO_DETAIL") }) {
                    Text(text = discardedText, style = inspectorBodyStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            // Jewel speed search (#240): typing while the list has focus filters the comments to
            // those whose note matches and highlights the matches. The first Esc clears it.
            val speedSearch = rememberSpeedSearchState()
            // Jewel opens the search field just above the list, over this header's row. While it
            // shows, the header keeps its space but draws nothing, so the field replaces it cleanly.
            Box(
                Modifier
                    .fillMaxWidth()
                    .testTag("ciacola-review-comments-header")
                    .then(if (speedSearch.isVisible) Modifier.alpha(0f) else Modifier),
            ) {
                GroupHeader(
                    text = "Slide comments (${store.comments.size})",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = InspectorTokens.SectionHorizontalPadding, end = InspectorTokens.SectionHorizontalPadding, top = 8.dp, bottom = 4.dp),
                )
            }
            val listState = rememberLazyListState()
            val listFocus = remember { FocusRequester() }
            val escapeLatch = remember { EscapeHoldLatch() }
            // The list itself takes focus only from code: after a click on a card, or while the
            // search shows. It is never a Tab stop of its own, so it needs no focus decoration;
            // the search field shows where typing goes.
            var listFocusAllowed by remember { mutableStateOf(false) }
            var listFocused by remember { mutableStateOf(false) }
            var focusInList by remember { mutableStateOf(false) }
            val focusList: () -> Unit = {
                listFocusAllowed = true
                scope.launch {
                    // Compose reads the new focus properties on the next frame, not at once.
                    withFrameNanos { }
                    runCatching { listFocus.requestFocus() }
                    // Focus events arrive after the request: check a frame later, so a request that
                    // did not land leaves no Tab stop behind.
                    withFrameNanos { }
                    if (!listFocused) listFocusAllowed = false
                }
            }
            ReviewCommentSpeedSearchSync(speedSearch, store.comments.map { it.note })
            LaunchedEffect(focusInList) { if (!focusInList) speedSearch.hideSearch() }
            // A card that the filter hides cannot keep focus: the list takes it while the search shows.
            LaunchedEffect(speedSearch.isVisible) {
                if (speedSearch.isVisible && !listFocused) focusList()
            }
            val shownComments = reviewCommentsMatchingSearch(store.comments, speedSearch)
            // Read here, not inside focusProperties: a change recomposes and updates the node.
            val canFocusList = listFocusAllowed
            SpeedSearchArea(state = speedSearch, modifier = Modifier.weight(1f).fillMaxWidth()) {
                val searchMatchStyle = this.searchMatchStyle
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .focusRequester(listFocus)
                        .onFocusChanged {
                            // Only a real loss of focus ends it: Compose also reports a change of
                            // the focus properties here, with the list not focused yet.
                            if (listFocused && !it.isFocused) listFocusAllowed = false
                            listFocused = it.isFocused
                            focusInList = it.hasFocus
                        }
                        .speedSearchTypingKeys(this@SpeedSearchArea, escapeLatch)
                        .semantics { contentDescription = "Slide comments" }
                        .focusProperties { canFocus = canFocusList }
                        .focusable()
                        .testTag("ciacola-review-comments-list"),
                    contentPadding = PaddingValues(
                        start = InspectorTokens.SectionHorizontalPadding,
                        end = InspectorTokens.SectionHorizontalPadding,
                        top = 2.dp,
                        bottom = 8.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (shownComments.isEmpty()) {
                        item(key = "no-match", contentType = "review-comment-no-match") {
                            Text(
                                text = "No comments match the search.",
                                style = inspectorBodyStyle(),
                                color = globalColors.text.info,
                                modifier = Modifier.testTag("ciacola-review-comments-no-match"),
                            )
                        }
                    }
                    items(
                        items = shownComments,
                        key = { it.value.id },
                        contentType = { "review-comment-card" },
                    ) { (idx, item) ->
                        ReviewCommentRowCard(
                            indexNumber = idx + 1,
                            item = item,
                            speedSearch = speedSearch,
                            searchMatchStyle = searchMatchStyle,
                            onFocusList = focusList,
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
                StudioVerticalScrollbar(listState)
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
 * The Review window's toolbar: Send now as the single primary button (only while something is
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
        // A disabled Send now only competes with the comments, so it shows only when it can
        // send. Without a push command an agent collects from the queue instead, and without a
        // Conversation ID the error banner below says what to do.
        if (canSend) {
            Tooltip(tooltip = { Text("Send the $queuedCount waiting comment(s) to the agent now") }) {
                DefaultButton(
                    onClick = onSendQueued,
                    modifier = Modifier.testTag("ciacola-review-send-queued"),
                ) {
                    Text("Send now ($queuedCount)", style = inspectorBodyStyle())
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
                onCopy = onCopyPrompt,
            )
            val clearLabel = "Clear applied comments ($appliedCount)"
            IconActionButton(
                key = AllIconsKeys.Actions.GC,
                contentDescription = clearLabel,
                enabled = appliedCount > 0,
                onClick = onClearApplied,
                modifier = Modifier.testTag("ciacola-review-clear-applied").clipDisabledFilter(),
                tooltip = { Text(clearLabel) },
            )
            Divider(Orientation.Vertical, Modifier.height(16.dp).padding(horizontal = 2.dp))
        }
        val settingsLabel = "Agent connection ($agentStatus)"
        ToggleableIconActionButton(
            key = AllIconsKeys.General.Settings,
            contentDescription = "Agent connection",
            value = agentSettingsShown,
            onValueChange = { onToggleAgentSettings() },
            modifier = Modifier.testTag("ciacola-review-agent-config-toggle").clipDisabledFilter(),
            tooltip = { Text(settingsLabel) },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReviewCommentRowCard(
    indexNumber: Int,
    item: SlideReviewComment,
    speedSearch: SpeedSearchState,
    searchMatchStyle: SearchMatchStyle,
    onFocusList: () -> Unit,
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
                onClick = {
                    // A click gives the list focus, so typing next starts its speed search.
                    onFocusList()
                    onJumpToSlide()
                },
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

            val meta = reviewFeedTargetCaption(item, indexNumber)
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

            ReviewCommentNote(
                note = item.note,
                speedSearch = speedSearch,
                searchMatchStyle = searchMatchStyle,
                modifier = Modifier.testTag("ciacola-review-card-note-${item.id}"),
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
                // The same model as the pin popup: at most one button, for the obvious next step,
                // and the rest in More. The panel's toolbar already holds Send now for every
                // waiting comment, so a waiting card needs no button of its own.
                val actions = pinActionsFor(
                    status = item.status,
                    claimed = claimed,
                    pushAvailable = pushAvailable,
                    agentConfigured = agentConfigured,
                )
                val perform: (PinAction) -> Unit = { action ->
                    when (action) {
                        PinAction.Resolve -> onResolve()
                        PinAction.Retry, PinAction.SendNow, PinAction.SendAgain -> onRetry()
                        PinAction.SetAgent -> onConfigureAgent()
                        PinAction.TakeBack -> onReleaseClaim()
                        PinAction.MarkApplied -> onMarkApplied()
                        PinAction.Discard -> confirmDiscard = true
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .testTag("ciacola-review-card-actions-${item.id}"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val primary = actions.primary
                    if (primary != null) {
                        DefaultButton(
                            onClick = { perform(primary) },
                            modifier = Modifier.testTag(
                                if (primary == PinAction.Resolve) {
                                    "ciacola-review-resolve-${item.id}"
                                } else {
                                    "ciacola-review-retry-${item.id}"
                                },
                            ),
                        ) {
                            Text(primary.label, style = inspectorBodyStyle())
                        }
                    }
                    Box(Modifier.weight(1f))
                    IconActionButton(
                        key = AllIconsKeys.General.Locate,
                        contentDescription = "Go to slide ${item.sceneIndex + 1}",
                        onClick = onJumpToSlide,
                        modifier = Modifier.testTag("ciacola-review-jump-${item.id}").clipDisabledFilter(),
                        tooltip = { Text("Go to slide ${item.sceneIndex + 1}, build ${item.frameIndex + 1}") },
                    )
                    CopyPromptForAgentButton(
                        testTag = "ciacola-review-copy-prompt-${item.id}",
                        onCopy = onCopyPrompt,
                    )
                    if (actions.overflow.isNotEmpty()) {
                        ReviewActionsMenuButton(actions = actions.overflow, onAction = perform, tagSuffix = "-${item.id}")
                    }
                }
            }
        }
    }
}

internal const val TRASH_UNDO_LABEL = "Undo"
internal const val TRASH_DISMISS_LABEL = "Dismiss undo notice"
private const val TRASH_UNDO_DETAIL = "Undo restores the most recently discarded comment."

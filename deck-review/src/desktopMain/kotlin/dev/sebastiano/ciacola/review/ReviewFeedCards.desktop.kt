@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.review

import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.ExperimentalComposeUiApi
import dev.sebastiano.ciacola.document.DeckDisplayNames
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import dev.sebastiano.ciacola.ui.CiacolaContextMenuArea
import dev.sebastiano.ciacola.ui.LocalStudioMotion
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rovingFocusItem
import dev.sebastiano.ciacola.ui.studioScrollToItem
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import dev.sebastiano.ciacola.ui.accentInsensitiveMatcher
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
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.shortcut
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioKeyPresses
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import java.awt.Frame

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
 * The Review window: a toolbar with the one primary action (Send) and icon actions, the
 * agent connection behind a toolbar toggle, the comment list, and a hint footer. Laid out like the
 * Linter's Issues list so both windows read as the same app.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun ReviewSidecarPanel(windowController: SlideReviewWindow) {
    val store = windowController.store
    val animatic = windowController.animatic
    val scope = rememberCoroutineScope()
    val globalColors = JewelTheme.globalColors
    val statusPalette = rememberReviewStatusPalette()

    val resolvedConv = store.resolveConversationId()
    val convIdState = rememberConversationIdField(windowController)
    val convIdFocusRequester = remember { FocusRequester() }
    val panelWindow = LocalAwtWindow.current as? Frame
    DisposableEffect(windowController, panelWindow) {
        windowController.panelWindow = panelWindow
        onDispose { windowController.panelWindow = null }
    }
    LaunchedEffect(windowController.agentConfigRequests) {
        if (windowController.highlightAgentConfigBanner) {
            runCatching { convIdFocusRequester.requestFocus() }
        }
    }

    // Claimed comments are with an agent, not waiting for one: counting them here would keep
    // Send live, and the missing-connection banner up, for work already under way.
    val queuedCount = store.comments.count {
        (it.status == ReviewCommentStatus.Queued || it.status == ReviewCommentStatus.Failed) &&
            it.id !in store.claimedIds
    }
    val appliedCount = store.comments.count { it.status == ReviewCommentStatus.Applied }
    val pushAvailable = store.agentPushAvailable()
    val typedConvId = convIdState.text.toString().trim()
    val effectiveConvId = typedConvId.ifEmpty { resolvedConv.id }
    // Sending saves only an ID the author typed. A saved ID wins over the environment, so saving a
    // detected one would send the comments of every later session to this one's conversation.
    val editedConvId = typedConvId.takeIf { it.isNotEmpty() && it != resolvedConv.id }
    val isShowingAutoDetected = resolvedConv.isAutoDetected &&
        (typedConvId.isEmpty() || typedConvId == resolvedConv.id)
    // The Conversation ID is setup, not content: it stays behind the toolbar toggle unless the
    // author asked for it, typed an ID and did not save it, or something was sent to configure it.
    var agentConfigExpanded by remember { mutableStateOf(windowController.typedConversationId() != null) }
    val showAgentSettings = windowController.highlightAgentConfigBanner || agentConfigExpanded
    val keyPresses = LocalStudioKeyPresses.current
    val hint = reviewCommentHint(windowController.stageCoordinator.inspectModeEnabled)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(globalColors.panelBackground)
            // F3 switches between Review and Edit; in Review, C or ⇧⌘M / Ctrl+Shift+M pins a comment at the selection.
            // F3 closes this window, so its press must not go on in the Story window, which binds F3 too.
            .shortcut(StudioActions.SwitchReviewEdit, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                keyPresses?.spendCurrentPress()
                windowController.stageCoordinator.toggleInspectModeFromKeyboard()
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
                if (editedConvId != null) {
                    store.saveConfig(store.config.copy(conversationId = editedConvId))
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
                    fun saveConversationId() {
                        store.saveConfig(store.config.copy(conversationId = typedConvId))
                        if (typedConvId.isNotEmpty()) windowController.highlightAgentConfigBanner = false
                    }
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
                                // As when sending, a detected ID that the author did not type is not saved.
                                .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter))) {
                                    if (typedConvId != resolvedConv.id) saveConversationId()
                                }
                                .shortcut(
                                    StudioActions.Cancel,
                                    enabled = convIdState.text.toString() != resolvedConv.id,
                                    repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
                                ) { convIdState.setTextAndPlaceCursorAtEnd(resolvedConv.id) }
                                .testTag("ciacola-review-panel-conv-id-input"),
                        )
                    }
                    OutlinedButton(
                        onClick = ::saveConversationId,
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
                    { action("Show Agent Connection") { agentConfigExpanded = true } }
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
            val speedSearch = rememberSpeedSearchState(::accentInsensitiveMatcher)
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
                        .semantics { heading() }
                        .padding(start = InspectorTokens.SectionHorizontalPadding, end = InspectorTokens.SectionHorizontalPadding, top = 8.dp, bottom = 4.dp),
                )
            }
            val listState = rememberLazyListState()
            val escapeLatch = remember { EscapeHoldLatch() }
            // The list is one Tab stop with roving focus inside (#240): the arrows, Home and End move
            // the current comment, Enter does what a click on its card does, and Shift+F10 opens the
            // card's actions. Buttons inside the cards are not Tab stops of their own.
            val roving = rememberRovingFocusState()
            val clickFocus = remember { ReviewListClickFocus() }
            val ring = rememberAccessibleFocusRingColor()
            val menuRequest = remember { mutableStateOf<String?>(null) }
            val motion = LocalStudioMotion.current
            ReviewCommentSpeedSearchSync(speedSearch, store.comments.map { it.note })
            LaunchedEffect(roving.hasFocus) { if (!roving.hasFocus) speedSearch.hideSearch() }
            val shownComments = reviewCommentsMatchingSearch(store.comments, speedSearch)
            val shownKeys = shownComments.map { it.value.id }
            // A new search puts the current comment on the first match, so Enter opens it at once.
            LaunchedEffect(speedSearch.searchText) { if (speedSearch.searchText.isNotEmpty()) roving.current = 0 }
            RevealCurrentComment(roving, listState, motion)
            val jumpTo: (SlideReviewComment) -> Unit = { item ->
                scope.launch {
                    val target = windowController.stageIndexOf(item)
                    if (target != null && target in animatic.storyboard.indices) {
                        animatic.jumpTo(target)
                    }
                }
            }
            SpeedSearchArea(state = speedSearch, modifier = Modifier.weight(1f).fillMaxWidth()) {
                val searchMatchStyle = this.searchMatchStyle
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .focusRequester(clickFocus.requester)
                        .shortcut(StudioActions.ShowContextMenu, enabled = shownComments.isNotEmpty() && roving.hasFocus) {
                            val index = roving.current
                            val id = shownKeys.getOrNull(index) ?: return@shortcut
                            // A card out of view is not composed: bring it in, then it opens its menu.
                            scope.launch {
                                listState.studioScrollToItem(index, motion)
                                menuRequest.value = id
                            }
                        }
                        // Typing searches only while the list itself has focus, not a confirmation button in a card.
                        .speedSearchTypingKeys(this@SpeedSearchArea, escapeLatch) { roving.hasFocus }
                        .rovingFocusGroup(
                            state = roving,
                            // A search with no match leaves one item, the "no match" line, that
                            // nothing activates: the list keeps focus, so the search stays open.
                            count = shownComments.size.coerceAtLeast(1),
                            name = "Slide comments",
                            columns = 1,
                            startIndex = { clickFocus.takeClickedIndex() ?: 0 },
                            isItemEnabled = { it in shownComments.indices },
                            itemKeys = shownKeys,
                            itemLabel = { index ->
                                shownComments.getOrNull(index)
                                    ?.let { (idx, item) -> "Comment ${idx + 1}, slide ${windowController.slideNumberOf(item)}" }
                                    ?: "No comments match the search"
                            },
                        ) { index, _ ->
                            shownComments.getOrNull(index)?.let { jumpTo(it.value) }
                        }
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
                    itemsIndexed(
                        items = shownComments,
                        key = { _, shown -> shown.value.id },
                        contentType = { _, _ -> "review-comment-card" },
                    ) { position, (idx, item) ->
                        val isCurrent by remember(roving, position) {
                            derivedStateOf { roving.hasFocus && roving.current == position }
                        }
                        ReviewCommentRowCard(
                            indexNumber = idx + 1,
                            item = item,
                            slideNumber = windowController.slideNumberOf(item),
                            stepNumber = windowController.stepNumberOf(item),
                            canGoToSlide = windowController.canGoTo(item),
                            speedSearch = speedSearch,
                            searchMatchStyle = searchMatchStyle,
                            itemModifier = Modifier.rovingFocusItem(isCurrent, ring, cornerRadius = InspectorTokens.Corner),
                            onFocusList = { clickFocus.focusItem(position, roving) },
                            menuRequest = menuRequest,
                            statusColor = statusPalette.colorFor(item.status),
                            agentConfigured = effectiveConvId.isNotBlank(),
                            pushAvailable = pushAvailable,
                            delivering = item.id in store.deliveringIds,
                            claimed = item.id in store.claimedIds,
                            onReleaseClaim = { scope.launch { store.releaseClaim(item.id) } },
                            onJumpToSlide = { jumpTo(item) },
                            onMarkApplied = {
                                store.markCommentApplied(item.id)
                            },
                            onRetry = {
                                if (editedConvId != null) {
                                    store.saveConfig(store.config.copy(conversationId = editedConvId))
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReviewCommentRowCard(
    indexNumber: Int,
    item: SlideReviewComment,
    slideNumber: Int,
    stepNumber: Int,
    canGoToSlide: Boolean,
    speedSearch: SpeedSearchState,
    searchMatchStyle: SearchMatchStyle,
    itemModifier: Modifier,
    onFocusList: () -> Unit,
    menuRequest: MutableState<String?>,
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
    val discardConfirmation = remember(item.id) { DiscardConfirmation() }
    val isApplied = item.status == ReviewCommentStatus.Applied
    CloseDiscardConfirmationWhenApplied(discardConfirmation, isApplied, onFocusList)
    val statusLabel = item.status.labelText(delivering, claimed)
    // The same model as the pin popup: at most one button, for the obvious next step, and the rest
    // in More. The panel's toolbar already holds Send for every waiting comment, so a waiting
    // card needs no button of its own.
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
            PinAction.Discard -> discardConfirmation.isOpen = true
        }
    }
    // The card's buttons are not Tab stops (the list is one): its menu offers every action, on a
    // right-click or on Shift+F10 while the card is the current one.
    val menuState = remember(item.id) { ContextMenuState() }
    OpenCardMenuOnRequest(item.id, menuRequest, menuState)
    val menuEntries = reviewCardMenuEntries(item, slideNumber, canGoToSlide, actions, onJumpToSlide, onCopyPrompt, perform)

    CiacolaContextMenuArea(state = menuState, entries = menuEntries) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .clip(shape)
                .border(1.dp, globalColors.borders.normal, shape)
                .hoverable(rowInteraction)
                .background(if (hovered) accent.copy(alpha = 0.06f) else Color.Transparent)
                .then(itemModifier)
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
                        text = "Slide $slideNumber",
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

                val meta = reviewFeedTargetCaption(item, indexNumber, stepNumber)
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

                if (discardConfirmation.isOpen && !isApplied) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { discardConfirmation.hasFocus = it.hasFocus }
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
                        // The confirmation takes the keyboard while it shows: Tab moves between its two
                        // buttons, and either one gives the keyboard back to the list.
                        val keepFocus = remember { FocusRequester() }
                        LaunchedEffect(Unit) { runCatching { keepFocus.requestFocus() } }
                        OutlinedButton(
                            onClick = {
                                discardConfirmation.isOpen = false
                                onFocusList()
                            },
                            modifier = Modifier.focusRequester(keepFocus).testTag("ciacola-review-card-keep-${item.id}"),
                        ) {
                            Text("Keep", style = inspectorBodyStyle())
                        }
                        DefaultButton(
                            onClick = {
                                onFocusList()
                                onResolve()
                            },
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
                        val primary = actions.primary
                        if (primary != null) {
                            DefaultButton(
                                onClick = { perform(primary) },
                                modifier = Modifier.focusProperties { canFocus = false }.testTag(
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
                            contentDescription = "Go to slide $slideNumber",
                            enabled = canGoToSlide,
                            onClick = onJumpToSlide,
                            modifier = Modifier.focusProperties { canFocus = false }.testTag("ciacola-review-jump-${item.id}").clipDisabledFilter(),
                            tooltip = {
                                Text(
                                    if (canGoToSlide) {
                                        "Go to slide $slideNumber, ${DeckDisplayNames.beatDisplayName(stepNumber - 1)}"
                                    } else {
                                        "The deck does not show this comment's slide now"
                                    },
                                )
                            },
                        )
                        CopyPromptForAgentButton(
                            testTag = "ciacola-review-copy-prompt-${item.id}",
                            onCopy = onCopyPrompt,
                            modifier = Modifier.focusProperties { canFocus = false },
                        )
                        if (actions.overflow.isNotEmpty()) {
                            ReviewActionsMenuButton(
                                actions = actions.overflow,
                                onAction = perform,
                                tagSuffix = "-${item.id}",
                                modifier = Modifier.focusProperties { canFocus = false },
                            )
                        }
                    }
                }
            }
        }
    }
}

internal const val TRASH_UNDO_LABEL = "Undo"
internal const val TRASH_DISMISS_LABEL = "Dismiss undo notice"
private const val TRASH_UNDO_DETAIL = "Undo restores the most recently discarded comment."

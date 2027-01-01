@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.review

import dev.sebastiano.ciacola.document.beatDisplayName
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.fallbackFocusTarget
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.ui.DismissOnOwnerWindowClick
import dev.sebastiano.ciacola.ui.FallbackFocusTarget
import dev.sebastiano.ciacola.ui.FocusPopupWindowOnOpen
import dev.sebastiano.ciacola.ui.LineFeedsOnly
import dev.sebastiano.ciacola.ui.LocalHostWindowDensity
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.ReviewStatusPalette
import dev.sebastiano.ciacola.ui.iconKey
import dev.sebastiano.ciacola.ui.labelText
import dev.sebastiano.ciacola.ui.popupsUseNativeWindows
import dev.sebastiano.ciacola.ui.rememberReviewStatusPalette
import dev.sebastiano.ciacola.ui.multiLineTextFieldTabKeys
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import java.time.Instant
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.IconButton
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextArea
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.shortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.saveEditShortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot

/**
 * Anchored Jewel [PopupContainer] for composing a new slide review comment at the clicked point.
 *
 * Uses its own focusable popup layer so keyboard typing and `Esc` dismissal never collide with
 * Storyboard's stage navigation or overview shortcuts.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AnchoredCommentComposerPopup(
    pending: PendingReviewSelection,
    store: ReviewCommentStore,
    themePresetName: String,
    outerBoundsInRoot: Rect?,
    stageBoundsInRoot: Rect?,
    noteState: TextFieldState = rememberTextFieldState(),
    convIdState: TextFieldState = rememberTextFieldState(),
    deckId: String? = null,
    deckFilePath: String? = null,
    slideId: String? = null,
    onDismiss: (fromEscapeKey: Boolean) -> Unit,
    onSubmit: (SlideReviewComment, Boolean, ByteArray?) -> Unit,
    entryPoint: ReviewComposerEntryPoint = ReviewComposerEntryPoint.Unknown,
    slideDensity: Float? = null,
) {
    val density = LocalDensity.current
    val gapPx = with(density) { 12.dp.toPx() }
    val marginPx = with(density) { 8.dp.toPx() }
    val defaultPopupSize = with(density) { Size(336.dp.toPx(), 290.dp.toPx()) }
    var popupSizePx by remember(pending) { mutableStateOf(defaultPopupSize) }

    val clickPointPx = stagePointToOuterOffsetPx(
        stageX = pending.stageX,
        stageY = pending.stageY,
        stageFormatSize = pending.stageFormatSize,
        outerBoundsInRoot = outerBoundsInRoot,
        stageBoundsInRoot = stageBoundsInRoot,
    )
    val targetRectInOuter = stageRectToOuterRect(
        stageRect = pending.selectionBounds ?: pending.target.bounds,
        fallbackClickPx = clickPointPx,
        stageFormatSize = pending.stageFormatSize,
        outerBoundsInRoot = outerBoundsInRoot,
        stageBoundsInRoot = stageBoundsInRoot,
    )
    // Asked from a timeline bar or tick: open next to it, not next to the element on stage.
    val windowInfo = LocalWindowInfo.current
    val windowSizePx = Size(windowInfo.containerSize.width.toFloat(), windowInfo.containerSize.height.toFloat())
    val timelineAnchor = timelineAnchorInRoot(pending, windowInfo, windowSizePx)
    val anchorPx = if (timelineAnchor != null && outerBoundsInRoot != null) {
        timelinePopupOffsetInOverlay(timelineAnchor, outerBoundsInRoot, popupSizePx, windowSizePx, gapPx, marginPx)
    } else if (outerBoundsInRoot != null && stageBoundsInRoot != null) {
        computePopupOffsetOutsideTarget(
            targetRectInOuter = targetRectInOuter,
            clickPointInOuter = clickPointPx,
            popupSizePx = popupSizePx,
            windowSizePx = Size(outerBoundsInRoot.width, outerBoundsInRoot.height),
            gapPx = gapPx,
            marginPx = marginPx,
        )
    } else {
        clickPointPx
    }

    // Logging only: one line each time the anchor lands in the top-left corner through a fallback.
    val windowDensity = LocalHostWindowDensity.current?.density ?: density.density
    val anchorFallback = ReviewPopupAnchorLog.fallbackFor(outerBoundsInRoot, stageBoundsInRoot, anchorPx, marginPx)
    LaunchedEffect(pending, anchorFallback) {
        ReviewPopupAnchorLog.report(
            entryPoint = entryPoint,
            pending = pending,
            outerBoundsInRoot = outerBoundsInRoot,
            stageBoundsInRoot = stageBoundsInRoot,
            popupSizePx = popupSizePx,
            anchorPx = anchorPx,
            marginPx = marginPx,
            windowDensity = windowDensity,
        )
    }
    LogReviewPopupOpened(ReviewPopupKind.Composer, pending, pending.sceneIndex, pending.frameIndex, anchorPx, slideDensity)

    val pushAvailable = store.agentPushAvailable()
    val scope = rememberCoroutineScope()
    // Everything about a target conversation is push furniture; with nothing to push to it is a
    // field that cannot change any outcome.
    // [convIdState] never starts with the saved ID: the field only shows while no ID is known. The ID can change
    // while the composer is open (in the Review window, or on disk), so a copy of it here could be an old one.
    // Copy, Queue and Send use the same ID, so an agent can close the comment from a copied prompt.
    var commentId by remember(pending) { mutableStateOf(generateReviewCommentId()) }
    var submitting by remember(pending) { mutableStateOf(false) }
    var validationError by remember(pending) { mutableStateOf<String?>(null) }
    // The message is about the text at the last send, so it goes away when the author edits it.
    LaunchedEffect(noteState.text.toString(), convIdState.text.toString()) { validationError = null }
    val noteFocusRequester = remember(pending) { FocusRequester() }
    // Tab from the note goes to the next control in the popup (#513). The popup is its own window, so
    // the composer names that control: the focus manager it gets belongs to the window under it.
    val actionsFocus = remember(pending) { FocusRequester() }
    val closeFocus = remember(pending) { FocusRequester() }
    val convIdFocusRequester = remember(pending) { FocusRequester() }
    var noteFocused by remember(pending) { mutableStateOf(false) }
    var initialFocusDone by remember(pending) { mutableStateOf(false) }

    LaunchedEffect(pending) {
        var attempts = 0
        while (!noteFocused && !initialFocusDone && attempts < 12) {
            val requested = runCatching { noteFocusRequester.requestFocus() }.getOrDefault(false)
            if (requested && noteFocused) {
                initialFocusDone = true
                break
            }
            withFrameNanos {}
            attempts++
        }
        initialFocusDone = true
    }

    val slideEdits = rememberComposerSlideEdits(store, pending)
    fun buildCommentDraft(noteText: String): SlideReviewComment = SlideReviewComment(
        id = commentId,
        sceneIndex = pending.sceneIndex,
        frameIndex = pending.frameIndex,
        sceneCount = pending.sceneCount,
        frameCount = pending.frameCount,
        sceneTitle = pending.sceneTitle,
        sceneHeader = pending.sceneHeader,
        themePreset = themePresetName,
        stageX = pending.stageX,
        stageY = pending.stageY,
        selectionBounds = pending.selectionBounds,
        target = pending.target,
        note = noteText,
        createdAt = Instant.now().toString(),
        deckId = deckId ?: store.defaultDeckId,
        deckFilePath = deckFilePath ?: store.defaultDeckFilePath,
        slideId = pending.animation?.slideId ?: slideId,
        nodeId = pending.target.nodeId,
        animation = pending.animation,
        additionalTargets = pending.additionalTargets,
        stageWidth = pending.stageFormatSize.width,
        stageHeight = pending.stageFormatSize.height,
    ).let(slideEdits::follow)

    // Only an ID the author typed: a saved one wins over the detected one of every later session.
    // An ID that became known after the author typed here is the newer one, and stays.
    fun saveTypedConversationId() {
        val typed = convIdState.text.toString().trim()
        if (typed.isNotEmpty() && store.effectiveConversationId().isBlank()) {
            store.saveConfig(store.config.copy(conversationId = typed))
        }
    }

    fun submit(dispatchImmediate: Boolean) {
        val trimmed = noteState.text.toString().trim()
        if (trimmed.isEmpty()) {
            validationError = "Enter feedback before sending."
            return
        }
        val effectiveConv = store.effectiveConversationId().ifBlank { convIdState.text.toString().trim() }
        if (dispatchImmediate && effectiveConv.isBlank()) {
            validationError = "Enter the agent's conversation ID to send now, or click Queue to save it for later."
            runCatching { convIdFocusRequester.requestFocus() }
            return
        }
        if (submitting) return
        submitting = true
        validationError = null

        // Whatever happens (encode failure, I/O), never leave Queue / Send disabled for good.
        try {
            saveTypedConversationId()

            val comment = buildCommentDraft(trimmed)
            val pngBytes = encodeAnnotatedStagePng(
                stageBitmap = pending.capturedBitmap,
                stageWidth = pending.stageFormatSize.width.toFloat(),
                stageHeight = pending.stageFormatSize.height.toFloat(),
                stageX = pending.stageX,
                stageY = pending.stageY,
                highlightRect = pending.selectionBounds,
                highlightRects = highlightRectsFor(pending),
            )
            onSubmit(comment, dispatchImmediate, pngBytes)
            // An equal selection opened at once keeps this composer, and its comment is another one.
            commentId = generateReviewCommentId()
        } finally {
            submitting = false
        }
    }

    // Left by hand: the popup hands Esc to this callback and swallows it before its content (and the
    // content's shortcut root) sees it. It closes on the key-up, so a held Esc does not leave Review too.
    val escapeLatch = remember { EscapeHoldLatch() }
    fun handleComposerKeyEvent(ev: KeyEvent): Boolean = escapeLatch.closeOnRelease(ev) { onDismiss(true) }

    // In a native popup window, Jewel's click-outside flag also closes the popup when the user switches
    // to another application, and a half-written note would go with it. The composer keeps the click
    // outside in Studio by hand and stays open across application switches.
    val nativePopup = popupsUseNativeWindows()
    ReviewPopupAnchorBox {
        PopupContainer(
            onDismissRequest = { onDismiss(false) },
            horizontalAlignment = Alignment.Start,
            popupPositionProvider = rememberReviewPopupPositionProvider(anchorPx),
            popupProperties = PopupProperties(
                focusable = true,
                dismissOnBackPress = false,
                dismissOnClickOutside = !nativePopup,
            ),
            modifier = Modifier
                .width(336.dp)
                .onSizeChanged { sz ->
                    if (sz.width > 0 && sz.height > 0 &&
                        (kotlin.math.abs(popupSizePx.width - sz.width) > 1f || kotlin.math.abs(popupSizePx.height - sz.height) > 1f)
                    ) {
                        popupSizePx = Size(sz.width.toFloat(), sz.height.toFloat())
                    }
                }
                .testTag("ciacola-review-composer-popup"),
            // Through the popup, not a modifier on its content: once the popup's native window has the
            // keyboard, Jewel hands each key to these callbacks and then swallows Esc before the
            // content sees it.
            onPreviewKeyEvent = ::handleComposerKeyEvent,
        ) {
            if (nativePopup) DismissOnOwnerWindowClick(onDismiss = { onDismiss(false) })
            // Jewel routes the Studio window's keys to the popup: focus the note field as the popup shows,
            // so typing lands there without a click.
            FocusPopupWindowOnOpen(onFirstFocus = { runCatching { noteFocusRequester.requestFocus() } }) {
                val globalColors = JewelTheme.globalColors
                val statusPalette = rememberReviewStatusPalette()

                // The popup is a scene of its own: ⌘⏎ / Ctrl+Enter sends the comment (queues it without a
                // push command), ⇧⌘⏎ / Ctrl+Shift+Enter queues it.
                StudioPopupShortcutRoot(
                    Modifier
                        .saveEditShortcut { submit(dispatchImmediate = pushAvailable) }
                        .shortcut(StudioActions.ReviewQueueComment) { submit(dispatchImmediate = false) },
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ComposerPopupHeader(
                        sceneNumber = pending.sceneIndex + 1,
                        frameNumber = buildCommentDraft("").frameIndex + 1,
                        sceneTitle = pending.sceneTitle,
                        targetKind = composerTargetKind(pending),
                        accentColor = statusPalette.inspectAccent,
                        onClose = { onDismiss(false) },
                        closeFocus = closeFocus,
                    )

                    val quotePreview = composerQuotePreview(pending)
                    if (quotePreview.isNotBlank()) {
                        QuotedTargetPreview(quotePreview)
                    }

                    // Tab from the note, in the popup's own focus order: the conversation field when it
                    // shows, else the first enabled action, else round to the close button, as an
                    // IntelliJ popup cycles. Shift+Tab already walks the same ring backwards.
                    val showConvIdField = store.effectiveConversationId().isBlank() && store.agentPushAvailable()
                    val noteTabTarget = when {
                        showConvIdField -> convIdFocusRequester
                        noteState.text.isNotBlank() && !submitting -> actionsFocus
                        else -> closeFocus
                    }

                    // Code focuses the note after a click: without this, ⌘A shows touch handles (#435).
                    NoTouchSelectionHandles {
                        TextArea(
                            state = noteState,
                            inputTransformation = LineFeedsOnly,
                            outline = if (validationError != null && noteState.text.isBlank()) Outline.Error else Outline.None,
                            placeholder = {
                                Text(
                                    text = if (pushAvailable) {
                                        "Describe what to change (${StudioKeymap.Default.shortcutText(StudioActions.SaveEdit)} sends)…"
                                    } else {
                                        "Describe what to change (${StudioKeymap.Default.shortcutText(StudioActions.SaveEdit)} queues)…"
                                    },
                                    style = JewelTheme.typography.regular,
                                )
                            },
                            lineLimits = TextFieldLineLimits.MultiLine(
                                minHeightInLines = 3,
                                maxHeightInLines = 6,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onPlaced {
                                    if (!initialFocusDone && !noteFocused) {
                                        runCatching { noteFocusRequester.requestFocus() }
                                    }
                                }
                                .onFocusChanged { state ->
                                    if (state.isFocused) {
                                        noteFocused = true
                                        initialFocusDone = true
                                    }
                                }
                                .focusRequester(noteFocusRequester)
                                .trackAuthoringTextInputFocus()
                                // Tab moves on inside the popup; ⌥Tab types a tab character (#513).
                                .multiLineTextFieldTabKeys(noteState, next = noteTabTarget)
                                .testTag("ciacola-review-note-input"),
                        )
                    }

                    if (validationError != null) {
                        Text(
                            text = validationError.orEmpty(),
                            style = JewelTheme.typography.small,
                            color = globalColors.text.error,
                        )
                    }

                    // Only worth asking for when something could push with it. With no push command
                    // the composer only queues, and the field is a question with no purpose.
                    if (showConvIdField) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            NoTouchSelectionHandles {
                                TextField(
                                    state = convIdState,
                                    outline = if (validationError != null && noteState.text.isNotBlank()) Outline.Error else Outline.None,
                                    placeholder = { Text("Agent conversation ID") },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(convIdFocusRequester)
                                        .trackAuthoringTextInputFocus()
                                        // A saved ID hides this field, so the keyboard goes back to the note.
                                        .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter))) {
                                            saveTypedConversationId()
                                            if (store.effectiveConversationId().isNotBlank()) noteFocusRequester.requestFocus()
                                        }
                                        .testTag("ciacola-review-conv-id-input"),
                                )
                            }
                            InfoText("Saved with this deck's review settings.")
                        }
                    }

                    val hasNote = noteState.text.isNotBlank()
                    // One action row: copy the agent prompt on the left, Queue / Send on the right
                    // (the header's close button and Esc cancel the comment).
                    Row(
                        modifier = Modifier.fillMaxWidth().focusRequester(actionsFocus).focusGroup()
                            .testTag("ciacola-review-composer-actions"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CopyPromptForAgentButton(
                            enabled = hasNote && !submitting,
                            testTag = "ciacola-review-composer-copy-prompt",
                            onCopy = {
                                val draft = buildCommentDraft(noteState.text.toString().trim())
                                scope.launch { store.copyPromptToClipboardAsync(listOf(draft), inQueue = false) }
                            },
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (pushAvailable) {
                                Tooltip(
                                    tooltip = {
                                        ShortcutTooltipContent(
                                            "Queue the comment for later",
                                            StudioKeymap.Default.shortcutText(StudioActions.ReviewQueueComment),
                                        )
                                    },
                                ) {
                                    OutlinedButton(
                                        enabled = hasNote && !submitting,
                                        onClick = { submit(dispatchImmediate = false) },
                                        modifier = Modifier.testTag("ciacola-review-queue-button"),
                                    ) {
                                        Text("Queue")
                                    }
                                }
                                Tooltip(
                                    tooltip = {
                                        ShortcutTooltipContent(
                                            "Send the comment to the agent now",
                                            StudioKeymap.Default.shortcutText(StudioActions.SaveEdit),
                                        )
                                    },
                                ) {
                                    DefaultButton(
                                        onClick = { submit(dispatchImmediate = true) },
                                        modifier = Modifier.testTag("ciacola-review-send-button"),
                                        enabled = hasNote && !submitting,
                                    ) {
                                        Text("Send", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            } else {
                                // Nothing to push to, so Send would be Queue with a different word on
                                // it and a notice afterwards explaining why it was not a send.
                                Tooltip(
                                    tooltip = {
                                        ShortcutTooltipContent(
                                            "A listening agent picks this up within seconds",
                                            StudioKeymap.Default.shortcutText(StudioActions.SaveEdit),
                                        )
                                    },
                                ) {
                                    DefaultButton(
                                        onClick = { submit(dispatchImmediate = false) },
                                        modifier = Modifier.testTag("ciacola-review-queue-button"),
                                        enabled = hasNote && !submitting,
                                    ) {
                                        Text("Queue for Agent", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ComposerPopupHeader(
    sceneNumber: Int,
    frameNumber: Int,
    sceneTitle: String,
    targetKind: String,
    accentColor: androidx.compose.ui.graphics.Color,
    onClose: () -> Unit,
    closeFocus: FocusRequester,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val title = if (sceneTitle.isNotBlank()) " ($sceneTitle)" else ""
            val slideLabel = "Slide $sceneNumber$title · ${beatDisplayName(frameNumber - 1)}"
            Text(
                text = slideLabel,
                style = JewelTheme.typography.medium.copy(fontWeight = FontWeight.SemiBold),
                color = accentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = targetKind,
                style = JewelTheme.typography.small,
                color = JewelTheme.globalColors.text.info,
                maxLines = 1,
            )
        }
        Tooltip(tooltip = { ShortcutTooltipContent("Cancel comment", StudioKeymap.Default.shortcutText(StudioActions.Cancel)) }) {
            IconButton(onClick = onClose, modifier = Modifier.size(20.dp).focusRequester(closeFocus).clipDisabledFilter()) {
                Icon(
                    key = AllIconsKeys.General.Close,
                    contentDescription = "Cancel comment",
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuotedTargetPreview(quote: String) {
    val globalColors = JewelTheme.globalColors
    val shape = RoundedCornerShape(4.dp)
    Tooltip(tooltip = { Text(quote) }) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, globalColors.borders.normal, shape)
                .padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            Text(
                text = "“$quote”",
                style = JewelTheme.typography.small,
                color = globalColors.text.info,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Anchored Jewel [PopupContainer] displaying an existing pin's comment, status, and agent resolution.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AnchoredSelectedPinPopup(
    comment: SlideReviewComment,
    displayNumber: Int = 1,
    outerBoundsInRoot: Rect?,
    stageBoundsInRoot: Rect?,
    stageFormatSize: IntSize,
    agentConfigured: Boolean = true,
    pushAvailable: Boolean = true,
    delivering: Boolean = false,
    claimed: Boolean = false,
    onReleaseClaim: () -> Unit = {},
    onClose: (fromEscapeKey: Boolean) -> Unit,
    onDelete: () -> Unit,
    onMarkApplied: () -> Unit = {},
    onRetry: () -> Unit,
    onConfigureAgent: () -> Unit = {},
    onCopyPrompt: (() -> Unit)? = null,
    slideDensity: Float? = null,
) {
    val density = LocalDensity.current
    val gapPx = with(density) { 12.dp.toPx() }
    val marginPx = with(density) { 8.dp.toPx() }
    val pinRadiusPx = with(density) { 12.dp.toPx() }
    val defaultPopupSize = with(density) { Size(336.dp.toPx(), 220.dp.toPx()) }
    var popupSizePx by remember(comment.id) { mutableStateOf(defaultPopupSize) }
    val pinCenterStage = computeStagePinCenter(
        comment = comment,
        stageFormatSize = stageFormatSize,
        pinRadiusPx = pinRadiusPx,
    )
    val pinCenterOuter = stagePointToOuterOffsetPx(
        stageX = pinCenterStage.x,
        stageY = pinCenterStage.y,
        stageFormatSize = stageFormatSize,
        outerBoundsInRoot = outerBoundsInRoot,
        stageBoundsInRoot = stageBoundsInRoot,
    )
    val anchorPx = if (outerBoundsInRoot != null && stageBoundsInRoot != null) {
        val pinBox = Rect(
            left = pinCenterOuter.x - pinRadiusPx,
            top = pinCenterOuter.y - pinRadiusPx,
            right = pinCenterOuter.x + pinRadiusPx,
            bottom = pinCenterOuter.y + pinRadiusPx,
        )
        computePopupOffsetOutsideTarget(
            targetRectInOuter = pinBox,
            clickPointInOuter = pinCenterOuter,
            popupSizePx = popupSizePx,
            windowSizePx = Size(outerBoundsInRoot.width, outerBoundsInRoot.height),
            gapPx = gapPx,
            marginPx = marginPx,
        )
    } else {
        pinCenterOuter
    }

    // Logging only, as for the composer.
    val windowDensity = LocalHostWindowDensity.current?.density ?: density.density
    val anchorFallback = ReviewPopupAnchorLog.fallbackFor(outerBoundsInRoot, stageBoundsInRoot, anchorPx, marginPx)
    LaunchedEffect(comment.id, anchorFallback) {
        ReviewPopupAnchorLog.reportPin(
            comment = comment,
            outerBoundsInRoot = outerBoundsInRoot,
            stageBoundsInRoot = stageBoundsInRoot,
            popupSizePx = popupSizePx,
            anchorPx = anchorPx,
            marginPx = marginPx,
            windowDensity = windowDensity,
        )
    }
    LogReviewPopupOpened(ReviewPopupKind.Pin, comment.id, comment.sceneIndex, comment.frameIndex, anchorPx, slideDensity)

    val statusPalette: ReviewStatusPalette = rememberReviewStatusPalette()
    val globalColors = JewelTheme.globalColors
    // The popup holds the keyboard when it opens, so Esc reaches it. Not a Tab stop: it draws no ring.
    val pinPopupFocus = remember(comment.id) { FallbackFocusTarget() }
    // An agent can apply the comment while the popup asks: there is nothing to discard then.
    var confirmDiscard by remember(comment.id, comment.status == ReviewCommentStatus.Applied) { mutableStateOf(false) }
    val escapeLatch = remember(comment.id) { EscapeHoldLatch() }

    LaunchedEffect(comment.id) {
        withFrameNanos {}
        pinPopupFocus.requestFocus()
    }

    ReviewPopupAnchorBox {
        PopupContainer(
            onDismissRequest = { onClose(false) },
            horizontalAlignment = Alignment.Start,
            popupPositionProvider = rememberReviewPopupPositionProvider(anchorPx),
            popupProperties = PopupProperties(
                focusable = true,
                dismissOnBackPress = false,
                dismissOnClickOutside = true,
            ),
            modifier = Modifier
                .width(336.dp)
                .onSizeChanged { sz ->
                    if (sz.width > 0 && sz.height > 0 &&
                        (kotlin.math.abs(popupSizePx.width - sz.width) > 1f || kotlin.math.abs(popupSizePx.height - sz.height) > 1f)
                    ) {
                        popupSizePx = Size(sz.width.toFloat(), sz.height.toFloat())
                    }
                }
                .testTag("ciacola-review-pin-popup")
                .fallbackFocusTarget(pinPopupFocus),
            // Through the popup, not a modifier on its content: once the popup's native window has the
            // keyboard, Jewel hands each key to these callbacks and then swallows Esc before the
            // content sees it. It closes on the key-up, so a held Esc does not leave Review too.
            onPreviewKeyEvent = { ev -> escapeLatch.closeOnRelease(ev) { onClose(true) } },
        ) {
            // Jewel routes the Studio window's keys to the popup: focus its content as the popup shows, so
            // Esc and every other key reach it without a click.
            FocusPopupWindowOnOpen(onFirstFocus = { runCatching { pinPopupFocus.requestFocus() } }) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val actions = pinActionsFor(
                        status = comment.status,
                        claimed = claimed,
                        pushAvailable = pushAvailable,
                        agentConfigured = agentConfigured,
                    )
                    val perform: (PinAction) -> Unit = { action ->
                        when (action) {
                            PinAction.Resolve -> onDelete()
                            PinAction.Retry, PinAction.SendNow, PinAction.SendAgain -> onRetry()
                            PinAction.SetAgent -> onConfigureAgent()
                            PinAction.TakeBack -> onReleaseClaim()
                            PinAction.MarkApplied -> onMarkApplied()
                            PinAction.Discard -> confirmDiscard = true
                        }
                    }
                    val statusLabel = comment.status.labelText(delivering, claimed)

                    // Header: status on the left; copy, more and close as icon buttons on the right.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            key = comment.status.iconKey(),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = statusLabel,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 2.dp)
                                .testTag("ciacola-review-pin-status"),
                        )
                        if (onCopyPrompt != null) {
                            CopyPromptForAgentButton(
                                testTag = "ciacola-review-pin-copy-prompt",
                                onCopy = onCopyPrompt,
                            )
                        }
                        if (actions.overflow.isNotEmpty()) {
                            ReviewActionsMenuButton(actions = actions.overflow, onAction = perform)
                        }
                        IconActionButton(
                            key = AllIconsKeys.General.Close,
                            contentDescription = "Close",
                            onClick = { onClose(false) },
                            modifier = Modifier.clipDisabledFilter(),
                            tooltip = { ShortcutTooltipContent("Close", StudioKeymap.Default.shortcutText(StudioActions.Cancel)) },
                        )
                    }

                    Text(text = comment.note)

                    if (comment.resolution.isNotBlank()) {
                        // Green only for a comment that is actually done: an agent reporting that it
                        // could not do something writes a resolution too.
                        val resolved = comment.status == ReviewCommentStatus.Applied
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                key = if (resolved) {
                                    AllIconsKeys.General.GreenCheckmark
                                } else {
                                    AllIconsKeys.General.Information
                                },
                                contentDescription = "Agent's reply",
                                modifier = Modifier.size(16.dp),
                            )
                            Text(text = comment.resolution, color = globalColors.text.info)
                        }
                    }

                    val deliveryError = comment.deliveryError
                    if (!deliveryError.isNullOrBlank()) {
                        Text(text = deliveryError, color = globalColors.text.error)
                    }

                    // One row of actions, and only when there is something to press.
                    val primary = actions.primary
                    if (confirmDiscard) {
                        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
                        Row(
                            modifier = Modifier.fillMaxWidth().testTag("ciacola-review-pin-discard-confirm"),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Discard this comment?", modifier = Modifier.weight(1f))
                            OutlinedButton(onClick = { confirmDiscard = false }) {
                                Text("Keep")
                            }
                            DefaultButton(
                                onClick = onDelete,
                                modifier = Modifier.testTag("ciacola-review-pin-confirm-discard"),
                            ) {
                                Text("Discard", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    } else if (primary != null) {
                        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            DefaultButton(
                                onClick = { perform(primary) },
                                modifier = Modifier.testTag(
                                    if (primary == PinAction.Resolve) {
                                        "ciacola-review-pin-resolve"
                                    } else {
                                        "ciacola-review-pin-retry"
                                    },
                                ),
                            ) {
                                Text(primary.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * A comment's `More` menu, on its pin popup and its Review panel card, holding the actions that
 * are not worth a button. [tagSuffix] tells the cards' menus apart in tests.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReviewActionsMenuButton(
    actions: List<PinAction>,
    onAction: (PinAction) -> Unit,
    tagSuffix: String = "",
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconActionButton(
            key = AllIconsKeys.Actions.More,
            contentDescription = "More actions",
            onClick = { expanded = !expanded },
            modifier = modifier.testTag("ciacola-review-pin-more$tagSuffix").clipDisabledFilter(),
            tooltip = { Text("More actions") },
        )
        if (expanded) {
            PopupMenu(
                onDismissRequest = {
                    expanded = false
                    true
                },
                horizontalAlignment = Alignment.End,
                popupProperties = PopupProperties(focusable = true),
                modifier = Modifier.testTag("ciacola-review-pin-more-menu$tagSuffix"),
            ) {
                for (action in actions) {
                    selectableItem(
                        selected = false,
                        onClick = {
                            expanded = false
                            onAction(action)
                        },
                    ) {
                        Text(action.label, modifier = Modifier.testTag("ciacola-review-pin-action-${action.name}$tagSuffix"))
                    }
                }
            }
        }
    }
}

/**
 * Copies a prompt for the agent to the clipboard: a Jewel icon button with the platform copy icon.
 * The tooltip says what it copies, and for two seconds after a click that it did. In a toolbar with
 * one Tab stop, pass `focusable = false` and raise [copyRequests] to copy as a click does.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CopyPromptForAgentButton(
    onCopy: () -> Unit,
    testTag: String,
    enabled: Boolean = true,
    tooltipText: String = "Copy prompt for agent",
    focusable: Boolean = true,
    copyRequests: Int = 0,
    modifier: Modifier = Modifier,
) {
    var copiedNonce by remember { mutableIntStateOf(0) }
    var copied by remember { mutableStateOf(false) }
    val latestOnCopy by rememberUpdatedState(onCopy)
    // Only a request made while the button is shown copies; a button that comes back does not repeat the last one.
    var handledRequests by remember { mutableIntStateOf(copyRequests) }

    LaunchedEffect(copyRequests) {
        if (copyRequests != handledRequests) {
            handledRequests = copyRequests
            latestOnCopy()
            copiedNonce++
        }
    }

    LaunchedEffect(copiedNonce) {
        if (copiedNonce > 0) {
            copied = true
            delay(2_000)
            copied = false
        }
    }

    IconActionButton(
        key = if (copied) AllIconsKeys.Actions.Checked else AllIconsKeys.Actions.Copy,
        contentDescription = if (copied) "Copied" else tooltipText,
        enabled = enabled,
        focusable = focusable,
        onClick = {
            onCopy()
            copiedNonce++
        },
        modifier = modifier
            .semantics { contentDescription = if (copied) "Copied agent prompt" else tooltipText }
            .testTag(testTag)
            .clipDisabledFilter(),
        tooltip = { Text(if (copied) "Copied" else tooltipText) },
    )
}


/**
 * Holds a review popup. It spans the review overlay, so the popup's anchor is the overlay itself.
 *
 * Studio's native popup renderer (Jewel's `JDialogRenderer`) anchors a popup to `boundsInRoot()` of
 * its parent layout. Compose returns `Rect.Zero` for a layout with no width or height, so a popup in
 * an empty box moved by `Modifier.offset` opened in the window's top-left corner.
 */
@Composable
private fun ReviewPopupAnchorBox(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) { content() }
}

/** Places a review popup's top-left corner at [anchorPx], measured from the review overlay's corner. */
@Composable
private fun rememberReviewPopupPositionProvider(anchorPx: Offset): PopupPositionProvider {
    val offset = IntOffset(anchorPx.x.roundToInt(), anchorPx.y.roundToInt())
    return remember(offset) { ReviewPopupPositionProvider(offset) }
}

internal class ReviewPopupPositionProvider(private val offsetPx: IntOffset) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = anchorBounds.topLeft + offsetPx
}

/** Writes the INFO line of [ReviewPopupAnchorLog.opened] once per [openKey]. */
@Composable
private fun LogReviewPopupOpened(
    kind: ReviewPopupKind,
    openKey: Any,
    sceneIndex: Int,
    frameIndex: Int,
    anchorPx: Offset,
    slideDensity: Float?,
) {
    val popupDensity = LocalDensity.current.density
    val windowDensity = LocalHostWindowDensity.current?.density ?: popupDensity
    val latestAnchorPx by rememberUpdatedState(anchorPx)
    LaunchedEffect(openKey) {
        // Two frames: by then the popup has measured itself and the anchor has settled.
        withFrameNanos {}
        withFrameNanos {}
        ReviewPopupAnchorLog.opened(kind, sceneIndex, frameIndex, latestAnchorPx, windowDensity, popupDensity, slideDensity)
    }
}

internal fun stagePointToOuterOffsetPx(
    stageX: Float,
    stageY: Float,
    stageFormatSize: IntSize,
    outerBoundsInRoot: Rect?,
    stageBoundsInRoot: Rect?,
): Offset {
    if (outerBoundsInRoot == null || stageBoundsInRoot == null ||
        stageBoundsInRoot.width <= 0f || stageBoundsInRoot.height <= 0f
    ) {
        return Offset(48f, 48f)
    }
    val normX = stageX / stageFormatSize.width.toFloat().coerceAtLeast(1f)
    val normY = stageY / stageFormatSize.height.toFloat().coerceAtLeast(1f)
    return Offset(
        x = (stageBoundsInRoot.left - outerBoundsInRoot.left) + normX * stageBoundsInRoot.width,
        y = (stageBoundsInRoot.top - outerBoundsInRoot.top) + normY * stageBoundsInRoot.height,
    )
}

internal fun stageRectToOuterRect(
    stageRect: StageRectDto?,
    fallbackClickPx: Offset,
    stageFormatSize: IntSize,
    outerBoundsInRoot: Rect?,
    stageBoundsInRoot: Rect?,
): Rect {
    if (stageRect == null || outerBoundsInRoot == null || stageBoundsInRoot == null ||
        stageBoundsInRoot.width <= 0f || stageBoundsInRoot.height <= 0f
    ) {
        return Rect(
            left = fallbackClickPx.x - 16f,
            top = fallbackClickPx.y - 16f,
            right = fallbackClickPx.x + 16f,
            bottom = fallbackClickPx.y + 16f,
        )
    }
    val topLeft = stagePointToOuterOffsetPx(stageRect.left, stageRect.top, stageFormatSize, outerBoundsInRoot, stageBoundsInRoot)
    val bottomRight = stagePointToOuterOffsetPx(stageRect.right, stageRect.bottom, stageFormatSize, outerBoundsInRoot, stageBoundsInRoot)
    return Rect(
        left = minOf(topLeft.x, bottomRight.x),
        top = minOf(topLeft.y, bottomRight.y),
        right = maxOf(topLeft.x, bottomRight.x),
        bottom = maxOf(topLeft.y, bottomRight.y),
    )
}

/**
 * Places a review popup outside [targetRectInOuter] so it never covers the element being reviewed:
 * prefers below (`gapPx` clearance), then above, then whichever horizontal side has more room,
 * always clamped inside `[marginPx .. windowSizePx - popupSizePx - marginPx]`.
 */
fun computePopupOffsetOutsideTarget(
    targetRectInOuter: Rect,
    clickPointInOuter: Offset,
    popupSizePx: Size,
    windowSizePx: Size,
    gapPx: Float,
    marginPx: Float,
): Offset {
    val maxX = (windowSizePx.width - popupSizePx.width - marginPx).coerceAtLeast(marginPx)
    val maxY = (windowSizePx.height - popupSizePx.height - marginPx).coerceAtLeast(marginPx)
    val preferredX = (targetRectInOuter.left)
        .takeIf { targetRectInOuter.width <= popupSizePx.width * 1.4f }
        ?: (clickPointInOuter.x - popupSizePx.width * 0.25f)
    val clampedX = preferredX.coerceIn(marginPx, maxX)

    val belowY = targetRectInOuter.bottom + gapPx
    if (belowY <= maxY) {
        return Offset(clampedX, belowY.coerceIn(marginPx, maxY))
    }

    val aboveY = targetRectInOuter.top - gapPx - popupSizePx.height
    if (aboveY >= marginPx) {
        return Offset(clampedX, aboveY.coerceIn(marginPx, maxY))
    }

    val rightX = targetRectInOuter.right + gapPx
    val leftX = targetRectInOuter.left - gapPx - popupSizePx.width
    val rightRoom = (windowSizePx.width - marginPx) - rightX
    val leftRoom = (targetRectInOuter.left - gapPx) - marginPx
    val sideY = targetRectInOuter.top.coerceIn(marginPx, maxY)
    if (rightRoom >= popupSizePx.width || leftRoom >= popupSizePx.width) {
        val sideX = if (rightRoom >= leftRoom) rightX.coerceIn(marginPx, maxX) else leftX.coerceIn(marginPx, maxX)
        return Offset(sideX, sideY)
    }

    // Target fills almost the whole window: pick whichever vertical edge leaves more clearance from the click.
    val belowClickY = (clickPointInOuter.y + gapPx).coerceIn(marginPx, maxY)
    val aboveClickY = (clickPointInOuter.y - gapPx - popupSizePx.height).coerceIn(marginPx, maxY)
    val finalY = if (windowSizePx.height - clickPointInOuter.y >= clickPointInOuter.y) belowClickY else aboveClickY
    return Offset(clampedX, finalY)
}

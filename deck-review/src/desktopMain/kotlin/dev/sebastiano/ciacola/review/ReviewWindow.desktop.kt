@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.review

import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuScope
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.EaselWindow
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import androidx.compose.runtime.mutableIntStateOf
import dev.sebastiano.ciacola.document.presentedStageIndex
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.theme.DeckHostTheme
import dev.sebastiano.ciacola.theme.DeckThemes
import dev.sebastiano.ciacola.ui.ApplyChangedArguments
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioCommandAvailability
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioKeyPresses
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import java.awt.Frame

/**
 * Storyboard [EaselWindow] providing Ciacola's interactive `Ctrl+Click` slide review overlay,
 * menu actions, and Jewel-styled review feed window.
 */
class SlideReviewWindow(
    initialAnimatic: Animatic,
    val store: ReviewCommentStore,
    val stageCoordinator: ReviewStageCoordinator,
    currentPresetProvider: () -> DeckThemePreset = { DeckThemePreset.StageDark },
    timelineDockedProvider: () -> Boolean = { false },
    onToggleTimeline: (() -> Unit)? = null,
    deckIdProvider: () -> String? = { null },
    deckFilePathProvider: () -> String? = { null },
    slideIdProvider: ((sceneIndex: Int) -> String?)? = null,
) : EaselWindow {
    var animatic: Animatic by mutableStateOf(initialAnimatic)
        internal set

    // Snapshot state, so the overlay and the panel follow a change that [rememberSlideReviewWindow]
    // makes once the frame is applied (#228). They compare by identity: a lambda has no other equality.
    var currentPresetProvider: () -> DeckThemePreset by mutableStateOf(currentPresetProvider, referentialEqualityPolicy())
    var timelineDockedProvider: () -> Boolean by mutableStateOf(timelineDockedProvider, referentialEqualityPolicy())
    var onToggleTimeline: (() -> Unit)? by mutableStateOf(onToggleTimeline, referentialEqualityPolicy())
    var deckIdProvider: () -> String? by mutableStateOf(deckIdProvider, referentialEqualityPolicy())
    var deckFilePathProvider: () -> String? by mutableStateOf(deckFilePathProvider, referentialEqualityPolicy())
    var slideIdProvider: ((sceneIndex: Int) -> String?)? by mutableStateOf(slideIdProvider, referentialEqualityPolicy())

    override val name: String = "Review"

    /**
     * Re-checks the push command whenever the panel is shown, however it was shown.
     *
     * [openForAgentConfiguration] is only one of the ways in; F4 and the menu set [visible]
     * directly, and someone who has just gone off to install the agent will come back through one
     * of those.
     */
    private fun onBecameVisible() {
        store.refreshPushAvailability()
    }

    // A narrow column next to the Story window: the author clicks the slide while this window is open.
    override val initialSize: DpSize get() = DpSize(440.dp, 680.dp)
    override val minimumSize: DpSize get() = DpSize(420.dp, 480.dp)
    override val opensBesideStory: Boolean get() = true
    private var visibleState: Boolean by mutableStateOf(false)

    override var visible: Boolean
        get() = visibleState
        set(value) {
            val wasVisible = visibleState
            visibleState = value
            if (value && !wasVisible) onBecameVisible()
        }
    var highlightAgentConfigBanner: Boolean by mutableStateOf(false)
        internal set
    /** Goes up with every "Set Agent…": each press asks for the keyboard, also while the settings are open. */
    internal var agentConfigRequests: Int by mutableIntStateOf(0)
        private set
    /** What the author typed as the Conversation ID when the panel closed, if it was not saved. */
    internal var unsavedConversationId: UnsavedConversationId? = null
    /** What the author typed as the Conversation ID in the comment composer, while it is not saved. */
    internal var unsavedComposerConversationId: String = ""
    /** The native window of the panel while it is open. */
    internal var panelWindow: Frame? = null
    internal var pollingWasPausedForPresenting: Boolean = false

    fun openForAgentConfiguration() {
        highlightAgentConfigBanner = true
        agentConfigRequests++
        openPanel()
    }

    /** Shows the panel, and brings it to the front when it is already open behind another window. */
    fun openPanel() {
        visible = true
        // Never over the slide while an audience sees it.
        if (!stageCoordinator.isAudiencePresentingProvider()) panelWindow?.takeKeyboard()
    }

    private fun Frame.takeKeyboard() {
        extendedState = extendedState and Frame.ICONIFIED.inv()
        toFront()
        requestFocus()
    }

    override val decorator: ContentDecorator = ContentDecorator { content ->
        ReviewOuterWindowOverlay(
            windowController = this,
            content = content,
        )
    }

    @Composable
    override fun MenuScope.Menu() {
        val scope = rememberCoroutineScope()
        val queuedCount = store.comments.count {
            (it.status == ReviewCommentStatus.Queued || it.status == ReviewCommentStatus.Failed) &&
                it.id !in store.claimedIds
        }
        val appliedCount = store.comments.count { it.status == ReviewCommentStatus.Applied }
        // The host turns these off while it has no slide to review (LocalStudioCommandAvailability).
        val reviewAllowed = LocalStudioCommandAvailability.current(StudioActions.ReviewPanel)

        // Switching to Review mode and the Review panel are in the View menu, with their keys; this
        // menu keeps the review-only settings and commands.
        CheckboxItem(
            text = "Show Stage Pins & Toolbar",
            checked = stageCoordinator.showStageBadges,
            enabled = reviewAllowed,
        ) {
            stageCoordinator.showStageBadges = it
        }
        Separator()
        val agentConfigured = store.effectiveConversationId().isNotBlank()
        val pushAvailable = store.agentPushAvailable()
        // Without an agent the item opens this window: never over the slide while an audience sees it.
        val mayConfigureAgent = visible || !stageCoordinator.isAudiencePresentingProvider()
        Item(
            text = when {
                !pushAvailable -> "Waiting for an Agent ($queuedCount)"
                agentConfigured || queuedCount == 0 -> "Send Queued Comments ($queuedCount)"
                else -> "Configure Agent to Send ($queuedCount)…"
            },
            enabled = reviewAllowed && queuedCount > 0 && pushAvailable && (agentConfigured || mayConfigureAgent),
            onClick = {
                if (store.effectiveConversationId().isBlank()) {
                    openForAgentConfiguration()
                } else {
                    scope.launch { store.flushQueued() }
                }
            },
        )
        Item(
            text = "Clear Applied Comments ($appliedCount)",
            enabled = reviewAllowed && appliedCount > 0,
            onClick = { store.clearAppliedComments() },
        )
    }

    @Composable
    override fun Content() {
        val isDark = currentPresetProvider() == DeckThemePreset.StageDark
        CiacolaJewelTheme(isDark = isDark) {
            // Each deck has its own controller. Without the key, the panel would show the next deck the
            // Conversation ID and the search typed for this one.
            key(this) { ReviewSidecarPanel(windowController = this) }
        }
    }
}

@Composable
fun rememberSlideReviewWindow(
    animatic: Animatic,
    store: ReviewCommentStore,
    stageCoordinator: ReviewStageCoordinator,
    currentPresetProvider: () -> DeckThemePreset = { DeckThemePreset.StageDark },
    timelineDockedProvider: () -> Boolean = { false },
    onToggleTimeline: (() -> Unit)? = null,
    deckIdProvider: () -> String? = { null },
    deckFilePathProvider: () -> String? = { null },
    slideIdProvider: ((sceneIndex: Int) -> String?)? = null,
): SlideReviewWindow {
    val window = remember(store, stageCoordinator) {
        SlideReviewWindow(
            initialAnimatic = animatic,
            store = store,
            stageCoordinator = stageCoordinator,
            currentPresetProvider = currentPresetProvider,
            timelineDockedProvider = timelineDockedProvider,
            onToggleTimeline = onToggleTimeline,
            deckIdProvider = deckIdProvider,
            deckFilePathProvider = deckFilePathProvider,
            slideIdProvider = slideIdProvider,
        )
    }
    // The fields change once the frame is applied, never while composing (#228).
    ApplyChangedArguments(store, stageCoordinator) {
        write(animatic) { window.animatic = it }
        write(currentPresetProvider) { window.currentPresetProvider = it }
        write(timelineDockedProvider) { window.timelineDockedProvider = it }
        write(onToggleTimeline) { window.onToggleTimeline = it }
        write(deckIdProvider) { window.deckIdProvider = it }
        write(deckFilePathProvider) { window.deckFilePathProvider = it }
        write(slideIdProvider) { window.slideIdProvider = it }
    }
    DisposableEffect(window) {
        stageCoordinator.keepTrashOf(store)
        val currentSlideOf = window::currentSlideOf
        store.currentSlideOf = currentSlideOf
        onDispose { if (store.currentSlideOf === currentSlideOf) store.currentSlideOf = null }
    }
    return window
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReviewOuterWindowOverlay(
    windowController: SlideReviewWindow,
    content: @Composable () -> Unit,
) {
    val store = windowController.store
    val coordinator = windowController.stageCoordinator
    val animatic = windowController.animatic
    val scope = rememberCoroutineScope()
    val preset = windowController.currentPresetProvider()
    val stageHostTheme = remember(preset) { DeckThemes.forPreset(preset) }

    val composerNoteState = rememberTextFieldState(initialText = coordinator.composerDraftText)
    // Keyed on the store: another deck must not reopen the composer that this deck had open.
    var lastSeenPending by remember(store) { mutableStateOf<PendingReviewSelection?>(null) }
    var lastStoryboard by remember(store) { mutableStateOf(animatic.storyboard) }
    var rebuildRestoredSelection by remember(store) { mutableStateOf<PendingReviewSelection?>(null) }
    var seenDismissals by remember(store) { mutableStateOf(coordinator.popupDismissals) }
    val overviewOpen = LocalOverviewOpen.current

    // The stage can outlive a rebuild, or go away some frames after it, so the copy below may stay for
    // long. A composer closed on purpose must not come back from it.
    if (coordinator.popupDismissals != seenDismissals) {
        seenDismissals = coordinator.popupDismissals
        rebuildRestoredSelection = null
        lastSeenPending = null
    }
    if (animatic.storyboard !== lastStoryboard) {
        val openBeforeRebuild = coordinator.pendingSelection ?: lastSeenPending
        if (openBeforeRebuild != null) {
            rebuildRestoredSelection = openBeforeRebuild
        }
        lastStoryboard = animatic.storyboard
    }
    // The Overview closes the composer and the open pin at once. The stage itself first fades out.
    if (overviewOpen) rebuildRestoredSelection = null
    LaunchedEffect(overviewOpen) { if (overviewOpen) coordinator.dropPopupsWithStage() }

    val rawPending = coordinator.pendingSelection
    var prefilled: String? = null
    if (rawPending != null && rawPending !== lastSeenPending) {
        if (rawPending !== rebuildRestoredSelection) {
            prefilled = rawPending.initialNote?.trim()?.takeIf { it.isNotEmpty() }
            // A prefilled note wins; otherwise the composer reopens with the saved draft, if any.
            composerNoteState.setTextAndPlaceCursorAtEnd(prefilled ?: coordinator.composerDraftText)
        }
        lastSeenPending = rawPending
        rebuildRestoredSelection = null
    } else if (rawPending == null && rebuildRestoredSelection == null) {
        lastSeenPending = null
    }

    val pending = rawPending ?: rebuildRestoredSelection
    val liveDraftText = composerNoteState.text.toString()
    val noteInPlaceOfDraft = prefilled
    SideEffect {
        coordinator.showComposerDraftOf(store.storyboardDir)
        if (noteInPlaceOfDraft != null) coordinator.keepDraftForLater(noteInPlaceOfDraft)
        val restore = rebuildRestoredSelection
        if (coordinator.pendingSelection == null && restore != null) {
            coordinator.composerEntryPoint = ReviewComposerEntryPoint.DraftRestore
            coordinator.pendingSelection = restore
            rebuildRestoredSelection = null
        }
        if (pending != null) {
            if (liveDraftText.isNotBlank()) {
                coordinator.composerDraftText = liveDraftText
            } else {
                coordinator.clearComposerDraft()
            }
        } else {
            coordinator.showReturnedNote()
        }
    }

    fun dismissComposerPreservingDraft() {
        val currentText = composerNoteState.text.toString()
        if (currentText.isNotBlank()) {
            coordinator.composerDraftText = currentText
        } else {
            coordinator.clearComposerDraft()
        }
        rebuildRestoredSelection = null
        lastSeenPending = null
        coordinator.dismissActivePopups()
    }

    val isWatchingPaused = LocalPresentingFullscreen.current ||
        LocalAudiencePresenting.current ||
        coordinator.isAudiencePresentingProvider()
    DisposableEffect(store) {
        onDispose {
            store.stopWatching()
        }
    }
    DisposableEffect(windowController, store, isWatchingPaused) {
        if (isWatchingPaused) {
            windowController.pollingWasPausedForPresenting = true
            store.pauseWatching()
        } else {
            store.startWatching()
            if (windowController.pollingWasPausedForPresenting) {
                windowController.pollingWasPausedForPresenting = false
                store.triggerImmediateRefresh()
            }
        }
        onDispose {
            store.pauseWatching()
        }
    }

    // The step on stage, not targetIndex: a playhead at the start of a transition still shows the slide it
    // leaves. Derived, because the position under it changes on every frame of an animation.
    val presentedIndex by remember(animatic) { derivedStateOf { animatic.presentedStageIndex() } }
    val currentSlideComments = store.comments.filter {
        windowController.stageIndexOf(it) == presentedIndex
    }
    coordinator.currentSlideCommentsProvider = {
        val idx = animatic.presentedStageIndex()
        store.comments.filter { windowController.stageIndexOf(it) == idx }
    }
    coordinator.commentDisplayNumberProvider = { id -> reviewDisplayNumber(store.comments, id) }
    coordinator.currentSlideContextProvider = {
        val idx = animatic.presentedStageIndex()
        val sb = animatic.storyboard
        SlideCaptureContext(
            sceneIndex = idx.sceneIndex,
            frameIndex = idx.frameIndex,
            sceneCount = sb.scenes.size,
            frameCount = sb.scenes.getOrNull(idx.sceneIndex)?.frames?.size ?: 1,
        )
    }

    coordinator.frameCountProvider = { sceneIndex ->
        animatic.storyboard.scenes.getOrNull(sceneIndex)?.frames?.size ?: 1
    }

    // Another window, app or Space can take the keyboard while Ctrl is down. Its key up never arrives
    // here then, so "inspect while Ctrl is held" ends when this window loses the focus.
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(windowInfo, coordinator) {
        snapshotFlow { windowInfo.isWindowFocused }.collect { focused ->
            if (!focused) coordinator.isCtrlKeyHeld = false
        }
    }

    val keyPresses = LocalStudioKeyPresses.current
    var outerBoundsInRoot by remember { mutableStateOf<Rect?>(null) }

    // A deck reload can drop the open composer for a moment before it comes back: it still shows then.
    fun reviewPopupShown(): Boolean = coordinator.reviewPopupOpen || rebuildRestoredSelection != null

    Box(
        modifier = Modifier
            .fillMaxSize()
            // F3 switches between Review and Edit while a text field keeps the Studio command bindings off; otherwise
            // the window's own SwitchReviewEdit binding is the nearer one and runs instead.
            // Once per press, also in the Review panel's window: it opens or closes with the mode, and binds F3 too.
            .shortcut(
                StudioActions.SwitchReviewEdit,
                enabled = coordinator.isExternalTextInputActiveProvider(),
                repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
            ) {
                keyPresses?.spendCurrentPress()
                coordinator.toggleInspectModeFromKeyboard()
            }
            // Esc closes the comment composer (keeping its draft) or the selected pin's popup.
            .shortcut(
                StudioActions.Cancel,
                enabled = reviewPopupShown(),
            ) {
                if (coordinator.pendingSelection != null || rebuildRestoredSelection != null) {
                    dismissComposerPreservingDraft()
                } else {
                    coordinator.dismissActivePopups()
                }
            }
            // For the slide surface itself, which acts on a key before it could bubble up to here. The stage
            // stops its own keys (ReviewStageLayer), after a text field in the slide has had them, and the
            // HUD's buttons keep theirs.
            .onPreviewKeyEvent { ev ->
                reviewPopupShown() && !coordinator.stageHasFocus && !coordinator.stageOverlayHasFocus &&
                    coordinator.reviewPopupOwnsKey(ev)
            }
            // Left by hand: "inspect while Ctrl is held" follows the Ctrl key's own down and up events,
            // and the keymap never sees a lone modifier key.
            .onPreviewKeyEvent { ev ->
                if (ev.key == Key.CtrlLeft || ev.key == Key.CtrlRight) {
                    coordinator.isCtrlKeyHeld = ev.type == KeyEventType.KeyDown
                }
                false
            }
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    outerBoundsInRoot = runCatching { coords.boundsInRoot() }.getOrNull()
                }
            },
    ) {
        DeckHostTheme(stageHostTheme) {
            content()
        }

        // Audience-facing presenting (windowed or fullscreen) keeps the review HUD and notices off stage.
        // Also hide the HUD whenever the Esc Overview grid is open so it never occludes thumbnails.
        val isAudience = LocalPresentingFullscreen.current || LocalAudiencePresenting.current
        val hideForAudience = isAudience && !coordinator.inspectModeEnabled &&
            pending == null && coordinator.selectedPinCommentId == null
        val showHud = coordinator.showStageBadges &&
            !hideForAudience &&
            !overviewOpen &&
            coordinator.stageBoundsInRoot != null
        // A hidden HUD takes no clicks. Clear its bounds once the frame is applied, not while composing (#228).
        SideEffect {
            if (!showHud) coordinator.hudBoundsInRoot = null
        }
        val agentConfigured = store.effectiveConversationId().isNotBlank()
        val pushAvailable = store.agentPushAvailable()
        DisposableEffect(coordinator) { onDispose { coordinator.stageOverlayHasFocus = false } }
        // The HUD and the notice are controls of their own: Studio reads this and leaves them the keyboard.
        Box(Modifier.fillMaxSize().onFocusChanged { coordinator.stageOverlayHasFocus = it.hasFocus }) {
            if (showHud) {
                // A claimed comment is with an agent, not waiting for one: counting it as
                // waiting is how the HUD offered to send work that was already under way.
                val queuedCount = store.comments.count {
                    (it.status == ReviewCommentStatus.Queued ||
                        it.status == ReviewCommentStatus.Failed) &&
                        it.id !in store.claimedIds
                }
                val applyingCount = store.comments.count {
                    // A claim only means work in progress while the comment is still waiting
                    // for a verdict. Resolved or failed, it is no longer with anybody, and
                    // counting a stale sidecar entry here spins the HUD for ever.
                    it.status == ReviewCommentStatus.Applying ||
                        (it.status == ReviewCommentStatus.Queued && it.id in store.claimedIds)
                }
                val appliedCount = store.comments.count { it.status == ReviewCommentStatus.Applied }
                // Failed counts as waiting again once the claim is gone, so this is only the
                // case nothing else reports: an agent holds it and has said it cannot do it.
                val needsAttentionCount = store.comments.count {
                    it.status == ReviewCommentStatus.Failed && it.id in store.claimedIds
                }

                ReviewHudToolbar(
                    inspectActive = coordinator.inspectModeEnabled || coordinator.isCtrlKeyHeld,
                    inspectPinned = coordinator.inspectModeEnabled,
                    timelineDocked = windowController.timelineDockedProvider(),
                    agentConfigured = agentConfigured,
                    pushAvailable = pushAvailable,
                    queuedCount = queuedCount,
                    applyingCount = applyingCount,
                    deliveringCount = store.deliveringIds.size,
                    appliedCount = appliedCount,
                    needsAttentionCount = needsAttentionCount,
                    slideHasComments = currentSlideComments.isNotEmpty(),
                    onHudBoundsChanged = { coordinator.hudBoundsInRoot = it },
                    onToggleInspectMode = {
                        coordinator.inspectModeEnabled = !coordinator.inspectModeEnabled
                    },
                    onToggleTimeline = windowController.onToggleTimeline,
                    onOpenReviewPanel = {
                        if (agentConfigured || !pushAvailable) {
                            windowController.openPanel()
                        } else {
                            windowController.openForAgentConfiguration()
                        }
                    },
                    onFlushQueued = {
                        if (store.effectiveConversationId().isBlank()) {
                            windowController.openForAgentConfiguration()
                        } else {
                            scope.launch { store.flushQueued() }
                        }
                    },
                )
            }

            val notice = store.activityNotice
            if (notice != null && !overviewOpen && !hideForAudience) {
                ReviewActivityNoticeBar(
                    notice = notice,
                    onDismiss = { store.dismissNotice(notice.id) },
                    onOpenReviewPanel = {
                        store.dismissNotice(notice.id)
                        // Only chase a Conversation ID when one would change anything. With
                        // no push command the panel's red "not configured" banner is an
                        // error about a feature that is not on offer.
                        if (agentConfigured || !pushAvailable) {
                            windowController.openPanel()
                        } else {
                            windowController.openForAgentConfiguration()
                        }
                    },
                )
            }

            if (pending != null) {
                // Read once, when the composer opens: the slide's number can change while the author types.
                val pendingSlideId = remember(pending) { windowController.slideIdProvider?.invoke(pending.sceneIndex) }
                AnchoredCommentComposerPopup(
                    pending = pending,
                    entryPoint = coordinator.composerEntryPoint,
                    slideDensity = coordinator.stageDensity,
                    store = store,
                    themePresetName = preset.name,
                    outerBoundsInRoot = outerBoundsInRoot,
                    stageBoundsInRoot = coordinator.stageBoundsInRoot,
                    noteState = composerNoteState,
                    convIdState = rememberComposerConversationIdField(windowController),
                    deckId = windowController.deckIdProvider(),
                    deckFilePath = windowController.deckFilePathProvider(),
                    slideId = pendingSlideId,
                    // The click outside that closes the composer may have opened a pin first: the pin then stays.
                    onDismiss = { _ ->
                        if (coordinator.pendingSelection != null || coordinator.selectedPinCommentId == null) {
                            dismissComposerPreservingDraft()
                        }
                    },
                    onSubmit = { comment, dispatchImmediate, pngBytes ->
                        rebuildRestoredSelection = null
                        lastSeenPending = null
                        val submittedNote = composerNoteState.text.toString()
                        coordinator.clearComposerDraft()
                        composerNoteState.setTextAndPlaceCursorAtEnd("")
                        coordinator.dismissActivePopups()
                        scope.launch {
                            // Not cancellable: the scope can end while the queue is busy, and the
                            // note must still come back.
                            withContext(NonCancellable) {
                                val saved = store.submitComment(
                                    comment = comment,
                                    dispatchImmediate = dispatchImmediate,
                                    pngBytes = pngBytes,
                                )
                                if (saved == null) {
                                    // The queue was busy and nothing was written. A notice alone
                                    // would leave the author retyping a note they had already
                                    // sent, so the draft comes back.
                                    coordinator.restoreComposerDraft(store.storyboardDir, submittedNote)
                                }
                            }
                        }
                    },
                )
            }

            val activePinId = coordinator.selectedPinCommentId
            val activePinComment = currentSlideComments.firstOrNull { it.id == activePinId }
            // The comment was resolved or belongs to another build step: its popup is gone, so the pin is no
            // longer selected. Otherwise the next Esc would go to a popup nobody sees.
            SideEffect {
                if (activePinId != null && activePinComment == null) coordinator.selectedPinCommentId = null
            }
            if (activePinComment != null && pending == null) {
                AnchoredSelectedPinPopup(
                    comment = activePinComment,
                    displayNumber = reviewDisplayNumber(store.comments, activePinComment.id),
                    outerBoundsInRoot = outerBoundsInRoot,
                    stageBoundsInRoot = coordinator.stageBoundsInRoot,
                    stageFormatSize = coordinator.stageFormatSize,
                    slideDensity = coordinator.stageDensity,
                    agentConfigured = agentConfigured,
                    pushAvailable = pushAvailable,
                    delivering = activePinComment.id in store.deliveringIds,
                    claimed = activePinComment.id in store.claimedIds,
                    onReleaseClaim = {
                        scope.launch { store.releaseClaim(activePinComment.id) }
                        coordinator.dismissActivePopups()
                    },
                    // The click outside that closes this popup may have opened another pin first: that one stays.
                    onClose = { _ ->
                        if (coordinator.selectedPinCommentId == activePinComment.id) coordinator.dismissActivePopups()
                    },
                    onDelete = {
                        store.deleteComment(activePinComment.id)
                        coordinator.selectedPinCommentId = null
                    },
                    onMarkApplied = {
                        store.markCommentApplied(activePinComment.id)
                        coordinator.selectedPinCommentId = null
                    },
                    onRetry = {
                        if (store.effectiveConversationId().isBlank()) {
                            coordinator.dismissActivePopups()
                            windowController.openForAgentConfiguration()
                        } else {
                            scope.launch { store.retryComment(activePinComment.id) }
                        }
                    },
                    onConfigureAgent = {
                        coordinator.dismissActivePopups()
                        windowController.openForAgentConfiguration()
                    },
                    onCopyPrompt = {
                        scope.launch { store.copyPromptToClipboardAsync(listOf(activePinComment)) }
                    },
                )
            }
        }
    }
}

@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.ui.shortcut.StudioFocusRegionTracker
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.bnorm.storyboard.easel.overview.OverviewVisibility
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.document.DEFAULT_INSPECTOR_WIDTH_DP
import dev.sebastiano.ciacola.document.DeckClipControls
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.document.staysOn
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.insights.StudioInsightsController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import dev.sebastiano.ciacola.review.ReviewAgentRequester
import dev.sebastiano.ciacola.review.ReviewAnimationRequest
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.stopPlayOncePreview
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.ui.InspectorSectionState
import dev.sebastiano.ciacola.ui.PendingTextEdits
import dev.sebastiano.ciacola.ui.StudioChangeCue
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioCommandGate
import dev.sebastiano.ciacola.ui.shortcut.StudioKeyPresses
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import java.nio.file.Path
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import dev.sebastiano.ciacola.studio.warmup.WarmUpNoticePosition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

const val DEFAULT_STUDIO_INSPECTOR_WIDTH_DP = DEFAULT_INSPECTOR_WIDTH_DP
const val MIN_STUDIO_INSPECTOR_WIDTH_DP = 320f
const val MAX_STUDIO_INSPECTOR_WIDTH_DP = 520f

/**
 * Where the divider above Speaker Notes sits by default: the share of the inspector's height under
 * the tab row that the Design or Animate tab takes. Speaker Notes take the rest.
 */
const val DEFAULT_SPEAKER_NOTES_SPLIT_FRACTION = 0.7f
const val MIN_SPEAKER_NOTES_SPLIT_FRACTION = 0.05f
const val MAX_SPEAKER_NOTES_SPLIT_FRACTION = 0.95f

/** A saved split position made safe to use: finite and inside the allowed range, else the default. */
fun sanitizeSpeakerNotesSplitFraction(fraction: Float): Float =
    fraction.takeIf { it.isFinite() }
        ?.coerceIn(MIN_SPEAKER_NOTES_SPLIT_FRACTION, MAX_SPEAKER_NOTES_SPLIT_FRACTION)
        ?: DEFAULT_SPEAKER_NOTES_SPLIT_FRACTION

/** Below this window width the right inspector is clamped to [NARROW_WINDOW_INSPECTOR_WIDTH_DP]. */
const val NARROW_WINDOW_THRESHOLD_DP = 1200f
const val NARROW_WINDOW_INSPECTOR_WIDTH_DP = 320f

/** Below this window width the right inspector auto-collapses so the stage keeps breathing room. */
const val COLLAPSE_INSPECTOR_THRESHOLD_DP = 900f

/**
 * The two selection-scoped tabs of the right-hand Studio inspector.
 *
 * Deck-level surfaces live elsewhere: the theme opens as the App Bar `Theme` sheet (`F7`) and lint
 * findings open in the bottom `Issues` dock (`F8`).
 */
enum class StudioInspectorTab(
    val label: String,
    val tooltip: String,
) {
    Design(
        label = "Design",
        tooltip = "Layout, appearance, text, and parameters of the selected element",
    ),
    Animate(
        label = "Animate",
        tooltip = "Animations, timing, and stagger for the selected element, build step, or transition",
    ),
    ;

    companion object {
        /** Legacy alias for [Design] (the pre-overhaul `Element` tab). */
        val Element: StudioInspectorTab get() = Design

        /** Legacy alias for [Animate] (the pre-overhaul `Motion` tab). */
        val Motion: StudioInspectorTab get() = Animate
    }
}

/**
 * The three top-level working modes selected from the App Bar segmented control.
 *
 * - [Edit]: authoring chrome (docked timeline + `Design | Animate` inspector).
 * - [Review]: click-to-comment inspect mode with review pins and the review panel.
 * - [Present]: Clean Show Mode. Every authoring surface closes and the App Bar hides.
 */
enum class StudioMode(val label: String, val tooltip: String) {
    Edit(label = "Edit", tooltip = "Edit slides with the timeline and inspector"),
    Review(
        label = "Review",
        tooltip = "Click the stage or press " +
            "${StudioKeymap.Default.allShortcutsText(StudioActions.PinReviewComment)} to leave review comments",
    ),
    Present(
        label = "Present",
        tooltip = "Clean show mode for live presenting. " +
            "${StudioKeymap.Default.shortcutText(StudioActions.Cancel)} returns to Edit",
    ),
}

/** Plain-language persistence state shown by the App Bar save indicator. */
enum class StudioSaveState(val label: String) {
    Saved("Saved"),
    Saving("Saving…"),
    ReadOnly("Read-only"),
    Conflict("Conflict"),
    Failed("Save failed"),
    Invalid("File invalid"),

    /** The deck file did not load (broken or too new): there is nothing to save, so nothing is claimed. */
    NotLoaded("Not loaded"),
}

/**
 * Coordinates the document-backed Studio shell: App Bar mode (`Edit | Review | Present`), the
 * `Design | Animate` inspector, the deck-level Deck Theme dialog (`F7`), the bottom Issues dock (`F8`),
 * `F2`/`F5`/`F6`/`F9` routing, `⌘⌥1..9` deck switching, and unified `⌘Z` / `⇧⌘Z`
 * (`DeckDocumentStore.undo()` / `redo()`) with text-input focus protection.
 */
@Stable
class StudioWorkspaceController(
    store: DeckDocumentStore,
    timelineController: DocumentTimelineController,
    elementController: DocumentElementInspectorController,
    themeController: DocumentThemeInspectorController,
    lintController: DocumentDeckLintController,
    syncController: DocumentSyncController? = null,
    keyboardController: DocumentKeyboardCaptureController? = null,
    var isTextInputActiveProvider: () -> Boolean = { false },
    initialInspectorWidthDp: Float = DEFAULT_STUDIO_INSPECTOR_WIDTH_DP,
    initialSpeakerNotesSplitFraction: Float = DEFAULT_SPEAKER_NOTES_SPLIT_FRACTION,
    /** Studio command bindings shared by the menu bar and [studioCommandBindings]. */
    val keymap: StudioKeymap = StudioKeymap.Default,
    /** The key that is down now in Studio's windows: one press starts or stops presenting once. */
    val keyPresses: StudioKeyPresses = StudioKeyPresses(),
    /** Runs a command once when both a menu accelerator and a keymap binding see one key press. */
    val commandGate: StudioCommandGate = StudioCommandGate(),
) {
    var store: DeckDocumentStore by mutableStateOf(store)
    var timelineController: DocumentTimelineController by mutableStateOf(timelineController)
    var elementController: DocumentElementInspectorController by mutableStateOf(elementController)
    var themeController: DocumentThemeInspectorController by mutableStateOf(themeController)
    var lintController: DocumentDeckLintController by mutableStateOf(lintController)
    var insightsController: StudioInsightsController? by mutableStateOf(null)
    var syncController: DocumentSyncController? by mutableStateOf(syncController)
    var keyboardController: DocumentKeyboardCaptureController? by mutableStateOf(keyboardController)
    private var timelineWindowState: DocumentTimelineWindow? by mutableStateOf(null)

    /** The Story window's timeline host; its Dock button and menu dock through [dockTimelineInMainWindow]. */
    var timelineWindow: DocumentTimelineWindow?
        get() = timelineWindowState
        set(value) {
            value?.onDockInMainWindow = ::dockTimelineInMainWindow
            // Edit always has its timeline and its inspector: without either, nothing on the stage could be edited.
            value?.onDetachedWindowClosed = { if (mode == StudioMode.Edit) dockTimelineInMainWindow() }
            // The docked Issues tab's focus covers its header (the tab strip and Collapse), so Esc closes it from there.
            value?.alternateBottomModifier = Modifier
                .onFocusChanged { issuesDockHasFocus = it.hasFocus }
                .closeFocusedSurfaceOnEscape(this)
            timelineWindowState = value
        }
    var currentSlideIndexProvider: () -> Int = { timelineController.currentPresentedSceneIndex }

    var activeTab: StudioInspectorTab by mutableStateOf(StudioInspectorTab.Design)

    /** The cue on the inspector tab that a timeline click opened, so the swap is not silent (#514). */
    val inspectorTabCue: StudioChangeCue<StudioInspectorTab> = StudioChangeCue()

    /** Collapsed and expanded inspector sections, by section id, shared by the Design and Animate tabs. */
    val inspectorSections: InspectorSectionState = InspectorSectionState()

    /** The open deck and the last one that loaded, for the panel shown when the deck has nothing to show. */
    val deckFallback: StudioDeckFallback = StudioDeckFallback()

    /** Why the open deck has no slide to show (a broken file or no slides), or `null` when it has one. */
    val noUsableDeck: StudioNoUsableDeck? get() = studioNoUsableDeck(store)

    /** Typed text held outside the document; [prepareToLeaveDeck] and [saveTypingAndEndGestures] flush it. */
    val pendingTextEdits: PendingTextEdits = PendingTextEdits()
    /** Closes and restores the windows and overlays that belong to each mode ([StudioSurface]). */
    val modeSurfaces: StudioModeSurfaces = StudioModeSurfaces(noUsableDeck = { noUsableDeck })
    private var modeState: StudioMode by mutableStateOf(StudioMode.Edit)

    /**
     * The Studio mode. Every change closes and restores the surfaces of the modes ([modeSurfaces]).
     * Setting Present runs Clean Show Mode each time, even when Studio is already in Present.
     * Every path into Edit docks a timeline that is in no window ([keepTimelineInEdit]).
     * A key press that starts or stops presenting does nothing more while it is held.
     * The animated images on the slide start again with each show, and once more in Studio after it.
     */
    var mode: StudioMode
        get() = modeState
        private set(value) {
            val previous = modeState
            modeState = value
            if ((previous == StudioMode.Present) != (value == StudioMode.Present)) {
                keyPresses.spendCurrentPress()
                DeckClipControls.requestRestart()
            }
            modeSurfaces.onModeChanged(previous, value)
            if (value == StudioMode.Present) modeSurfaces.cleanShow()
            keepTimelineInEdit()
        }

    /**
     * The Review panel toggle for its shortcut and menu item, or null while Present refuses to open
     * the panel ([StudioModeSurfaces.mayOpen]). An open panel can always close.
     */
    val reviewPanelToggle: (() -> Unit)?
        get() = onToggleReviewPanel?.takeIf {
            isReviewPanelOpenProvider() || modeSurfaces.mayOpen(StudioSurface.ReviewPanel, mode)
        }
    private var themeSheetOpenState: Boolean by mutableStateOf(false)
    private var insightsSettingsOpenState: Boolean by mutableStateOf(false)

    /** Whether the stage gets the keyboard when the open settings dialog closes: no control held it on open. */
    private var stageGetsFocusAfterDialog = false

    /** Whether the Deck Theme dialog is open, a modal window of its own ([StudioDeckThemeDialog]). It opens without old messages. */
    var themeSheetOpen: Boolean
        get() = themeSheetOpenState
        set(value) {
            if (value && !themeSheetOpenState && !insightsSettingsOpenState) stageGetsFocusAfterDialog = !isControlFocused
            if (value && !themeSheetOpenState) themeController.clearStatus()
            themeSheetOpenState = value
        }

    /** Whether the Insights settings dialog is open. It is a modal window of its own ([StudioInsightsSettingsDialog]). */
    var insightsSettingsOpen: Boolean
        get() = insightsSettingsOpenState
        set(value) {
            if (value && !insightsSettingsOpenState && !themeSheetOpenState) stageGetsFocusAfterDialog = !isControlFocused
            insightsSettingsOpenState = value
        }

    /** The Pair Fonts and Browse Google Fonts sheets (#39). */
    val fontSheets: StudioFontSheets = StudioFontSheets(this)
    var issuesDockOpen: Boolean by mutableStateOf(false)

    /** Whether the Issues dock (docked or standalone) holds keyboard focus, so Esc closes it ([StudioEscapeChain]). */
    var issuesDockHasFocus: Boolean by mutableStateOf(false)

    /** The panel that a keyboard toggle just opened and that takes focus as it appears ([togglePanelByKeyboard]). */
    internal var pendingPanelFocus: StudioPanel? by mutableStateOf(null)

    /** Counts requests to give the stage the keyboard once the layout settles ([restoreStageFocusSettled]). */
    internal var stageFocusRequests: Int by mutableIntStateOf(0)

    /** Whether the Keyboard Shortcuts reference dialog (Help ▸ Keyboard Shortcuts…, `F1`) is open. */
    var shortcutsDialogOpen: Boolean by mutableStateOf(false)

    /** The Studio shell's width, written in the shell's layout pass (`NaN` until its first measure). */
    var shellWidthDp: Float by mutableFloatStateOf(Float.NaN)

    /** Explicit user override for showing/hiding the right inspector (`null` = auto at `< 900dp`). */
    var inspectorCollapsedOverride: Boolean? by mutableStateOf(null)

    /** `true` while the Overview grid is open (hides the App Bar and all Studio chrome). */
    var overviewOpen: Boolean by mutableStateOf(false)

    /**
     * The Story window's Overview: opened by the App Bar button, View ▸ Overview and `⇧⌘O`, and by
     * Esc only while presenting full screen. Esc and Jump to Slide are keymap bindings
     * ([studioStageBindings]), so the Overview handles neither key by itself.
     */
    val overview: OverviewVisibility = OverviewVisibility().also {
        it.opensOnEscape = false
        it.opensQuickJumpOnKey = false
    }

    /** `true` while focus sits on Studio chrome (App Bar, Issues dock) outside the timeline. */
    var chromeHasFocus: Boolean by mutableStateOf(false)

    /**
     * `true` while any control in the Studio shell holds the keyboard: the App Bar, a banner, the
     * warm-up notice, the timeline or the stage. The shell writes it as focus moves, not after the
     * next composition, so the timeline's focus recovery never takes the keyboard from a control
     * that Tab just reached outside the timeline.
     */
    var shellHasFocus: Boolean by mutableStateOf(false)

    /** Which parts of the Story window hold keyboard focus, for the playhead keys' scope ([PlayheadKeyScope]). */
    val focusRegions: StudioFocusRegionTracker = StudioFocusRegionTracker()

    var inspectorWidthDp: Float by mutableFloatStateOf(
        initialInspectorWidthDp.coerceIn(MIN_STUDIO_INSPECTOR_WIDTH_DP, MAX_STUDIO_INSPECTOR_WIDTH_DP),
    )

    /**
     * The message the banner under the App Bar shows (see [StudioNoticeBanner]), or `null`. It stays
     * until the author dismisses it, a newer message replaces it, or another deck opens.
     */
    var notice: StudioNotice? by mutableStateOf(null)
        private set
    private var noticeSeq: Long = 0L

    var designSidecarVisibleProvider: () -> Boolean = { false }
    var setDesignSidecarVisible: (Boolean) -> Unit = {}
    var lintSidecarVisibleProvider: () -> Boolean = { false }
    var setLintSidecarVisible: (Boolean) -> Unit = {}

    var onInspectorWidthPersisted: ((Float) -> Unit)? = null

    /** Where the divider above Speaker Notes sits; see [DEFAULT_SPEAKER_NOTES_SPLIT_FRACTION]. */
    var speakerNotesSplitFraction: Float by mutableFloatStateOf(
        sanitizeSpeakerNotesSplitFraction(initialSpeakerNotesSplitFraction),
    )

    /** Saves [speakerNotesSplitFraction] after the author moves the divider above Speaker Notes. */
    var onSpeakerNotesSplitPersisted: ((Float) -> Unit)? = null

    /** Where the presentation warm-up notice sits over the stage. The user moves it by its title. */
    /** Whether the presentation warm-up notice holds keyboard focus, so Esc closes it ([StudioEscapeChain]). */
    var warmUpNoticeHasFocus: Boolean by mutableStateOf(false)

    /** Closes the presentation warm-up notice; the Studio shell sets it. */
    internal var dismissWarmUpNotice: (() -> Unit)? = null

    var warmUpNoticePosition: WarmUpNoticePosition by mutableStateOf(WarmUpNoticePosition.Default)

    /** Saves the warm-up notice position when a move ends; set by [bindWarmUpNoticePersistence]. */
    var onWarmUpNoticePositionPersisted: ((WarmUpNoticePosition) -> Unit)? = null

    /** Moves the warm-up notice to [position] and saves it, at the end of a drag or on a reset. */
    fun commitWarmUpNoticePosition(position: WarmUpNoticePosition) {
        val clamped = position.clamped()
        warmUpNoticePosition = clamped
        onWarmUpNoticePositionPersisted?.invoke(clamped)
    }

    var onTogglePresenter: (() -> Unit)? = null

    /** Whether the Presenter window is open, for View ▸ Presenter View. */
    var isPresenterOpenProvider: () -> Boolean = { false }

    /** Shows or hides the Review panel window (`F4`, View ▸ Review Panel). */
    var onToggleReviewPanel: (() -> Unit)? = null

    /** Whether the Review panel window is open, for View ▸ Review Panel. */
    var isReviewPanelOpenProvider: () -> Boolean = { false }

    /** The review comments of the open deck. A new slide does not take the id of a slide they are about. */
    var reviewStore: ReviewCommentStore? = null

    var onToggleDockedTimeline: (() -> Unit)? = null
    var onToggleDetachedTimeline: (() -> Unit)? = null
    var onSelectDeckByIndex: ((Int) -> Unit)? = null

    /** Turns review click-to-comment inspect mode on/off (wired to `ReviewStageCoordinator`). */
    var setReviewInspectMode: (Boolean) -> Unit = {}

    /** Switches to and from Review mode (`F3`, [toggleReviewMode]) regardless of which Studio pane holds focus. */
    var onToggleReviewInspect: (() -> Unit)? = null

    /** Pins a review comment to the active target when `C` or `⇧⌘M` is pressed in Review mode. */
    var onPinReviewComment: (() -> Boolean)? = null

    /**
     * Opens the review request composer aimed at element ids, primary first (empty: the slide), in
     * whatever mode Studio is in (wired to `ReviewStageCoordinator`). See [askAgentAbout].
     */
    var onAskAgentAbout: ((nodeIds: List<String>) -> Boolean)? = null

    /**
     * Opens the review request composer about one timeline animation, next to the timeline item
     * that asked (wired to `ReviewStageCoordinator`). See [askAgentAboutAnimation].
     */
    var onAskAgentAboutAnimation: ((ReviewAnimationRequest) -> Boolean)? = null

    /**
     * [askAgentAbout] and [askAgentAboutAnimation] as the hook the stage, layers and timeline
     * context menus call.
     */
    val reviewAgentRequester: ReviewAgentRequester = object : ReviewAgentRequester {
        override fun askAbout(nodeId: String?): Boolean = askAgentAbout(listOfNotNull(nodeId))

        override fun askAboutElements(nodeIds: List<String>): Boolean = askAgentAbout(nodeIds)

        override fun askAboutAnimation(request: ReviewAnimationRequest): Boolean = askAgentAboutAnimation(request)
    }

    /** Captures the currently selected element ID before entering Review mode (cleared on Edit/Present). */
    var onCaptureReviewTargetNodeId: ((String?) -> Unit)? = null

    /** Opens the review panel when entering [StudioMode.Review]. */
    var onOpenReviewPanel: (() -> Unit)? = null

    /** Closes every authoring surface for [StudioMode.Present] (Clean Show Mode). */
    var onEnterCleanShowMode: (() -> Unit)? = null

    /** Restores keyboard focus to the stage after a mode switch. */
    var onRestoreStageFocus: (() -> Unit)? = null

    /** The slide a slide command asked to show, applied once the stage has rebuilt for the edit. */
    internal val pendingSlideJump: PendingSlideJump = PendingSlideJump()

    /** Optional hook (used by tests or custom hosts) to choose/resolve an image asset path on Insert -> Image. */
    var imageAssetPicker: (() -> String?)? = null

    /** Optional hook (used by tests) supplying a chosen local [Path] for async IO import testing. */
    internal var imageFileChooser: (() -> Path?)? = null

    /** Non-null when the most recent image import failed (invalid format, read-only dir, I/O error). */
    var imageImportError: String? by mutableStateOf(null)
        internal set

    fun clearImageImportError() {
        imageImportError = null
    }

    internal var ioScope: CoroutineScope? = null
    internal val media: StudioMediaImport = StudioMediaImport(this)

    /**
     * Counts pointer presses and Tab key presses anywhere in the Studio window. Studio stops putting
     * the keyboard back on the stage after a mode change once the user has moved it themselves.
     */
    var userFocusMoveCount: Int = 0
        internal set

    /** Synced from [LocalPresentingFullscreen]; hides window chrome and blocks authoring shortcuts. */
    var isFullscreenPresenting: Boolean by mutableStateOf(false)
        internal set

    private var presenterVisibleProviderState: () -> Boolean by mutableStateOf({ false })

    /** Reports whether the companion Presenter View window (`F2`) is currently open. */
    var isPresenterVisibleProvider: () -> Boolean
        get() = presenterVisibleProviderState
        set(value) {
            if (presenterVisibleProviderState !== value) {
                presenterVisibleProviderState = value
            }
        }

    /**
     * Unified audience-presenting predicate covering Clean Show Mode ([StudioMode.Present]),
     * fullscreen presenting, and audience presenting with Presenter View open.
     */
    val isAudiencePresenting: Boolean
        get() = mode == StudioMode.Present || isFullscreenPresenting || isPresenterVisibleProvider()

    /**
     * `true` when the Story stage is in front of an audience: Clean Show Mode ([StudioMode.Present])
     * or fullscreen presenting. Agent feedback (Ask Agent, the review composer and pin popups, agent
     * replies read from disk, and deck sync notices) stays hidden then. Unlike [isAudiencePresenting],
     * an open Presenter View alone does not count: the author can keep it open while editing or
     * reviewing, and the Story window then still shows Studio, not the audience view.
     */
    val isStageShownToAudience: Boolean
        get() = mode == StudioMode.Present || isFullscreenPresenting

    /** [isStageShownToAudience] as one stable lambda, for hosts that take a `() -> Boolean` provider. */
    val stageShownToAudienceProvider: () -> Boolean = { isStageShownToAudience }

    /**
     * `true` when edit-time timeline playhead/location/snapshot syncing should pause because
     * presenting is active and the timeline is not visibly shown for editing.
     */
    val isTimelineBackgroundSyncPaused: Boolean
        get() = mode == StudioMode.Present ||
            isFullscreenPresenting ||
            (isPresenterVisibleProvider() && !isStudioOpen)

    internal fun syncFullscreenPresenting(fullscreen: Boolean) {
        if (isFullscreenPresenting == fullscreen) return
        isFullscreenPresenting = fullscreen
        // From Edit or Review the stage then plays as in Present, and a paused image must not stay paused after it.
        if (mode != StudioMode.Present) DeckClipControls.requestRestart()
        if (fullscreen) {
            timelineController.stopPlayOncePreview() // As in switchMode.
            keyboardController?.exitInteractive()
            lintController.pauseForPresenting()
            insightsController?.pauseForPresenting()
        }
    }

    /**
     * Reports whether the Story stage currently owns keyboard focus. The stage keys' bindings
     * ([studioStageBindings]) read it in composition, so it must read Compose state.
     */
    var isStageFocusedProvider: () -> Boolean = { false }

    /**
     * Reports whether a control drawn over the stage (the Review HUD) holds keyboard focus. Studio
     * never takes the keyboard back for the stage from it.
     */
    var isStageOverlayFocusedProvider: () -> Boolean = { false }

    /** Reports whether stage chrome or Review inspect/pin state blocks Enter-to-edit. */
    var inlineEditBlockedProvider: () -> Boolean = { false }

    /** Notifies listeners (e.g., review target tracking) when the active slide changes. */
    var onActiveSlideChanged: ((String?) -> Unit)? = null

    init {
        bindControllerHooks()
        bindModeSurfaces()
    }

    /** Shows [message] in the banner under the App Bar, replacing any earlier one. */
    fun showNotice(message: String, kind: StudioNotice.Kind, file: Path? = null) {
        noticeSeq += 1L
        notice = StudioNotice(noticeSeq, message, kind, file)
    }

    /** Removes the banner message [seq], or any message when [seq] is `null`. */
    fun dismissNotice(seq: Long? = null) {
        if (seq == null || notice?.seq == seq) notice = null
    }

    /** Removes a message about an earlier edit (not an error or a file), once a later edit, Undo or Redo makes it stale. */
    internal fun dismissEditNotice() {
        if (notice?.kind != StudioNotice.Kind.Error && notice?.file == null) notice = null
    }

    fun updateBindings(
        newStore: DeckDocumentStore,
        newTimelineController: DocumentTimelineController,
        newElementController: DocumentElementInspectorController,
        newThemeController: DocumentThemeInspectorController,
        newLintController: DocumentDeckLintController,
        newSyncController: DocumentSyncController?,
        newKeyboardController: DocumentKeyboardCaptureController? = keyboardController,
    ) {
        swapControllers(
            newStore, newTimelineController, newElementController, newThemeController, newLintController,
            newSyncController, newKeyboardController,
        )
        insightsController?.bindLintController(newLintController)
        bindControllerHooks()
    }

    /**
     * Points the workspace at the open deck's store and controllers. It writes only this
     * workspace's snapshot state, as `rememberUpdatedState` does, so Studio's root calls it while
     * composing, before anything reads them. The root then calls [bindControllerHooks] once the frame
     * is applied, because the hooks are plain fields (#228).
     */
    internal fun swapControllers(
        newStore: DeckDocumentStore,
        newTimelineController: DocumentTimelineController,
        newElementController: DocumentElementInspectorController,
        newThemeController: DocumentThemeInspectorController,
        newLintController: DocumentDeckLintController,
        newSyncController: DocumentSyncController?,
        newKeyboardController: DocumentKeyboardCaptureController?,
    ) {
        // A banner about the deck that was open, or about one that did not open, says nothing about this deck.
        if (Snapshot.withoutReadObservation { store !== newStore }) {
            notice = null
            imageImportError = null
            Snapshot.withoutReadObservation { fontSheets.closeForNewDeck().also { overview.selection.clear() } }
        }
        store = newStore
        timelineController = newTimelineController
        elementController = newElementController
        themeController = newThemeController
        lintController = newLintController
        syncController = newSyncController
        keyboardController = newKeyboardController
    }

    /** Wires undo, redo, gesture and slide-menu hooks into the current controllers. */
    internal fun bindControllerHooks() {
        val tl = timelineController
        val el = elementController
        val th = themeController
        // Each undo step records where its edit was made, so Undo and Redo can show it.
        store.historyTargetProvider = { currentHistoryTarget() }
        tl.onUndoRequest = { undo() }
        tl.onRedoRequest = { redo() }
        tl.onBeforeBeginGesture = { commitOtherActiveGestures(except = tl) }
        tl.onBeforeBuildStepEdit = { pendingTextEdits.flushAll() }
        // A build, beat or transition clicked in the timeline is edited in Animate; stage
        // selections leave the tab alone (#171). When the click swaps the tab, the tab shows a cue (#514).
        tl.onPointerSelection = { if (mode == StudioMode.Edit) showTabWithCue(StudioInspectorTab.Animate) }
        tl.onAddAnimationRequest = { nodeId -> openAddAnimationForNode(nodeId) }
        registerSlideMenus()
        el.onUndoRequest = { undo() }
        el.onRedoRequest = { redo() }
        el.onBeforeBeginGesture = { commitOtherActiveGestures(except = el) }
        th.onUndoRequest = { undo() }
        th.onRedoRequest = { redo() }
        th.onBeforeBeginGesture = { commitOtherActiveGestures(except = th) }
    }

    /**
     * Commits any dangling open gesture transaction on sibling controllers before starting a new
     * edit so slider/drag transactions never lock out cross-pane edits or fragment undo.
     */
    fun commitOtherActiveGestures(except: Any? = null) {
        if (except !== timelineController && timelineController.hasActiveGesture) {
            timelineController.commitActiveGesture()
        }
        if (except !== elementController && elementController.hasActiveTransaction) {
            elementController.commitGesture()
        }
        if (except !== themeController && themeController.hasActiveTransaction) {
            themeController.commitGesture()
        }
    }

    val isStudioOpen: Boolean
        get() = timelineWindow?.authoringActive == true

    /**
     * Whether the stage is Studio's: the timeline drives it and clicks select on it. Full screen opened
     * from Edit keeps the authoring chrome open but hidden, and the stage then plays as in Present.
     */
    val isStudioOnStage: Boolean
        get() = isStudioOpen && !isFullscreenPresenting

    /** Whether full timeline tracks are open (expanded docked tracks or detached F6 window). */
    val isTimelineTracksOpen: Boolean
        get() = (timelineWindow?.dockedInStoryWindow == true &&
            timelineWindow?.timelineExpanded == true &&
            !issuesDockOpen) ||
            timelineWindow?.detachedWindowVisible == true

    /** `true` when the App Bar owns the window chrome (not presenting, not in Overview). */
    val isAppBarActive: Boolean
        get() = mode != StudioMode.Present && !overviewOpen

    /** Stage clicks select nodes in Edit mode on either inspector tab (never while reviewing or fullscreen presenting). */
    val isElementPickingEnabled: Boolean
        get() = isStudioOpen && mode == StudioMode.Edit && !isFullscreenPresenting

    val isDesignEditorVisible: Boolean
        get() = themeSheetOpen || designSidecarVisibleProvider()

    val isLinterVisible: Boolean
        get() = issuesDockOpen || lintSidecarVisibleProvider()

    val isAnyAuthoringToolOpen: Boolean
        get() = isStudioOpen || themeSheetOpen || insightsSettingsOpen || issuesDockOpen ||
            designSidecarVisibleProvider() || lintSidecarVisibleProvider()

    /**
     * Expanded or floating authoring panels (excludes the collapsed docked Timeline strip so
     * Presenter View's pre-show warning doesn't fire when only the minimal Edit header is present).
     */
    val hasExpandedAuthoringTools: Boolean
        get() = isTimelineTracksOpen || isDesignEditorVisible || insightsSettingsOpen || isLinterVisible

    // Derived, so a window resize recomposes their readers only when a breakpoint is crossed (#236).
    private val effectiveInspectorWidthState = derivedStateOf { effectiveInspectorWidthFor(inspectorWidthDp, shellWidthDp) }
    private val inspectorVisibleState = derivedStateOf { !isInspectorCollapsedForWidth(shellWidthDp, inspectorCollapsedOverride) }

    /** Inspector width after the narrow-window clamp (`< 1200dp` → at most `320dp`). */
    val effectiveInspectorWidthDp: Float
        get() = effectiveInspectorWidthState.value

    /** Whether the right-hand inspector pane is currently shown (`auto-collapsed` below 900dp unless toggled open). */
    val isInspectorVisible: Boolean
        get() = inspectorVisibleState.value

    fun toggleInspector() {
        val nextVisible = !isInspectorVisible
        val autoVisible = shellWidthDp.isNaN() || shellWidthDp >= COLLAPSE_INSPECTOR_THRESHOLD_DP
        inspectorCollapsedOverride = if (nextVisible == autoVisible) null else !nextVisible
    }

    val saveState: StudioSaveState
        get() = studioSaveStateFor(store, syncController?.takeIf { it.store === store }?.syncState ?: store.sync)

    /** Shows [tab] for a change the user made somewhere else, with a cue on the tab when it changes. */
    private fun showTabWithCue(tab: StudioInspectorTab) {
        if (activeTab == tab) return
        activeTab = tab
        inspectorTabCue.show(tab)
    }

    fun selectTabInStudio(tab: StudioInspectorTab) {
        val tw = timelineWindow
        if (tw != null && !tw.authoringActive) {
            tw.dockedInStoryWindow = true
        }
        if (mode == StudioMode.Present) mode = StudioMode.Edit
        activeTab = tab
    }

    /**
     * Switches the App Bar mode. `Edit` docks the timeline, `Review` enables click-to-comment inspect
     * mode with the review panel, and `Present` enters Clean Show Mode.
     */
    fun switchMode(target: StudioMode) {
        // Review and Present need a slide: with a broken or empty deck, Studio stays in Edit.
        if (target != StudioMode.Edit && noUsableDeck != null) return
        if (target != mode) {
            when {
                target == StudioMode.Present -> CiacolaLoggers.Present.info("Entering Present mode from {} mode", mode)
                mode == StudioMode.Present -> CiacolaLoggers.Present.info("Leaving Present mode for {} mode", target)
                else -> Unit
            }
        }
        if (target != mode) timelineController.stopPlayOncePreview() // It would cover the slide in the new mode.
        when (target) {
            StudioMode.Edit -> {
                onCaptureReviewTargetNodeId?.invoke(null)
                setReviewInspectMode(false)
            }

            StudioMode.Review -> {
                saveTypingAndEndGestures()
                val capturedNodeId = elementController.selectedNodeId // After the save: a typed Id renames it.
                elementController.selectNode(null)
                onCaptureReviewTargetNodeId?.invoke(capturedNodeId)
                // Reviewing is stage-first: fold the editing chrome so pins and comments get the room.
                timelineWindow?.dockedInStoryWindow = false
                setReviewInspectMode(true)
                onOpenReviewPanel?.invoke()
            }

            StudioMode.Present -> {
                // The keys belong to the deck now, also when a specimen was entered in Edit.
                keyboardController?.exitInteractive()
                lintController.pauseForPresenting()
                insightsController?.pauseForPresenting()
                onCaptureReviewTargetNodeId?.invoke(null)
                saveTypingAndEndGestures() // Before the panels close.
                elementController.selectNode(null)
                setReviewInspectMode(false)
                onEnterCleanShowMode?.invoke()
            }
        }
        mode = target
        onRestoreStageFocus?.invoke()
    }

    /** `F3`: switches to Review mode, or back to Edit from Review (#197). */
    fun toggleReviewMode() {
        switchMode(if (mode == StudioMode.Review) StudioMode.Edit else StudioMode.Review)
    }

    /** Records an externally entered Clean Show Mode (e.g. the Presenter readiness banner). */
    fun markPresentMode() {
        if (noUsableDeck != null) return
        timelineController.stopPlayOncePreview() // As in switchMode.
        keyboardController?.exitInteractive()
        lintController.pauseForPresenting()
        insightsController?.pauseForPresenting()
        mode = StudioMode.Present
    }

    /** Leaves Present mode when an authoring tool reopens (e.g. `F9`). */
    fun syncModeWithOpenTools() {
        if (mode == StudioMode.Present && (isStudioOpen || themeSheetOpen || insightsSettingsOpen || issuesDockOpen)) {
            mode = StudioMode.Edit
        }
    }

    fun toggleDesignSystemEditor() {
        if (mode != StudioMode.Present) {
            setDesignSidecarVisible(false)
            if (themeSheetOpen) {
                closeDeckThemeDialog()
            } else if (modeSurfaces.mayOpen(StudioSurface.DeckThemeDialog, mode)) {
                insightsSettingsOpen = false
                themeSheetOpen = true
            }
        } else {
            val open = designSidecarVisibleProvider()
            if (open || modeSurfaces.mayOpen(StudioSurface.DeckThemeSideWindow, mode)) setDesignSidecarVisible(!open)
        }
    }

    fun openInsightsSettings() {
        if (mode == StudioMode.Present) {
            mode = StudioMode.Edit
        }
        themeSheetOpen = false
        setDesignSidecarVisible(false) // Or it would turn into the Deck Theme dialog, over this one.
        insightsSettingsOpen = true
    }

    fun closeInsightsSettings() {
        if (!insightsSettingsOpen) return
        insightsSettingsOpen = false
        returnFocusAfterDialog()
    }

    /** Closes the Deck Theme dialog: `Esc`, `F7`, its Close button or its window's close button. */
    fun closeDeckThemeDialog() {
        if (!themeSheetOpen) return
        themeSheetOpen = false
        returnFocusAfterDialog()
    }

    /**
     * Gives the keyboard back where it was when a settings dialog opened. The Studio window keeps its
     * focused control while a modal dialog is open, so a control needs no help here. In every other case
     * the stage gets the keyboard: the stage had it, or it was on the slide surface around the stage,
     * on a focus fallback, or nowhere.
     */
    private fun returnFocusAfterDialog() {
        if (stageGetsFocusAfterDialog) restoreStageFocusSettled()
        stageGetsFocusAfterDialog = false
    }

    fun showIssuesDock() {
        if (!modeSurfaces.mayOpen(StudioSurface.IssuesDock, StudioMode.Edit)) return
        if (mode == StudioMode.Present) {
            mode = StudioMode.Edit
        }
        setLintSidecarVisible(false)
        issuesDockOpen = true
    }

    fun toggleDeckLinter() {
        if (mode != StudioMode.Present) {
            setLintSidecarVisible(false)
            if (issuesDockOpen || modeSurfaces.mayOpen(StudioSurface.IssuesDock, mode)) issuesDockOpen = !issuesDockOpen
        } else {
            val open = lintSidecarVisibleProvider()
            if (open || modeSurfaces.mayOpen(StudioSurface.IssuesSideWindow, mode)) setLintSidecarVisible(!open)
        }
    }

    fun toggleDockedTimeline() {
        val custom = onToggleDockedTimeline
        if (custom != null) {
            custom()
        } else {
            timelineWindow?.let { tw ->
                val next = !tw.dockedInStoryWindow
                tw.dockedInStoryWindow = next
                if (next) tw.detachedWindowVisible = false
            }
        }
        syncModeWithOpenTools()
    }

    /**
     * Toggles the Timeline tracks (`F9` / App Bar Timeline button):
     * - in `Edit` mode with a docked timeline, switches away from `Issues` (if open) or toggles
     *   [DocumentTimelineWindow.timelineExpanded] between the compact header band and full tracks;
     * - in `Edit` mode with an undocked/detached timeline, docks and expands it;
     * - in `Review` or `Present` mode, enters `Edit` mode with the docked timeline expanded.
     */
    fun toggleStudioTimeline() {
        val custom = onToggleDockedTimeline
        if (custom != null) {
            custom()
            syncModeWithOpenTools()
            return
        }
        val tw = timelineWindow
        if (mode != StudioMode.Edit) {
            switchMode(StudioMode.Edit)
            issuesDockOpen = false
            if (tw != null) {
                tw.detachedWindowVisible = false
                tw.dockedInStoryWindow = true
                tw.timelineExpanded = true
            }
            return
        }
        if (tw != null) {
            if (!tw.dockedInStoryWindow) {
                tw.detachedWindowVisible = false
                tw.dockedInStoryWindow = true
                issuesDockOpen = false
                tw.timelineExpanded = true
            } else if (issuesDockOpen) {
                issuesDockOpen = false
                tw.timelineExpanded = true
            } else {
                tw.toggleTimelineExpanded()
            }
        }
        syncModeWithOpenTools()
    }

    /**
     * Opens [nodeId] in the `Design` tab (jumping to its slide/beat). The Issues dock stays open so
     * the list and its context remain visible while the node is edited.
     */
    fun openNodeInElementInspector(
        nodeId: String?,
        animatic: Animatic,
        scope: CoroutineScope,
        sceneIndex: Int? = null,
        beatIndex: Int? = null,
    ) {
        if (sceneIndex != null && beatIndex != null) {
            val target = Storyboard.Index(sceneIndex = sceneIndex, frameIndex = beatIndex)
            if (!animatic.staysOn(target) && target in animatic.storyboard.indices) {
                scope.launch { animatic.jumpTo(target) }
            }
        }
        if (mode == StudioMode.Review) {
            setReviewInspectMode(false)
            mode = StudioMode.Edit
        }
        selectTabInStudio(StudioInspectorTab.Design)
        elementController.selectNode(nodeId)
    }

    /** Picks or imports an image asset relative to the deck's asset root (returns `null` when cancelled or on error). */
    internal fun pickImageAssetForInsert(): String? = pickImageAssetForInsertImpl()

    /** Inserts a new Image node at [targetStagePoint], running file I/O on [Dispatchers.IO] when [ioScope] is attached. */
    internal fun insertImageFromPicker(
        targetStagePoint: Offset? = null,
        imageSrc: String? = null,
    ): String? = insertImageFromPickerImpl(targetStagePoint, imageSrc)

    /** Inserts a new default [kind] element onto the active slide in Edit mode (one undo step). */
    fun insertElement(kind: InsertElementKind, imageSrc: String? = null): String? =
        insertElementImpl(kind, imageSrc)

    /** Inserts a clean new slide after the active slide in Edit mode (one undo step). */
    fun insertSlide(): String? = insertSlideImpl()

    /** Switches to the Animate inspector for [nodeId] and opens its Add Animation menu. */
    fun openAddAnimationForNode(nodeId: String? = elementController.selectedNodeId) =
        openAddAnimationForNodeImpl(nodeId)

    /**
     * Ask Agent (`⌥⌘M` / `Ctrl+Alt+M`, Edit ▸ Ask Agent…, and the element context menus): opens the
     * review request composer aimed at [nodeIds], by default the whole selection with the primary
     * element first. Several ids open one composer about all of them; none asks about the slide.
     * The selection is left as it is. It stays in the current mode: the composer is the same one
     * Review mode uses, so this adds a way in, not a way to send. Returns false when presenting or
     * when the composer cannot open.
     */
    fun askAgentAbout(nodeIds: List<String> = elementController.editTargetIds()): Boolean {
        if (isStageShownToAudience) return false
        val open = onAskAgentAbout ?: return false
        // The composer takes the keyboard: no typed text and no half-finished drag stays open under it.
        return open(saveTypingAndEndGestures(nodeIds))
    }

    /**
     * "Ask Agent…" on a timeline bar or beat tick: opens the same review composer as [askAgentAbout],
     * about that animation, next to the timeline item. Returns false when presenting or when the
     * composer cannot open.
     */
    fun askAgentAboutAnimation(request: ReviewAnimationRequest): Boolean {
        if (isStageShownToAudience) return false
        val open = onAskAgentAboutAnimation ?: return false
        val animation = request.animation
        // Another slide can have an element with the same id, and a typed Id does not rename that one.
        val onActiveSlide = (animation.nodeSlideId ?: animation.slideId) == elementController.activeSlideId
        val savedId = saveTypingAndEndGestures(listOfNotNull(animation.nodeId)).firstOrNull()
        return open(if (onActiveSlide) request.copy(animation = animation.copy(nodeId = savedId)) else request)
    }

    /** Whether [openAddTransition] can run: Edit mode, a writable deck, and a next slide. */
    val canAddTransition: Boolean
        get() = canAddTransitionImpl()

    /** Opens the Type picker of the transition from the slide on stage to the next one (Edit ▸ Add Transition…). */
    fun openAddTransition(): Boolean = openAddTransitionImpl()

    /** Adds a Build Step at the end of the presented slide (`⇧⌘B` / `Ctrl+Shift+B`, Edit ▸ Add Build Step). */
    fun addBuildStep(): Boolean = addBuildStepImpl()

    /**
     * `true` from the start of an undoable gesture until it is committed or cancelled, in Timeline,
     * Element, Theme, or Store. A stage move drag counts too: it writes nothing to the store until
     * release, so it opens no transaction, but it commits one undo step.
     *
     * A snapshot observer of this value sees every change: the three snapshot-backed signals (the
     * store's open transaction, which every other Element and Theme gesture opens, the timeline
     * gesture, and the stage drag preview) are always read, before the plain fields of the
     * inspector controllers.
     */
    val hasAnyActiveGesture: Boolean
        get() {
            val storeOpen = store.hasOpenTransaction
            val timelineOpen = timelineController.hasActiveGesture
            val stageDragOpen = elementController.dragPreviewNodeId != null
            return storeOpen || timelineOpen || stageDragOpen ||
                elementController.hasActiveTransaction ||
                themeController.hasActiveTransaction
        }

    /** Cancels any active gesture transaction across Timeline, Element, Theme, or Store. */
    fun cancelAnyActiveGesture(): Boolean = cancelAnyActiveGestureImpl()

    /**
     * Unified undo on [DeckDocumentStore]. Mid-gesture undo cancels the active gesture first, except
     * a live inspector text edit, which is committed so this undoes it as one step (and redo restores it).
     * While the stage text editor is open it does nothing, so the edit stays open with its text.
     */
    fun undo(): Boolean = undoImpl()

    /** Unified redo on [DeckDocumentStore]. */
    fun redo(): Boolean = redoImpl()

    /** Opens or closes the Overview grid. */
    fun toggleOverview() {
        overview.toggle()
    }

    /**
     * Runs [action] through [commandGate], so a menu-bar accelerator and this window's keymap
     * binding seeing the same key press run it once. A held key that ran one of the [OncePerPressCommands]
     * does nothing more in the menu bar either.
     */
    fun runCommand(action: JewelAction, origin: StudioCommandGate.Origin, block: () -> Unit): Boolean {
        // A deck with nothing to show refuses the commands that need a slide (StudioNoUsableDeck.allows).
        if (!noUsableDeck.allows(action)) return false
        val menuKey = commandGate.currentKeyEvent.takeIf { origin == StudioCommandGate.Origin.Menu }
        if (menuKey != null && keyPresses.isRepeatForMenuBar(menuKey)) return false
        return commandGate.run(action.id, origin) {
            if (action in OncePerPressCommands) {
                // The window's shortcut host did not run a command of the menu bar, so it would run the next repeat.
                if (menuKey != null) keyPresses.spendCurrentPress() else keyPresses.markRanOnce()
            }
            block()
        }
    }

    /** Whether a text field or inline stage text edit holds the keyboard (document undo must yield). */
    val isTextEditingActive: Boolean
        get() = isTextInputActiveProvider() ||
            elementController.textInputHasFocus ||
            elementController.inlineEditingNodeId != null

    /** Whether an entered `"interactive": "keyboard"` specimen holds capture (it keeps all keys but Esc). */
    val isKeyboardCapturedBySpecimen: Boolean
        get() = keyboardController?.isCaptured == true

    /** Labels such as `Timeline Tracks (F9)` for each open authoring tool, with keys from [keymap]. */
    fun openAuthoringToolLabels(reviewInspectOpen: Boolean): List<String> = buildList {
        if (isTimelineTracksOpen) add(StudioActions.Timeline)
        if (isDesignEditorVisible) add(StudioActions.DeckTheme)
        if (isLinterVisible) add(StudioActions.Issues)
        if (reviewInspectOpen) add(StudioActions.SwitchReviewEdit)
    }.map { action -> keymap.labelWithShortcut(readinessName(action), action) }

    /** `F3` is a toggle, but the readiness list names what is open: Review mode. */
    private fun readinessName(action: JewelAction): String =
        if (action == StudioActions.SwitchReviewEdit) "Review Mode" else action.title

    /** Detaches the timeline into its own window, or docks it back in the main window (`F6`). */
    fun toggleDetachedTimeline() {
        val custom = onToggleDetachedTimeline
        if (custom != null) {
            custom()
        } else {
            timelineWindow?.let { tw ->
                if (tw.detachedWindowVisible) {
                    dockTimelineInMainWindow()
                } else if (StudioSurface.DetachedTimeline.isAllowedOn(noUsableDeck)) { // F6 in Present leaves Present below.
                    tw.dockedInStoryWindow = false
                    tw.detachedWindowVisible = true
                }
            }
        }
        syncModeWithOpenTools()
    }

    /** Docks the detached timeline back in the main window with the Timeline tab (not Issues) showing. */
    fun dockTimelineInMainWindow() {
        val tw = timelineWindow ?: return
        issuesDockOpen = false
        tw.dockInMainWindow()
        syncModeWithOpenTools()
    }
}

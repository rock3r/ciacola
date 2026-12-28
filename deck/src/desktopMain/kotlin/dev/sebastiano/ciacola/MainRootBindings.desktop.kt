package dev.sebastiano.ciacola

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.EaselWindow
import dev.sebastiano.ciacola.decks.DECKS_DIR_SYSTEM_PROPERTY
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.resolveDeckSource
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintWindow
import dev.sebastiano.ciacola.presenter.PresenterController
import dev.sebastiano.ciacola.presenter.PresenterWindow
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.review.SlideReviewWindow
import dev.sebastiano.ciacola.studio.ActiveDeckSession
import dev.sebastiano.ciacola.studio.StudioDeckSessionHolder
import dev.sebastiano.ciacola.studio.StudioSurface
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.followDeckUsability
import dev.sebastiano.ciacola.studio.stepSlides
import dev.sebastiano.ciacola.studio.studioCommandBindings
import dev.sebastiano.ciacola.studio.studioStageBindings
import dev.sebastiano.ciacola.studio.wireReviewAndWorkspaceCallbacks
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope

/**
 * Returns one lambda, the same in every composition, that calls the latest [provider].
 *
 * Give it to a plain field that a `SideEffect` sets. The field then never keeps an old lambda, and
 * a reader in composition still sees each new [provider] through [rememberUpdatedState] (#228).
 */
@Composable
internal fun <T> rememberLatestProvider(provider: () -> T): () -> T {
    val latest by rememberUpdatedState(provider)
    return remember { { latest() } }
}

/**
 * Whether a text field, the inline text editor, the review composer or an open review pin, the
 * quick slide jump or the Presenter's notes editor holds the keyboard. Studio's keys yield to it. The
 * notes editor counts only while the Presenter window has focus: an open one leaves the Story window's keys on.
 */
internal fun isStudioTextInputActive(
    textInputTracker: AuthoringTextInputFocusTracker,
    elementController: DocumentElementInspectorController,
    reviewStageCoordinator: ReviewStageCoordinator,
    presenter: PresenterController?,
): Boolean =
    textInputTracker.hasFocusedTextInput ||
        elementController.textInputHasFocus ||
        elementController.inlineEditingNodeId != null ||
        reviewStageCoordinator.pendingSelection != null ||
        reviewStageCoordinator.selectedPinCommentId != null ||
        presenter?.jumpDialogOpen == true ||
        presenter?.notesEditorTakesKeys == true

/**
 * Every Studio key of the Story window: Studio's commands, the stage keys and the presenter's stage
 * keys. Outermost first: the nearer binding wins where actions share a key (Esc, Enter, Space, arrows).
 */
@Composable
internal fun rememberStoryShortcutBindings(
    studioWorkspace: StudioWorkspaceController,
    presenterWindow: PresenterWindow,
    animaticProvider: () -> Animatic?,
    appScope: CoroutineScope,
): Modifier {
    val latestAnimatic = rememberLatestProvider(animaticProvider)
    return remember(studioWorkspace, presenterWindow) {
        Modifier.studioCommandBindings(studioWorkspace)
            .studioStageBindings(studioWorkspace, onStepSlide = { latestAnimatic()?.stepSlides(it, appScope) })
            .then(presenterWindow.stageShortcutBindings)
    }
}

/**
 * Wires the Studio root's callbacks and providers into [studioWorkspace] and the Review stage.
 *
 * The fields it sets are plain fields, so it sets them once each frame is applied, never while
 * composing (#228). [isAnyTextInputActive] should come from [rememberLatestProvider], so that a
 * reader in composition never keeps an old one.
 */
@Composable
internal fun BindStudioRootCallbacks(
    studioWorkspace: StudioWorkspaceController,
    reviewStageCoordinator: ReviewStageCoordinator,
    stageInspectionRegistry: StageInspectionRegistry,
    reviewWindowRef: CommittedWindowRef<SlideReviewWindow>,
    themeWindow: EaselWindow,
    lintWindow: DocumentDeckLintWindow,
    presenterWindowProvider: () -> PresenterWindow?,
    isAnyTextInputActive: () -> Boolean,
    documentRevision: () -> Long,
    onSelectDeckByIndex: (Int) -> Unit,
    closeAuthoringChrome: () -> Unit,
    restoreStageFocus: () -> Unit,
    appScope: CoroutineScope,
) {
    val revision = rememberLatestProvider(documentRevision)
    // Windows and docks that need a slide close while the deck has none (StudioModeSurfaces).
    LaunchedEffect(studioWorkspace) { studioWorkspace.followDeckUsability() }
    SideEffect {
        studioWorkspace.isTextInputActiveProvider = isAnyTextInputActive
        studioWorkspace.isStageFocusedProvider = { reviewStageCoordinator.stageHasFocus }
        studioWorkspace.isStageOverlayFocusedProvider = { reviewStageCoordinator.stageOverlayHasFocus }
        studioWorkspace.inlineEditBlockedProvider = {
            studioWorkspace.themeSheetOpen || studioWorkspace.insightsSettingsOpen || reviewStageCoordinator.inspectModeEnabled ||
                reviewStageCoordinator.pendingSelection != null || reviewStageCoordinator.selectedPinCommentId != null
        }
        studioWorkspace.onTogglePresenter = {
            presenterWindowProvider()?.let { window ->
                // An open window always closes; it opens only when the deck has a slide for it.
                if (window.visible || studioWorkspace.modeSurfaces.mayOpen(StudioSurface.PresenterWindow, studioWorkspace.mode)) {
                    window.visible = !window.visible
                }
            }
        }
        studioWorkspace.isPresenterOpenProvider = { presenterWindowProvider()?.visible == true }
        studioWorkspace.onSelectDeckByIndex = onSelectDeckByIndex
        studioWorkspace.designSidecarVisibleProvider = { themeWindow.visible }
        studioWorkspace.setDesignSidecarVisible = { themeWindow.visible = it }
        studioWorkspace.lintSidecarVisibleProvider = { lintWindow.visible }
        studioWorkspace.setLintSidecarVisible = { lintWindow.visible = it }
        // Comments stay with their Build Step when an edit, undo or redo renumbers the steps. Comments and
        // hidden problems stay with an element that gets another id.
        val comments = reviewWindowRef.current?.store
        val issues = studioWorkspace.lintController
        studioWorkspace.store.onDocumentCommitted = { before, after, external ->
            comments?.followDeckChange(before, after, external)
            issues.followDeckChange(before, after)
        }
        wireReviewAndWorkspaceCallbacks(
            reviewStageCoordinator = reviewStageCoordinator,
            stageInspectionRegistry = stageInspectionRegistry,
            studioWorkspace = studioWorkspace,
            reviewWindowHolderProvider = { reviewWindowRef.current },
            appScope = appScope,
            isAnyTextInputActive = isAnyTextInputActive,
            documentRevision = revision,
            closeAuthoringChrome = closeAuthoringChrome,
            restoreStageFocus = restoreStageFocus,
        )
    }
}

/** Whether [a] and [b] open the same deck: the same id and the same external file, if any. */
internal fun isSameDeckTarget(a: DeckEntry, b: DeckEntry): Boolean =
    a.id == b.id && a.externalFilePath == b.externalFilePath

/**
 * Whether choosing [target] means the deck that is [open] now.
 *
 * Two entries can name one file: a catalog deck has no path of its own, and Open… gives the same file
 * with a path. An open, writable deck holds the lock on its file. Opening that file a second time
 * would find the lock taken by this same app, and show the deck read-only. When the open deck did not
 * load or is read-only, the answer is false for another entry, so the user can try its file again.
 *
 * Open… gives an equal entry when the open deck has a path of its own. So with [fromFilePicker], the
 * answer is false for that entry too. Without it, the user chose the open deck in the deck list.
 */
internal fun opensActiveDeck(
    target: DeckEntry,
    open: ActiveDeckSession,
    decksDirProperty: String? = System.getProperty(DECKS_DIR_SYSTEM_PROPERTY),
    fromFilePicker: Boolean = false,
): Boolean {
    fun opensSameFile(): Boolean {
        val openFile = (open.source as? DeckSource.File)?.place ?: return false
        val targetFile = (resolveDeckSource(target, decksDirProperty) as? DeckSource.File)?.place ?: return false
        return isSameFile(openFile, targetFile)
    }
    // This app holds the document, also when the deck in it does not load. It loads a change of it by itself.
    if (open.documentSync != null && opensSameFile()) return true
    val canTryAgain = open.store.load != DeckLoadState.Loaded || open.store.isReadOnly
    if (isSameDeckTarget(target, open.entry)) return !(fromFilePicker && canTryAgain)
    if (canTryAgain) return false
    return opensSameFile()
}

/** Whether [a] and [b] are one file on disk, also when one of them goes through a symbolic link. */
internal fun isSameFile(a: Path, b: Path): Boolean = runCatching { Files.isSameFile(a, b) }.getOrDefault(a == b)

/**
 * The entry to open for [chosen], a file from Open…: the one in [discovered] that opens the same file,
 * so that a deck is in the list once. Any other file gets one entry in [opened], the decks opened in
 * this session, also when it has the id or the title of a listed deck.
 *
 * When the listed one is the [open] deck, which did not load or is read-only (see [opensActiveDeck]),
 * the answer is [chosen]: choosing the open entry again does nothing, and the user wants to try the file again.
 */
internal fun listChosenDeck(
    chosen: DeckEntry,
    open: DeckEntry,
    discovered: List<DeckEntry>,
    opened: MutableList<DeckEntry>,
    decksDirProperty: String? = System.getProperty(DECKS_DIR_SYSTEM_PROPERTY),
): DeckEntry {
    fun fileOf(entry: DeckEntry) = (resolveDeckSource(entry, decksDirProperty) as? DeckSource.File)?.file
    val file = fileOf(chosen)
    fun opensChosenFile(entry: DeckEntry) = file != null && fileOf(entry)?.let { isSameFile(it, file) } == true
    discovered.firstOrNull(::opensChosenFile)?.let { return if (isSameDeckTarget(it, open)) chosen else it }
    opened.removeAll(::opensChosenFile)
    opened.add(chosen)
    return chosen
}

/**
 * [listChosenDeck] for a deck chosen while no deck is open: a file that is in the catalog opens as the
 * catalog deck, and any other file as itself. An entry without a file of its own is the answer as it is.
 */
internal fun listFirstDeck(
    chosen: DeckEntry,
    opened: MutableList<DeckEntry>,
    catalog: List<DeckEntry> = DeckCatalog.entries,
    decksDirProperty: String? = System.getProperty(DECKS_DIR_SYSTEM_PROPERTY),
): DeckEntry =
    if (!chosen.isExternalFile) chosen else listChosenDeck(chosen, open = chosen, catalog, opened, decksDirProperty)

/**
 * Keeps the open deck when the user chooses it again, and returns true. A switch to another deck that
 * is still loading then stops: its token gets old, and [stopSwitch] cancels it. [fromFilePicker] says
 * that the choice came from Open…, which tries a read-only deck again (see [opensActiveDeck]).
 */
internal fun keepOpenDeck(
    target: DeckEntry,
    sessions: StudioDeckSessionHolder,
    isSwitching: Boolean,
    decksDirProperty: String?,
    fromFilePicker: Boolean = false,
    stopSwitch: () -> Unit,
): Boolean {
    if (!opensActiveDeck(target, sessions.active, decksDirProperty, fromFilePicker)) return false
    if (isSwitching) {
        sessions.nextSwitchToken()
        stopSwitch()
    }
    return true
}

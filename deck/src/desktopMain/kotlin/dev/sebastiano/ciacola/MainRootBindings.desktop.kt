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
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintWindow
import dev.sebastiano.ciacola.presenter.PresenterController
import dev.sebastiano.ciacola.presenter.PresenterWindow
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.review.SlideReviewWindow
import dev.sebastiano.ciacola.studio.StudioSurface
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.followDeckUsability
import dev.sebastiano.ciacola.studio.stepSlides
import dev.sebastiano.ciacola.studio.studioCommandBindings
import dev.sebastiano.ciacola.studio.studioStageBindings
import dev.sebastiano.ciacola.studio.wireReviewAndWorkspaceCallbacks
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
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
 * quick slide jump or the Presenter's notes editor holds the keyboard. Studio's keys yield to it.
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
        presenter?.isEditingNotes == true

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

package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.inspector.insights.StudioInsightsController
import dev.sebastiano.ciacola.inspector.insights.StudioVisualCritiqueController
import dev.sebastiano.ciacola.inspector.visual.ComposeSlideStillRendererFactory
import dev.sebastiano.ciacola.inspector.visual.SlideStillCaptureCoordinator
import dev.sebastiano.ciacola.inspector.visual.VisualCaptureStore
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintWindow
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.lint.rememberDocumentDeckLintWindow
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope
import java.nio.file.Path

/**
 * Remembers and closes Studio's [StudioInsightsController] beside [Main.kt] while keeping `Main.kt`
 * safely under the static line cap.
 */
@Composable
fun rememberStudioInsightsController(
    lintController: DocumentDeckLintController,
    workspace: StudioWorkspaceController,
): StudioInsightsController {
    val controller = remember { StudioInsightsController(lintController = lintController) }
    // Binding writes the controllers' state, so it runs once each frame is applied, not while composing (#228).
    SideEffect {
        controller.bindLintController(lintController)
        workspace.insightsController = controller
        workspace.currentSlideIndexProvider = {
            val slides = workspace.store.document.slides
            val activeId = workspace.timelineController.currentPresentedSlideId
            if (activeId != null) {
                slides.indexOfFirst { it.id == activeId }.takeIf { it >= 0 } ?: 0
            } else {
                workspace.timelineController.currentPresentedSceneIndex.coerceAtLeast(0)
            }
        }
    }
    DisposableEffect(controller, workspace) {
        // Credential helpers read the live presenting state, so even the frame before the Present
        // pause hook runs cannot show an authorization prompt on stage.
        controller.credentialGate.bindPresentingSignal { workspace.isAudiencePresenting }
        onDispose { controller.credentialGate.unbindPresentingSignal() }
    }
    DisposableEffect(controller) {
        onDispose {
            if (workspace.insightsController === controller) {
                workspace.insightsController = null
            }
            controller.close()
        }
    }
    return controller
}

/**
 * Remembers the Issues window with its audit, cancel and copy-error feedback wired to Insights, and
 * its shown state and toggle wired to [workspace]. The window takes them as arguments, so Studio's
 * root does not set them on the window while composing (#228).
 */
@Composable
fun rememberStudioDeckLintWindow(
    controller: DocumentDeckLintController,
    insightsController: StudioInsightsController,
    workspace: StudioWorkspaceController,
    isDarkProvider: () -> Boolean,
    currentSlideIndexProvider: () -> Int,
    onJumpToIssue: (DocumentLintIssue) -> Unit,
    commandBindings: Modifier,
    auditScope: CoroutineScope,
    onSendToReview: (DocumentLintIssue, Boolean) -> Unit,
    onRestoreStageFocus: () -> Unit,
): DocumentDeckLintWindow = rememberDocumentDeckLintWindow(
    controller = controller,
    isDarkProvider = isDarkProvider,
    currentSlideIndexProvider = currentSlideIndexProvider,
    onJumpToIssue = onJumpToIssue,
    isLinterShownProvider = { workspace.isLinterVisible },
    onToggleLinter = { workspace.toggleDeckLinter() },
    commandBindings = commandBindings,
    auditScope = auditScope,
    onExternalCheckDeck = { scope -> insightsController.checkDeck(scope) },
    onExternalCheckSlide = { scope, slideIndex -> insightsController.checkSlide(scope, slideIndex) },
    onExternalCancelChecks = { insightsController.cancelActiveChecks() },
    isCheckingCopyInsightsProvider = { insightsController.isRunningCopyInsights },
    copyInsightsErrorProvider = { insightsController.copyInsightsError },
    onOpenInsightsSettings = { workspace.openInsightsSettings() },
    onSendToReview = onSendToReview,
    onRestoreStageFocus = onRestoreStageFocus,
)

/**
 * Remembers the open deck's [StudioVisualCritiqueController] and attaches it to [insights] so
 * Hector can start it and Present mode can pause it. It critiques the [themeName] Studio is
 * showing. A new deck or asset location gets a new one.
 */
@Composable
fun rememberStudioVisualCritique(
    insights: StudioInsightsController,
    specimens: DeckSpecimenRegistry,
    assetsRootDir: String?,
    fontsDir: String?,
    deckId: String,
    deckFilePath: String?,
    themeName: String?,
): StudioVisualCritiqueController {
    val latestThemeName by rememberUpdatedState(themeName)
    val controller = remember(insights, specimens, assetsRootDir, fontsDir, deckId, deckFilePath) {
        StudioVisualCritiqueController(
            insights = insights,
            coordinator = SlideStillCaptureCoordinator(
                store = VisualCaptureStore(insights.appPaths, deckId),
                rendererFactory = ComposeSlideStillRendererFactory(specimens, assetsRootDir, fontsDir),
                specimens = specimens,
                assetFingerprints = { document, slideIndex -> insights.lintController.assetFingerprints(document, slideIndex) },
            ),
            specimens = specimens,
            deckFileProvider = { deckFilePath?.let { Path.of(it) } },
            themeNameProvider = { latestThemeName },
        )
    }
    // Attached once the frame is applied, never while composing (#228).
    SideEffect { insights.visualCritique = controller }
    DisposableEffect(controller) {
        onDispose {
            if (insights.visualCritique === controller) insights.visualCritique = null
            controller.close()
        }
    }
    return controller
}

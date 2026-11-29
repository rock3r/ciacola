package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import dev.sebastiano.ciacola.inspector.insights.StudioInsightsController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintWindow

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

/** Wires [DocumentDeckLintWindow] audit, cancel, and copy-error feedback callbacks to Insights. */
fun bindLintWindowInsights(
    lintWindow: DocumentDeckLintWindow,
    insightsController: StudioInsightsController,
    workspace: StudioWorkspaceController,
) {
    lintWindow.onExternalCheckDeck = { scope -> insightsController.checkDeck(scope) }
    lintWindow.onExternalCheckSlide = { scope, slideIndex -> insightsController.checkSlide(scope, slideIndex) }
    lintWindow.onExternalCancelChecks = { insightsController.cancelActiveChecks() }
    lintWindow.isCheckingCopyInsightsProvider = { insightsController.isRunningCopyInsights }
    lintWindow.copyInsightsErrorProvider = { insightsController.copyInsightsError }
    lintWindow.onOpenInsightsSettings = { workspace.openInsightsSettings() }
}

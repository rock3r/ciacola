package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import dev.sebastiano.ciacola.document.render.LocalDocumentKeyboardController
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.LocalStageInteractiveRegistry
import dev.sebastiano.ciacola.inspector.LocalStageRootCoordinates
import dev.sebastiano.ciacola.review.LocalReviewAgentRequester
import dev.sebastiano.ciacola.review.LocalReviewStageBridge
import dev.sebastiano.ciacola.timeline.LocalTimelineStageSelection
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.LocalInspectorSectionState
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import org.jetbrains.jewel.foundation.shortcut.LocalJewelShortcutHost

/**
 * Cuts the warm-up content off from the live Studio state it would otherwise inherit.
 *
 * The warm-up window is composed inside the Studio shell, so it sees the same composition locals as
 * the live stage. Stage nodes register their bounds and ownership in the stage registries by element
 * id. A hidden copy of the same slide would take over those ids and remove them when it moves on,
 * which breaks selection bounds and hit testing on the live stage. The same goes for the selection,
 * keyboard, text-input, review and inspector state below: the warm-up only draws, so it gets none
 * of them. Rendering locals (theme, text renderer, clock) stay, because the warm-up must draw like
 * the stage.
 */
@Composable
internal fun PresentationWarmUpIsolation(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalStageInspectionRegistry provides null,
        LocalStageInteractiveRegistry provides null,
        LocalStageDragPreview provides null,
        LocalStageRootCoordinates provides null,
        LocalTimelineStageSelection provides null,
        LocalReviewStageBridge provides null,
        LocalReviewAgentRequester provides null,
        LocalDocumentKeyboardController provides null,
        LocalPendingTextEdits provides null,
        LocalAuthoringTextInputTracker provides null,
        LocalInspectorSectionState provides null,
        LocalJewelShortcutHost provides null,
        content = content,
    )
}

/**
 * Composes the hidden renderers only while [controller] may draw.
 *
 * Some renderers keep their own frame loop whatever the warm-up does, for example the particles
 * canvas, which simulates and draws on every frame. Stopping the steps through segments is not
 * enough to make a hold cheap. So any hold (Pause, input, a drag or scrub, presenting) removes the
 * content, and with it every renderer and clock inside. The content is composed again when the
 * work goes on. When nothing is left to draw, the content is removed for good.
 */
@Composable
internal fun WarmUpContentWhileRunning(controller: PresentationWarmUpController, content: @Composable () -> Unit) {
    if (controller.canRun) content()
}

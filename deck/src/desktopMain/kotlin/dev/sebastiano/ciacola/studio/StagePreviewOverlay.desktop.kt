package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.LocalDocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.LocalStageInteractiveRegistry
import dev.sebastiano.ciacola.review.LocalReviewStageBridge
import dev.sebastiano.ciacola.timeline.StagePreview
import dev.sebastiano.ciacola.timeline.StagePreviewDocuments

/**
 * Plays [preview] (an effect or a transition a picker hovers, or the one just chosen) over the live
 * stage. It draws a small copy of [document] in its own [RenderSession], so the live stage, the
 * document, the undo history and the playhead are never touched: when [preview] goes back to
 * `null` this draws nothing and the stage underneath shows exactly as before. It shows only while
 * the stage is on one of the preview's slides ([presentedSlideId]). A play-once preview calls
 * [onFinished] with itself when it is done.
 */
@Composable
internal fun StagePreviewOverlay(
    preview: StagePreview?,
    document: DeckDocument,
    presentedSlideId: String?,
    onFinished: (StagePreview) -> Unit,
) {
    if (preview == null || !preview.showsOn(presentedSlideId)) return
    // The scene is built once per preview: a play-once preview follows the edit it plays.
    val scene = remember(preview) { StagePreviewDocuments.scene(document, preview) }
    if (scene == null) {
        LaunchedEffect(preview) { if (preview.once) onFinished(preview) }
        return
    }
    val base = LocalDocumentRenderConfig.current
    val config = remember(base) {
        base.copy(
            isEditMode = false,
            clipScrubbing = false,
            reducedMotion = false,
            keyboardController = null,
            onNodeClick = null,
            onNodeDoubleClick = null,
            stageDecorator = ContentDecorator.None,
        )
    }
    val session = remember(scene) { RenderSession.forPresent(documentProvider = { scene.document }) }
    val storyboard = rememberDocumentStoryboard(session = session, config = config)
    val animatic = rememberAnimatic(storyboard = { storyboard })
    // Its nodes carry the same ids as the stage's: keep them out of semantics and tests.
    Box(Modifier.fillMaxSize().clipToBounds().clearAndSetSemantics { }.testTag(STAGE_EFFECT_PREVIEW_TAG)) {
        IsolatedFromStudioStage { Easel(animatic, mode = SceneMode.Preview) }
    }
    LaunchedEffect(animatic, preview) {
        playRange(animatic, scene.from, scene.to, preview.sweepMs, if (preview.once) PreviewPlay.Once else PreviewPlay.Loop)
        if (preview.once) onFinished(preview)
    }
}

internal const val STAGE_EFFECT_PREVIEW_TAG = "ciacola-stage-effect-preview"

/**
 * Hides Studio's stage registries from a preview's nodes, so a preview never registers hit targets,
 * drag previews or review anchors that belong to the live stage.
 */
@Composable
internal fun IsolatedFromStudioStage(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalStageInspectionRegistry provides null,
        LocalStageInteractiveRegistry provides null,
        LocalStageDragPreview provides null,
        LocalReviewStageBridge provides null,
        content = content,
    )
}

package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckStructureKey
import dev.sebastiano.ciacola.document.LocalRenderSession
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.LocalDocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.LocalStageInteractiveRegistry
import dev.sebastiano.ciacola.review.LocalReviewStageBridge
import dev.sebastiano.ciacola.timeline.StageEffectPreview
import dev.sebastiano.ciacola.timeline.StagePreview
import dev.sebastiano.ciacola.timeline.StagePreviewDocuments
import dev.sebastiano.ciacola.timeline.StageTransitionPreview

/**
 * Plays [preview] (an effect or a transition a picker hovers, or the one just chosen) over the live
 * stage. It draws a small copy of [document] in its own [RenderSession], so the live stage, the
 * document, the undo history and the playhead are never touched: when [preview] goes back to
 * `null` this draws nothing and the stage underneath shows exactly as before. It shows only while
 * the stage is on one of the preview's slides ([presentedSlideId]). An effect preview without a
 * rest step of its own rests on [presentedStep], the step the stage shows. A play-once preview
 * calls [onFinished] with itself when it is done.
 */
@Composable
internal fun StagePreviewOverlay(
    preview: StagePreview?,
    document: DeckDocument,
    presentedSlideId: String?,
    presentedStep: Int,
    onFinished: (StagePreview) -> Unit,
) {
    if (preview == null || !preview.showsOn(presentedSlideId)) return
    val base = LocalDocumentRenderConfig.current
    // The scene is built once per preview: a play-once preview follows the edit it plays. An effect
    // preview rests on the step the stage shows when it starts.
    val scene = remember(preview) { StagePreviewDocuments.scene(document, preview, presentedStep, base.specimens) }
    if (scene == null) {
        LaunchedEffect(preview) { if (preview.once) onFinished(preview) }
        return
    }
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
    // One session for every preview of the same slides: moving from one transition (or effect) to
    // another only changes the session's document, so the storyboard, the animatic and the drawn
    // slides stay, and the next preview starts on its first frame instead of building all again.
    val sceneDocument = rememberUpdatedState(scene.document)
    val structure = remember(scene) { DeckStructureKey.from(scene.document) }
    // Particles and clips show the live stage's own simulation and video where it has them, so the
    // slide does not jump when the preview starts over it.
    val liveSession = LocalRenderSession.current
    val session = remember(structure, liveSession) {
        RenderSession.forPresent(documentProvider = { sceneDocument.value }).also { it.clipMirrorSource = liveSession }
    }
    val storyboard = rememberDocumentStoryboard(session = session, config = config)
    val animatic = rememberAnimatic(storyboard = { storyboard })
    // The motions this session has drawn once. A new one is primed out of sight first (see
    // playRange), and the live stage, which shows the same first frame, stays visible meanwhile.
    val primedMotions = remember(session) { HashSet<Any>() }
    val motion = preview.motionKey()
    var hidden by remember(preview) { mutableStateOf(motion !in primedMotions) }
    // Its nodes carry the same ids as the stage's: keep them out of semantics and tests.
    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .graphicsLayer { alpha = if (hidden) PRIMING_ALPHA else 1f }
            .clearAndSetSemantics { }
            .testTag(STAGE_EFFECT_PREVIEW_TAG),
    ) {
        IsolatedFromStudioStage { Easel(animatic, mode = SceneMode.Preview) }
    }
    LaunchedEffect(animatic, preview) {
        val play = if (preview.once) PreviewPlay.Once else PreviewPlay.Loop
        val prime = if (hidden) ({ primedMotions += motion; hidden = false }) else null
        playRange(animatic, scene.from, scene.to, preview.sweepMs, play, onPrimed = prime)
        if (preview.once) onFinished(preview)
    }
}

internal const val STAGE_EFFECT_PREVIEW_TAG = "ciacola-stage-effect-preview"

/** What a preview moves: previews with the same key draw the same kind of motion. */
private fun StagePreview.motionKey(): Any = when (this) {
    is StageEffectPreview -> build
    is StageTransitionPreview -> transition.type
}

/**
 * The opacity of a preview while it is primed: drawn, so its first frame costs nothing later, but
 * below one step of an 8-bit colour channel, so it never shows.
 */
private const val PRIMING_ALPHA = 0.001f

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

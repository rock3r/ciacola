package dev.sebastiano.ciacola.studio

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.theme.DeckHostTheme
import dev.sebastiano.ciacola.DeckTextRendererProvider
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.presentedStageIndex
import dev.sebastiano.ciacola.document.render.DefaultMagicTextV2Renderer
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.document.staysOn
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.element.InspectorDisplayNames
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.lint.lintSlideTitle
import dev.sebastiano.ciacola.inspector.lint.plainLintSentence
import dev.sebastiano.ciacola.inspector.lint.selectableNodeId
import dev.sebastiano.ciacola.review.PendingReviewSelection
import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.review.StageRectDto
import dev.sebastiano.ciacola.review.clampStagePoint
import dev.sebastiano.ciacola.review.clampStageRect
import dev.sebastiano.ciacola.review.encodeAnnotatedStagePng
import dev.sebastiano.ciacola.review.generateReviewCommentId
import dev.sebastiano.ciacola.review.openDeckCheck
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo

private const val CAPTURE_RENDER_WIDTH_PX = 960
private const val CAPTURE_RENDER_HEIGHT_PX = 540

internal data class PreparedIssueReviewPayload(
    val sceneIndex: Int,
    val frameIndex: Int,
    val sceneCount: Int,
    val frameCount: Int,
    val sceneTitle: String,
    val sceneHeader: String,
    val themePresetName: String,
    val stageFormatSize: IntSize,
    val stageX: Float,
    val stageY: Float,
    val selectionBounds: StageRectDto?,
    val target: ReviewTargetHit,
    val note: String,
    val slideId: String,
)

internal fun prepareIssueReviewPayload(
    issue: DocumentLintIssue,
    document: DeckDocument,
    activeThemeName: String?,
): PreparedIssueReviewPayload? {
    val nonSkipped = document.slides.filterNot { it.skipped }
    if (nonSkipped.isEmpty()) return null
    val rawSlide = document.slides.firstOrNull { it.id == issue.slideId }
    if (rawSlide?.skipped == true) return null
    val sceneIndex = if (issue.slideId.isNotBlank()) {
        nonSkipped.indexOfFirst { it.id == issue.slideId }.takeIf { it >= 0 } ?: return null
    } else {
        issue.slideIndex.takeIf { it in nonSkipped.indices } ?: return null
    }
    val slide = nonSkipped[sceneIndex]
    val frameCount = slide.beats.size.coerceAtLeast(1)
    val frameIndex = issue.beatIndex.coerceIn(0, frameCount - 1)
    val stageSize = IntSize(
        width = document.stage.width.coerceAtLeast(1),
        height = document.stage.height.coerceAtLeast(1),
    )

    val node = issue.nodeId?.let { nodeId ->
        DocumentThemeResolver.findNode((rawSlide ?: slide).nodes, nodeId)
    }
    val targetBoundsRect = issue.stageBounds
        .takeIf { it.width > 0.5f && it.height > 0.5f }
        ?.let { clampStageRect(it, stageSize) }
        ?: node?.frame?.let { frame ->
            val x = frame.x?.toFloat()
            val y = frame.y?.toFloat()
            val w = frame.w?.toFloat()
            val h = frame.h?.toFloat()
            if (x != null && y != null && w != null && h != null && w > 0.5f && h > 0.5f) {
                clampStageRect(Rect(x, y, x + w, y + h), stageSize)
            } else {
                null
            }
        }
    val selectionBounds = targetBoundsRect?.let { StageRectDto.fromRect(it) }
    val anchor = clampStagePoint(
        point = targetBoundsRect?.center ?: Offset(stageSize.width / 2f, stageSize.height / 2f),
        stageSize = stageSize,
    )

    val kind = when (node?.kind) {
        NodeKind.Text -> "Text"
        NodeKind.Code -> "Code"
        NodeKind.Image -> "Image"
        NodeKind.Shape -> "Shape"
        NodeKind.Stack, NodeKind.Row, NodeKind.Column -> "Container"
        NodeKind.Specimen -> "Specimen"
        NodeKind.Connector -> "Connector"
        NodeKind.Loupe -> "Loupe"
        NodeKind.Particles -> "Particles"
        NodeKind.Zoom -> "Zoom"
        NodeKind.Chart -> "Chart"
        NodeKind.Mark -> "Mark"
        NodeKind.Table -> "Table"
        null -> if (issue.nodeId == null) "Slide" else "Element"
    }
    val nodeLabel = node?.let { InspectorDisplayNames.nodeDisplayName(it) }
        ?: issue.nodeId?.substringAfterLast(':')?.let { InspectorDisplayNames.humanizeIdentifier(it) }
        ?: lintSlideTitle(rawSlide ?: slide).ifBlank { "Slide ${sceneIndex + 1}" }
    val textSnippet = node?.text?.value?.plainText?.trim()?.take(240).orEmpty()
    val resolvedTheme = activeThemeName?.takeIf { it.isNotBlank() }
        ?: DocumentThemeResolver.resolveActiveThemeName(document)
    val themeSpec = DocumentThemeResolver.resolveThemeSpec(document, resolvedTheme)
    val presetName = if (themeSpec.preset == "stageLight") {
        DeckThemePreset.KeynoteLight.name
    } else {
        DeckThemePreset.StageDark.name
    }

    val slideTitle = lintSlideTitle(rawSlide ?: slide)
    val note = plainLintSentence(issue, document)

    return PreparedIssueReviewPayload(
        sceneIndex = sceneIndex,
        frameIndex = frameIndex,
        sceneCount = nonSkipped.size,
        frameCount = frameCount,
        sceneTitle = slideTitle,
        // As on the stage: only the title. A slide number in it would be wrong once slides are added or moved.
        sceneHeader = slideTitle,
        themePresetName = presetName,
        stageFormatSize = stageSize,
        stageX = anchor.x,
        stageY = anchor.y,
        selectionBounds = selectionBounds,
        target = ReviewTargetHit(
            kind = kind,
            label = nodeLabel,
            textSnippet = textSnippet,
            bounds = selectionBounds,
            nodeId = issue.nodeId,
        ),
        note = note,
        slideId = slide.id,
    )
}

/**
 * Computes offscreen review capture dimensions fitting within [maxWidthPx] x [maxHeightPx] while
 * preserving the deck stage's exact aspect ratio so stage-coordinate overlays align cleanly.
 */
internal fun computeIssueCaptureSize(
    stageWidth: Int,
    stageHeight: Int,
    maxWidthPx: Int = CAPTURE_RENDER_WIDTH_PX,
    maxHeightPx: Int = CAPTURE_RENDER_HEIGHT_PX,
): IntSize {
    if (stageWidth <= 0 || stageHeight <= 0) return IntSize(maxWidthPx, maxHeightPx)
    val scale = minOf(maxWidthPx.toDouble() / stageWidth.toDouble(), maxHeightPx.toDouble() / stageHeight.toDouble())
    val w = (stageWidth * scale).toInt().coerceAtLeast(1)
    val h = (stageHeight * scale).toInt().coerceAtLeast(1)
    return IntSize(w, h)
}

/**
 * Resolves the theme that should be used to render and label a review capture for [issue]:
 * prefers [issue.themeName] when it refers to a theme declared in [document], otherwise falls
 * back to [activeThemeName].
 */
internal fun resolveIssueCaptureThemeName(
    issue: DocumentLintIssue,
    document: DeckDocument,
    activeThemeName: String,
): String {
    val diagnosed = issue.themeName?.trim()?.takeIf { it.isNotEmpty() }
    return if (diagnosed != null && diagnosed in document.themes) diagnosed else activeThemeName
}

/**
 * Renders one beat of [document] offscreen. The scene runs on the AWT event thread, where Compose
 * runs its delayed layout-rect callbacks (see [OffscreenSceneThread]); callers on that thread run
 * it in place.
 */
internal fun renderIssueStageBitmapInProcess(
    document: DeckDocument,
    themeName: String,
    specimens: DeckSpecimenRegistry,
    assetsRootDir: String?,
    fontsDir: String?,
    sceneIndex: Int,
    beatIndex: Int,
    widthPx: Int? = null,
    heightPx: Int? = null,
): ImageBitmap? = OffscreenSceneThread.invokeAndWait {
    renderIssueStageBitmapOnSceneThread(document, themeName, specimens, assetsRootDir, fontsDir, sceneIndex, beatIndex, widthPx, heightPx)
}

private fun renderIssueStageBitmapOnSceneThread(
    document: DeckDocument,
    themeName: String,
    specimens: DeckSpecimenRegistry,
    assetsRootDir: String?,
    fontsDir: String?,
    sceneIndex: Int,
    beatIndex: Int,
    widthPx: Int?,
    heightPx: Int?,
): ImageBitmap? = runCatching {
    val captureSize = if (widthPx != null && heightPx != null) {
        IntSize(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1))
    } else {
        computeIssueCaptureSize(document.stage.width, document.stage.height)
    }
    val renderWidthPx = captureSize.width
    val renderHeightPx = captureSize.height
    val hostTheme = resolveDeckTheme(document, themeName)
    val isDark = !hostTheme.isLight
    val stageDecorator = ContentDecorator { inner ->
        DeckTextRendererProvider(DefaultMagicTextV2Renderer) {
            CiacolaJewelTheme(isDark = isDark) {
                DeckHostTheme(hostTheme) {
                    inner()
                }
            }
        }
    }
    val session = RenderSession.forStill(documentSnapshot = document)
    val config = DocumentRenderConfig(
        themeName = themeName,
        specimens = specimens,
        reducedMotion = true,
        assetsRootDir = assetsRootDir,
        fontsDir = fontsDir,
        isEditMode = false,
        keyboardController = null,
        stageDecorator = stageDecorator,
    )
    val storyboard = buildDocumentStoryboard(session = session, config = config)
    val boundedScene = sceneIndex.coerceIn(0, (storyboard.scenes.size - 1).coerceAtLeast(0))
    val sceneFrames = storyboard.scenes.getOrNull(boundedScene)?.frames?.size ?: 1
    val boundedBeat = beatIndex.coerceIn(0, (sceneFrames - 1).coerceAtLeast(0))
    val initialIndex = Storyboard.Index(boundedScene, boundedBeat)

    val scene = ImageComposeScene(
        width = renderWidthPx,
        height = renderHeightPx,
        density = androidx.compose.ui.unit.Density(1f),
        coroutineContext = OffscreenSceneThread.dispatcher,
    ) {
        val animatic = rememberAnimatic(initialIndex = initialIndex, storyboard = { storyboard })
        Easel(animatic, mode = SceneMode.Preview)
    }

    val info = ImageInfo(renderWidthPx, renderHeightPx, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
    val bitmap = Bitmap().apply { allocPixels(info) }
    try {
        var tick = 0L
        fun nextNanos(): Long = (tick++) * 16_000_000L
        scene.render(nextNanos()).close()
        var settle = 0
        while (scene.hasInvalidations() && settle < 3) {
            scene.render(nextNanos()).close()
            settle++
        }
        val skiaImage = scene.render(nextNanos())
        try {
            if (!skiaImage.readPixels(bitmap, 0, 0)) return@runCatching null
            bitmap.asComposeImageBitmap()
        } finally {
            skiaImage.close()
        }
    } finally {
        scene.close()
    }
}.getOrNull()

/**
 * `true` when a picture of the stage is a picture of the step [index]. A playhead parked inside an
 * animation, or before the first step of a slide, shows only a part of its step.
 */
internal fun Animatic.showsFinishedStep(index: Storyboard.Index): Boolean =
    presentedStageIndex() == index && !isParkedBetweenFrames

/**
 * Hands off an Issues panel row (`Send to Review`) into [ReviewCommentStore] and [ReviewStageCoordinator]:
 * - Default click: captures the annotated slide PNG in-process and queues a standard [SlideReviewComment] immediately.
 * - Alt/Option-click (`editBeforeSending = true`): navigates to the slide/beat and opens [AnchoredCommentComposerPopup] pre-filled.
 */
internal fun handleIssueSendToReview(
    issue: DocumentLintIssue,
    editBeforeSending: Boolean,
    workspace: StudioWorkspaceController,
    animatic: Animatic,
    reviewStore: ReviewCommentStore?,
    reviewStageCoordinator: ReviewStageCoordinator?,
    specimens: DeckSpecimenRegistry,
    assetsRootDir: String?,
    fontsDir: String?,
    deckId: String?,
    deckFilePath: String?,
    scope: CoroutineScope,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    val store = workspace.store
    val document = store.document
    val activeThemeName = workspace.themeController.activeThemeName.ifBlank {
        DocumentThemeResolver.resolveActiveThemeName(document)
    }
    val captureThemeName = resolveIssueCaptureThemeName(
        issue = issue,
        document = document,
        activeThemeName = activeThemeName,
    )
    val payload = prepareIssueReviewPayload(
        issue = issue,
        document = document,
        activeThemeName = captureThemeName,
    ) ?: return

    val targetIndex = Storyboard.Index(payload.sceneIndex, payload.frameIndex)
    val canReuseLiveBitmap = animatic.showsFinishedStep(targetIndex) && captureThemeName == activeThemeName

    if (editBeforeSending) {
        val coordinator = reviewStageCoordinator ?: return
        val isDeckStillOpen = coordinator.openDeckCheck()
        scope.launch {
            if (!animatic.staysOn(targetIndex) && targetIndex in animatic.storyboard.indices) {
                animatic.jumpTo(targetIndex)
            }
            // The selection and the composer below would go to the deck that opened during the jump.
            if (!isDeckStillOpen()) return@launch
            issue.selectableNodeId(document)?.let { workspace.elementController.selectNode(it) }
            val capturedBitmap = (
                if (canReuseLiveBitmap) {
                    coordinator.captureCleanStageBitmap()
                } else {
                    null
                }
                ) ?: renderIssueStageBitmapInProcess(
                document = document,
                themeName = captureThemeName,
                specimens = specimens,
                assetsRootDir = assetsRootDir,
                fontsDir = fontsDir,
                sceneIndex = payload.sceneIndex,
                beatIndex = payload.frameIndex,
            )
            if (!isDeckStillOpen()) return@launch
            coordinator.selectedPinCommentId = null
            coordinator.pendingSelection = PendingReviewSelection(
                sceneIndex = payload.sceneIndex,
                frameIndex = payload.frameIndex,
                sceneCount = payload.sceneCount,
                frameCount = payload.frameCount,
                sceneTitle = payload.sceneTitle,
                stageX = payload.stageX,
                stageY = payload.stageY,
                selectionBounds = payload.selectionBounds,
                target = payload.target,
                sceneHeader = payload.sceneHeader,
                stageFormatSize = payload.stageFormatSize,
                capturedBitmap = capturedBitmap,
                initialNote = payload.note,
            )
        }
        return
    }

    val targetReviewStore = reviewStore ?: return
    scope.launch {
        val bitmap = (
            if (canReuseLiveBitmap) {
                reviewStageCoordinator?.captureCleanStageBitmap()
            } else {
                null
            }
            ) ?: renderIssueStageBitmapInProcess(
            document = document,
            themeName = captureThemeName,
            specimens = specimens,
            assetsRootDir = assetsRootDir,
            fontsDir = fontsDir,
            sceneIndex = payload.sceneIndex,
            beatIndex = payload.frameIndex,
        )
        val pngBytes = withContext(ioDispatcher) {
            encodeAnnotatedStagePng(
                stageBitmap = bitmap,
                stageWidth = payload.stageFormatSize.width.toFloat(),
                stageHeight = payload.stageFormatSize.height.toFloat(),
                stageX = payload.stageX,
                stageY = payload.stageY,
                highlightRect = payload.selectionBounds,
            )
        }
        val comment = SlideReviewComment(
            id = generateReviewCommentId(),
            sceneIndex = payload.sceneIndex,
            frameIndex = payload.frameIndex,
            sceneCount = payload.sceneCount,
            frameCount = payload.frameCount,
            sceneTitle = payload.sceneTitle,
            sceneHeader = payload.sceneHeader,
            themePreset = payload.themePresetName,
            stageX = payload.stageX,
            stageY = payload.stageY,
            selectionBounds = payload.selectionBounds,
            target = payload.target,
            note = payload.note,
            status = ReviewCommentStatus.Queued,
            createdAt = Instant.now().toString(),
            deckId = deckId ?: targetReviewStore.defaultDeckId,
            deckFilePath = deckFilePath ?: targetReviewStore.defaultDeckFilePath,
            slideId = payload.slideId,
            nodeId = payload.target.nodeId,
            stageWidth = payload.stageFormatSize.width,
            stageHeight = payload.stageFormatSize.height,
        )
        targetReviewStore.submitComment(
            comment = comment,
            dispatchImmediate = false,
            pngBytes = pngBytes,
        )
    }
}

/** What a click on an issue shows: a slide by its position among the slides that play, a Build Step, and an element. */
internal data class IssueClickTarget(val sceneIndex: Int, val beatIndex: Int, val nodeId: String?)

/**
 * What a click on [issue] shows in [document], or `null` when its slide cannot be on the stage: it is
 * skipped or deleted. An element id can be on several slides, so without the slide it says nothing.
 * When the step of the issue is gone, the last step of the slide shows.
 */
internal fun issueClickTarget(document: DeckDocument, issue: DocumentLintIssue): IssueClickTarget? {
    val played = ZoomNavigation.playedSlides(document)
    val sceneIndex = played.indexOfFirst { it.id == issue.slideId }
    if (sceneIndex < 0) return null
    return IssueClickTarget(
        sceneIndex = sceneIndex,
        beatIndex = issue.beatIndex.coerceIn(0, played[sceneIndex].beats.lastIndex.coerceAtLeast(0)),
        nodeId = issue.selectableNodeId(document),
    )
}

/**
 * Navigates to [issue]'s slide/beat and selects its element in the Element Inspector when available.
 * Does nothing when its slide cannot be on the stage (see [issueClickTarget]).
 */
internal fun selectLintIssueOnStage(
    issue: DocumentLintIssue,
    animatic: Animatic?,
    workspace: StudioWorkspaceController,
    document: DeckDocument,
    scope: CoroutineScope,
) {
    val activeAnimatic = animatic ?: return
    val target = issueClickTarget(document, issue) ?: return
    workspace.openNodeInElementInspector(
        nodeId = target.nodeId,
        animatic = activeAnimatic,
        scope = scope,
        sceneIndex = target.sceneIndex,
        beatIndex = target.beatIndex,
    )
}

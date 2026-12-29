package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.bnorm.storyboard.easel.LocalSceneMode
import dev.bnorm.storyboard.easel.SceneMode
import dev.sebastiano.ciacola.ui.StageChromeScale
import dev.sebastiano.ciacola.ui.StageWindowChrome
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.LocalDeckClockProvider
import dev.sebastiano.ciacola.document.LocalRenderSession
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageOutlineStyle
import dev.sebastiano.ciacola.inspector.stageAncestorIdsOf
import dev.sebastiano.ciacola.inspector.stageOutlineStyleFor
import dev.sebastiano.ciacola.inspector.visibleAlphaOf
import dev.sebastiano.ciacola.theme.LocalDeckTheme

/** Dark-navy fill for stage selection label chips (>= 15:1 WCAG contrast with white text on both themes). */
// jewel-exception: the chip sits on the slide and must read the same in every Studio theme
val STAGE_SELECTION_CHIP_FILL = Color(0xFF0F223D)
val STAGE_SELECTION_CHIP_TEXT = Color.White

/**
 * Computes the top-left offset for the stage selection label chip outside [anchor], preferring
 * above with [gapPx] clearance, flipping below when near the top edge, and clamping within [canvasSize].
 */
fun computeSelectionChipOffset(
    anchor: Rect,
    chipSize: Size,
    canvasSize: Size,
    gapPx: Float,
    marginPx: Float,
): Offset {
    val maxX = (canvasSize.width - chipSize.width - marginPx).coerceAtLeast(marginPx)
    val x = anchor.left.coerceIn(marginPx, maxX)
    val aboveY = anchor.top - chipSize.height - gapPx
    val belowY = anchor.bottom + gapPx
    val y = when {
        aboveY >= marginPx -> aboveY
        belowY + chipSize.height <= canvasSize.height - marginPx -> belowY
        else -> (anchor.top + gapPx).coerceIn(
            marginPx,
            (canvasSize.height - chipSize.height - marginPx).coerceAtLeast(marginPx),
        )
    }
    return Offset(x, y)
}

internal fun isTrackRefVisibleOnPresentedSlide(
    ref: DocumentTimelineTrackRef,
    presentedSceneIndex: Int,
    presentedSlideId: String?,
): Boolean = when (ref) {
    is DocumentTimelineTrackRef.SlideBuildTrack ->
        ref.sceneIndex == presentedSceneIndex || (presentedSlideId != null && ref.slideId == presentedSlideId)
    is DocumentTimelineTrackRef.SpecimenTrackBar ->
        ref.sceneIndex == presentedSceneIndex || (presentedSlideId != null && ref.slideId == presentedSlideId)
    is DocumentTimelineTrackRef.TransitionTrackBar ->
        ref.fromSceneIndex == presentedSceneIndex ||
            ref.toSceneIndex == presentedSceneIndex ||
            (presentedSlideId != null && (ref.fromSlideId == presentedSlideId || ref.toSlideId == presentedSlideId))
    is DocumentTimelineTrackRef.LoopTrackBar ->
        presentedSceneIndex in ref.sceneIndices ||
            ref.sceneIndex == presentedSceneIndex ||
            (presentedSlideId != null && ref.slideId == presentedSlideId)
}

/** Optional test observer invoked whenever [DocumentTimelineStageOverlay]'s Canvas draw block runs. */
internal val LocalTimelineOverlayDrawObserver = compositionLocalOf<(() -> Unit)?> { null }

/**
 * Restored Stage Timeline Overlay bound to [DocumentTimelineController] and [LocalStageInspectionRegistry]:
 * draws the selected Timeline track's live bounding box + high-contrast label chip, plus a dashed
 * motion-path trajectory arc when a cross-slide `MagicMove` travelling track is selected.
 *
 * Automatically bypassed in Show/Fullscreen, Overview, Preview, or when Studio is closed.
 */
@Composable
fun DocumentTimelineStageOverlay(
    controller: DocumentTimelineController,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    stageSelectedNodeIds: Set<String> = emptySet(),
) {
    if (!enabled) return
    if (LocalOverviewOpen.current || LocalPresentingFullscreen.current) return
    if (LocalSceneMode.current != SceneMode.Story) return
    // The slide is scaled to fit the window. The path handles, outline and label keep the window's size.
    val chromeScale = remember { StageChromeScale() }
    StageWindowChrome(chromeScale) {
        TimelineStageChrome(controller, modifier, stageSelectedNodeIds)
    }
}

@Composable
private fun TimelineStageChrome(
    controller: DocumentTimelineController,
    modifier: Modifier,
    stageSelectedNodeIds: Set<String>,
) {
    MotionPathStageEditor(controller, stageSelectedNodeIds)

    val rawHoveredRef = controller.hoveredTrackId?.let { controller.snapshot.trackRefsByTrackId[it] }
    if (rawHoveredRef != null &&
        !isTrackRefVisibleOnPresentedSlide(
            rawHoveredRef,
            controller.currentPresentedSceneIndex,
            controller.currentPresentedSlideId,
        )
    ) {
        return
    }
    val hoveredRef = rawHoveredRef
    val selectedRef = (hoveredRef ?: controller.selectedTrackRef())
        ?.takeIf {
            isTrackRefVisibleOnPresentedSlide(
                it,
                controller.currentPresentedSceneIndex,
                controller.currentPresentedSlideId,
            )
        }
        ?: return
    val decision = timelineStageOverlayDecision(
        targetNodeId = selectedRef.referencedNodeId(),
        hoveringTrack = hoveredRef != null,
        stageSelectedNodeIds = stageSelectedNodeIds,
        gestureActive = controller.hasActiveGesture,
    )
    val inspectionRegistry = LocalStageInspectionRegistry.current
    val dragPreview = LocalStageDragPreview.current
    val clockProvider = LocalDeckClockProvider.current
    val renderSession = LocalRenderSession.current
    val drawObserver = LocalTimelineOverlayDrawObserver.current
    val stageBg = LocalDeckTheme.current.colors.background
    val isLightStage = wcagRelativeLuminance(stageBg) > 0.35f
    // jewel-exception: the accent contrasts with the slide background, not with the Studio theme
    val accent = if (isLightStage) Color(0xFF0D5BD9) else Color(0xFF4CA8FF)
    val motionPathColor = LocalDeckTheme.current.colors.motionPathPreview
    val textMeasurer = rememberTextMeasurer()

    val targetNodeId = when (selectedRef) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> selectedRef.nodeId
        is DocumentTimelineTrackRef.SpecimenTrackBar -> selectedRef.nodeId
        is DocumentTimelineTrackRef.TransitionTrackBar -> selectedRef.nodeId
        is DocumentTimelineTrackRef.LoopTrackBar -> selectedRef.nodeId
    }
    val targetLabel = controller.snapshot.snapshot.tracks.firstOrNull { it.trackId == selectedRef.trackId }?.label
        ?: when (selectedRef) {
            is DocumentTimelineTrackRef.LoopTrackBar -> "Loop · ${selectedRef.label}"
            else -> TimelineDisplayNames.humanizeId(targetNodeId)
        }

    val targetAncestorIds = remember(selectedRef, controller.store.document) {
        val slideId = trackRefSlideId(selectedRef)
        val slide = controller.store.document.slides.firstOrNull { it.id == slideId }
        slide?.let { stageAncestorIdsOf(it.nodes, targetNodeId) }.orEmpty()
    }

    // Derived, so the outline redraws only when the node crosses the "not visible now" line, not on
    // every alpha change during playback.
    val notVisibleNowState = remember(inspectionRegistry, targetNodeId, targetAncestorIds) {
        derivedStateOf {
            inspectionRegistry != null &&
                stageOutlineStyleFor(inspectionRegistry.visibleAlphaOf(targetNodeId, targetAncestorIds)) ==
                StageOutlineStyle.NotVisibleNow
        }
    }

    // A node that is not on stage at the playhead (its build-in has not started, or its build-out has
    // finished) gets no outline and no label: the stage shows nothing there to point at. Derived, so the
    // overlay redraws only when the node crosses that line.
    val offStageState = remember(inspectionRegistry, targetNodeId) {
        derivedStateOf { inspectionRegistry != null && targetNodeId in inspectionRegistry.offStageIds }
    }

    // The selected travelling element's move, from its laid-out endpoints (containers and flow
    // layout included), and its own path when it has one.
    // The stage path editor draws the selected Magic Move bar's path itself, with its handles.
    val editedByPathEditor = hoveredRef == null && selectedRef is DocumentTimelineTrackRef.TransitionTrackBar &&
        controller.currentPresentedSlideId?.let { magicMoveEditRef(controller.store.document, it, selectedRef, stageSelectedNodeIds) } != null &&
        !controller.hasMultiRowSelection
    val restingSizes = remember(controller, inspectionRegistry) { inspectionRegistry?.let { RestingStageSizes(controller, it) } }
    // Derived, and read in the draw, so a new measured size redraws the path without recomposing.
    val motionPreviewState = remember(selectedRef, controller.store.document, controller.activeThemeName, restingSizes) {
        derivedStateOf {
            (selectedRef as? DocumentTimelineTrackRef.TransitionTrackBar)?.let { bar ->
                magicMoveStagePreview(controller.store.document, controller.activeThemeName, bar) { pair ->
                    restingSizes?.of(if (controller.currentPresentedSlideId == bar.fromSlideId) pair.fromNodeId else pair.nodeId)
                }
            }
        }
    }

    Canvas(
        // Clipped to the slide, so the inflated dashed outline of a node at the edge stays on it (#206).
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .testTag("ciacola-stage-selection-overlay")
            .semantics { contentDescription = "selected=${selectedRef.trackId} node=$targetNodeId" },
    ) {
        drawObserver?.invoke()
        val stageW = controller.store.document.stage.width.toFloat().coerceAtLeast(1f)
        val stageH = controller.store.document.stage.height.toFloat().coerceAtLeast(1f)
        val scaleX = size.width / stageW
        val scaleY = size.height / stageH

        // 1. Draw cross-slide motion path preview if selected track is a travelling transition node.
        //    Only while hovering the track or during an active drag; a bent path also shows while
        //    its bar is selected, so the author sees the arc they chose.
        val motionPreview = motionPreviewState.value.takeUnless { editedByPathEditor }
        if (motionPreview != null && (decision.drawMotionPath || motionPreview.pathData != null)) {
            val s = Offset(motionPreview.start.x * scaleX, motionPreview.start.y * scaleY)
            val e = Offset(motionPreview.end.x * scaleX, motionPreview.end.y * scaleY)
            val path = motionPreview.pathData?.let {
                stagePathFrom(it, motionPreview.start, motionPreview.end, scaleX, scaleY)
            } ?: Path().apply {
                moveTo(s.x, s.y)
                lineTo(e.x, e.y)
            }
            drawPath(
                path = path,
                color = motionPathColor,
                style = Stroke(width = 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)),
            )
            // jewel-exception: the ring contrasts with the slide background, not with the Studio theme
            val dotRing = if (isLightStage) Color.White else Color(0xFF0B0D12)
            drawCircle(color = dotRing, radius = 8f, center = s)
            drawCircle(color = motionPathColor, radius = 6f, center = s)
            drawCircle(color = dotRing, radius = 8f, center = e)
            drawCircle(color = motionPathColor, radius = 6f, center = e)
        }

        // 2. Highlight live stage bounds for the selected track's node — skipped when the stage
        //    selection chrome already outlines that node (one outline per selection).
        if (!decision.drawOutline || offStageState.value) return@Canvas
        @Suppress("UNUSED_VARIABLE")
        val boundsRev = inspectionRegistry?.boundsVersion
        @Suppress("UNUSED_VARIABLE")
        val playhead = controller.playheadMs
        @Suppress("UNUSED_VARIABLE")
        val dragOffset = dragPreview?.offsetFor(targetNodeId)
        val liveClock = clockProvider?.invoke()
        val restSeg = liveClock?.segment as? DocSegment.Rest
        if (restSeg != null && renderSession != null && renderSession.playsHeldLoops) {
            val restSlide = controller.store.document.slides.firstOrNull { it.id == restSeg.slideId }
            val hasLoopOnTarget = selectedRef is DocumentTimelineTrackRef.LoopTrackBar ||
                (restSlide != null && nodeOrAncestorHasRestingLoop(restSlide.nodes, targetNodeId, restSeg.beat))
            if (hasLoopOnTarget) {
                @Suppress("UNUSED_VARIABLE")
                val heldLoopMs = renderSession.heldRestMillis(restSeg)
            }
        }
        val rawStageBounds = inspectionRegistry?.liveStageBoundsOf(targetNodeId)
            ?: findFallbackNodeBounds(controller.store.document, selectedRef)
            ?: return@Canvas

        val mapped = Rect(
            left = rawStageBounds.left * scaleX,
            top = rawStageBounds.top * scaleY,
            right = rawStageBounds.right * scaleX,
            bottom = rawStageBounds.bottom * scaleY,
        )
        if (mapped.width <= 0f || mapped.height <= 0f) return@Canvas

        val pad = 6.dp.toPx()
        val stroke = 2.5.dp.toPx()
        // A node that shows nothing at the playhead (not entered yet, or fully exited) keeps its rest
        // frame, drawn faded with short dashes so it reads as "not visible now".
        val notVisibleNow = notVisibleNowState.value
        val dash = if (notVisibleNow) {
            PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 5.dp.toPx()), 0f)
        } else {
            PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 6.dp.toPx()), 0f)
        }
        val inflated = Rect(mapped.left - pad, mapped.top - pad, mapped.right + pad, mapped.bottom + pad)
        // Outline only: a fill wash over an absent node's ghost covers real slide content.
        drawRoundRect(
            color = if (notVisibleNow) accent.copy(alpha = NOT_VISIBLE_NOW_OUTLINE_ALPHA) else accent,
            topLeft = inflated.topLeft,
            size = inflated.size,
            cornerRadius = CornerRadius(8.dp.toPx()),
            style = Stroke(width = stroke, pathEffect = dash),
        )

        if (!decision.drawLabelPill) return@Canvas
        val layout = textMeasurer.measure(
            text = targetLabel,
            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = STAGE_SELECTION_CHIP_TEXT),
            maxLines = 1,
        )
        val chipPadH = 8.dp.toPx()
        val chipPadV = 4.dp.toPx()
        val chipStroke = 1.5.dp.toPx()
        val chipW = layout.size.width + chipPadH * 2
        val chipH = layout.size.height + chipPadV * 2
        val chipPos = computeSelectionChipOffset(
            anchor = inflated.inflate(stroke / 2f + chipStroke / 2f),
            chipSize = Size(chipW, chipH),
            canvasSize = size,
            gapPx = 6.dp.toPx(),
            marginPx = 4.dp.toPx(),
        )
        val chipCorner = CornerRadius(6.dp.toPx())
        drawRoundRect(STAGE_SELECTION_CHIP_FILL, chipPos, Size(chipW, chipH), chipCorner)
        drawRoundRect(accent, chipPos, Size(chipW, chipH), chipCorner, style = Stroke(width = chipStroke))
        drawText(layout, topLeft = Offset(chipPos.x + chipPadH, chipPos.y + chipPadV))
    }
}

/** What the stage overlay draws for the current timeline state (pure for tests). */
data class TimelineStageOverlayDecision(
    val drawOutline: Boolean,
    val drawLabelPill: Boolean,
    val drawMotionPath: Boolean,
)

/**
 * The floating track label pill is shown only while the pointer hovers a timeline track, never at
 * rest. The dashed timeline outline is skipped when the stage selection already outlines the node, and
 * the cross-slide motion-path marker only appears while hovering the track or dragging.
 */
fun timelineStageOverlayDecision(
    targetNodeId: String?,
    hoveringTrack: Boolean,
    stageSelectedNodeIds: Set<String>,
    gestureActive: Boolean = false,
): TimelineStageOverlayDecision {
    val alreadySelectedOnStage = targetNodeId != null && targetNodeId in stageSelectedNodeIds
    return TimelineStageOverlayDecision(
        drawOutline = hoveringTrack || !alreadySelectedOnStage,
        drawLabelPill = hoveringTrack,
        drawMotionPath = hoveringTrack || gestureActive,
    )
}

private fun rectFromFrame(node: NodeSpec): Rect? {
    val f = node.frame ?: return null
    val x = f.x?.toFloat() ?: return null
    val y = f.y?.toFloat() ?: return null
    val w = f.w?.toFloat()?.coerceAtLeast(16f) ?: 160f
    val h = node.layoutFrameHeight?.toFloat()?.coerceAtLeast(16f) ?: 64f
    return Rect(x, y, x + w, y + h)
}

/** The hover outline of a node that is not visible at the playhead keeps this share of the accent alpha. */
private const val NOT_VISIBLE_NOW_OUTLINE_ALPHA = 0.5f

private fun trackRefSlideId(ref: DocumentTimelineTrackRef): String = when (ref) {
    is DocumentTimelineTrackRef.SlideBuildTrack -> ref.slideId
    is DocumentTimelineTrackRef.SpecimenTrackBar -> ref.slideId
    is DocumentTimelineTrackRef.TransitionTrackBar -> ref.fromSlideId
    is DocumentTimelineTrackRef.LoopTrackBar -> ref.slideId
}

private fun findFallbackNodeBounds(
    doc: dev.sebastiano.ciacola.document.DeckDocument,
    ref: DocumentTimelineTrackRef,
): Rect? {
    val slideId = trackRefSlideId(ref)
    val nodeId = when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> ref.nodeId
        is DocumentTimelineTrackRef.SpecimenTrackBar -> ref.nodeId
        is DocumentTimelineTrackRef.TransitionTrackBar -> ref.nodeId
        is DocumentTimelineTrackRef.LoopTrackBar -> ref.nodeId
    }
    val slide = doc.slides.firstOrNull { it.id == slideId } ?: return null
    return findNodeRecursive(slide.nodes, nodeId)?.let(::rectFromFrame)
}

private fun findNodeRecursive(nodes: List<NodeSpec>, nodeId: String): NodeSpec? {
    for (n in nodes) {
        if (n.id == nodeId) return n
        findNodeRecursive(n.children, nodeId)?.let { return it }
    }
    return null
}

private fun nodeOrAncestorHasRestingLoop(
    nodes: List<NodeSpec>,
    targetNodeId: String,
    beat: Int,
    ancestorHasLoop: Boolean = false,
): Boolean {
    for (n in nodes) {
        val selfOrAncestor = ancestorHasLoop || n.builds.any {
            it is Build.Emphasis && it.beat == beat && it.repeat == BuildRepeat.Loop
        }
        if (n.id == targetNodeId) return selfOrAncestor
        if (n.children.isNotEmpty() &&
            nodeOrAncestorHasRestingLoop(n.children, targetNodeId, beat, selfOrAncestor)
        ) {
            return true
        }
    }
    return false
}

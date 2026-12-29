package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.LocalStoryboardTransition
import dev.sebastiano.ciacola.document.ClipPlayback
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LocalDeckClock
import dev.sebastiano.ciacola.document.LocalDeckClockProvider
import dev.sebastiano.ciacola.document.LocalRenderSession
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomBackground
import dev.sebastiano.ciacola.document.ZoomBeat
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.effects.LocalGlassLensBackdrop
import dev.sebastiano.ciacola.effects.LocalGlassLoupeGeometryObserver
import dev.sebastiano.ciacola.effects.LocalLoupeBitmapRegistry
import dev.sebastiano.ciacola.effects.LocalLoupeGeometryObserver
import dev.sebastiano.ciacola.effects.LocalOverlayStageAnchorRegistry
import dev.sebastiano.ciacola.effects.LocalShaderUniformObserver
import dev.sebastiano.ciacola.effects.LocalSlideRootCoordinates
import dev.sebastiano.ciacola.effects.LocalStageAnchorRegistry
import dev.sebastiano.ciacola.effects.LocalWarpSegmentObserver
import dev.sebastiano.ciacola.effects.StageAnchorRegistry
import dev.sebastiano.ciacola.effects.recordGlassLensBackdrop
import dev.sebastiano.ciacola.inspector.LocalEffectiveBackgroundColor
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.LocalStageParentElementId
import dev.sebastiano.ciacola.inspector.LocalStageRootCoordinates
import dev.sebastiano.ciacola.inspector.StageRootCoordinatesHolder
import dev.sebastiano.ciacola.review.LocalReviewStageBridge
import dev.sebastiano.ciacola.theme.LocalSlidePalette
import kotlin.math.min
import kotlin.math.roundToInt

/** True inside a zoom thumbnail, where nested zoom nodes draw only their frame. */
private val LocalInsideZoomThumbnail = compositionLocalOf { false }

/**
 * Where the stage-shaped thumbnail sits inside a zoom node of [frameSize]: the largest rect with
 * the stage's aspect, centred. The zoom transition maps this rect onto the whole stage.
 */
fun zoomContentRect(frameSize: Size, stageSize: Size): Rect {
    if (frameSize.width <= 0f || frameSize.height <= 0f || stageSize.width <= 0f || stageSize.height <= 0f) return Rect.Zero
    val k = min(frameSize.width / stageSize.width, frameSize.height / stageSize.height)
    val w = stageSize.width * k
    val h = stageSize.height * k
    val left = (frameSize.width - w) / 2f
    val top = (frameSize.height - h) / 2f
    return Rect(left, top, left + w, top + h)
}

/** [zoomContentRect] of zoom node [node] in stage coordinates, or `null` without an explicit frame. */
fun zoomContentRectOnStage(node: NodeSpec, stageSize: Size): Rect? {
    val f = node.frame ?: return null
    val x = f.x?.toFloat() ?: return null
    val y = f.y?.toFloat() ?: return null
    val w = f.w?.toFloat() ?: return null
    val h = f.h?.toFloat() ?: return null
    return zoomContentRect(Size(w, h), stageSize).translate(x, y)
}

/**
 * The stage rect a zoom [transition] from [from] to [to] flies through: the hub's `via` node as the
 * hub is shown at that moment. Zooming in, the hub is the slide leaving, shown at its last beat;
 * zooming out, the hub is the slide arriving, shown at its first. A change build that moves or
 * resizes the node is applied, so the flight lines up with the thumbnail on screen.
 */
fun zoomTransitionRect(transition: TransitionSpec, from: SlideSpec, to: SlideSpec, stageSize: Size): Rect? {
    val out = transition.direction?.trim().equals("out", ignoreCase = true)
    val hub = if (out) to else from
    val node = ZoomNavigation.zoomNode(hub, transition.via) ?: return null
    val beat = if (out) 0 else hub.beats.lastIndex.coerceAtLeast(0)
    // A thumbnail that is not on screen then has nothing to fly through (lint ZOOM_VIA_HIDDEN).
    // Zooming out, the hub is still arriving, where a node with an enter build has not entered yet.
    if (!JsonMergePatch.isNodePresentAtBeat(node, if (out) ClipPlayback.BEFORE_FIRST_BEAT else beat)) return null
    return zoomContentRectShown(JsonMergePatch.resolveNodeAtBeat(node, beat), stageSize)
}

/**
 * This transition from [from] as the stage draws it at [clock]: a zoom through a `via` node that
 * gives no rect is a dissolve. The slide order must follow it, because a zoom out keeps the slide
 * that leaves on top, where a dissolve would never show the slide that arrives.
 */
internal fun TransitionSpec.withoutUnusableZoom(from: SlideSpec, clock: DeckClock, document: DeckDocument): TransitionSpec {
    val cross = clock.segment as? DocSegment.Cross
    if (type != TransitionType.Zoom || via == null || cross == null || cross.fromSlideId != from.id) return this
    val to = document.slides.firstOrNull { it.id == cross.toSlideId } ?: return this
    val stageSize = Size(document.stage.width.toFloat(), document.stage.height.toFloat())
    val rect = zoomTransitionRect(this, from, to, stageSize)
    return if (rect == null || rect.width <= 0f || rect.height <= 0f) TransitionSpec(type = TransitionType.Dissolve) else this
}

/**
 * [zoomContentRectOnStage] with the node's own transform applied the way the stage draws it:
 * scaled about its `origin` (default the centre), then moved by its `offset`. `null` when the node
 * is rotated or mirrored, which a rectangle cannot follow (the zoom then dissolves; lint warns).
 */
fun zoomContentRectShown(node: NodeSpec, stageSize: Size): Rect? {
    val rect = zoomContentRectOnStage(node, stageSize) ?: return null
    val f = node.frame ?: return null
    if (node.rotation % 360.0 != 0.0) return null
    val sx = (node.scale?.scaleX ?: 1.0).toFloat()
    val sy = (node.scale?.scaleY ?: 1.0).toFloat()
    if (!(sx > 0f) || !(sy > 0f)) return null
    val pivotX = ((f.x ?: 0.0) + (node.origin?.x ?: 0.5) * (f.w ?: 0.0)).toFloat()
    val pivotY = ((f.y ?: 0.0) + (node.origin?.y ?: 0.5) * (f.h ?: 0.0)).toFloat()
    val dx = (node.offset?.x ?: 0.0).toFloat()
    val dy = (node.offset?.y ?: 0.0).toFloat()
    return Rect(
        left = pivotX + (rect.left - pivotX) * sx + dx,
        top = pivotY + (rect.top - pivotY) * sy + dy,
        right = pivotX + (rect.right - pivotX) * sx + dx,
        bottom = pivotY + (rect.bottom - pivotY) * sy + dy,
    )
}

/** Draws [stroke] in [color] over the thumbnail, just inside its frame. The width and the dashes are in stage units. */
private fun Modifier.zoomBorder(stroke: StrokeSpec, color: Color, density: Density): Modifier {
    val line = stroke.toComposeStroke(density)
    if (line.pathEffect == null) return border(stroke.width.toStageDp(density), color, RoundedCornerShape(0.dp))
    return drawWithContent {
        drawContent()
        // In a frame that is too small for the border, the two sides share the room.
        val width = minOf(line.width, size.minDimension / 2f)
        drawRect(
            color = color,
            topLeft = Offset(width / 2f, width / 2f),
            size = Size(size.width - width, size.height - width),
            style = Stroke(width, line.miter, line.cap, line.join, line.pathEffect),
        )
    }
}

/**
 * Draws a `zoom` node: the target slide as it rests on its first or last beat, scaled into the
 * node's frame (stage aspect, centred) and kept in its own graphics layer, so after the first frame
 * it costs one cached layer draw. The target draws with its own palette and background, and keeps
 * to itself: connectors bind through a thumbnail-local anchor registry (so neither the hub's nor the
 * thumbnail's connectors reach across), and it renders in a still session of its own, so it takes
 * no live specimen slot, steps no live simulation, registers no loops and samples no live clock.
 * It is inert: pointer input stops at a blocker over it (the zoom node itself still gets it), focus
 * never enters it, and it has no keyboard controller, node-click callbacks, clip scrubbing or edit
 * affordances. It registers no inspection or review targets and sees none of the hub's stage,
 * transition or Studio state. A zoom node inside a thumbnail draws only its frame.
 */
@Composable
internal fun DocumentZoomPayloadView(
    payload: ZoomPayload,
    ctx: DocumentNodeRenderContext,
    modifier: Modifier,
) {
    val doc = ctx.document
    val target = doc.slides.firstOrNull { it.id == payload.target }
    val border = payload.border
    val borderColor = border?.let { ctx.colorResolver.resolve(it.color, Color.Unspecified) }
    val framed = if (border != null && borderColor != null && borderColor != Color.Unspecified) {
        modifier.zoomBorder(border, borderColor, LocalDensity.current)
    } else {
        modifier
    }
    if (target == null || LocalInsideZoomThumbnail.current) {
        Box(framed.testTag("doc-zoom-${payload.target}"))
        return
    }
    val beat = if (payload.beat == ZoomBeat.Last) target.beats.lastIndex.coerceAtLeast(0) else 0
    val stage = ctx.stageSize
    // Semantic colours resolve through the target's palette, not the hub's.
    val resolver = remember(ctx.colorResolver, target.palette, doc.palettes) {
        ctx.colorResolver.copy(slidePaletteSpec = target.palette?.let { doc.palettes[it] })
    }
    val palette = remember(target.palette, doc.palettes, resolver) { resolveSlidePalette(target, doc, resolver) }
    // Without a background of its own, the thumbnail draws on the hub: that is the colour behind its charts and loupes.
    val hubBg = ctx.effectiveSolidBg
    val solidBg = remember(target.background, resolver, payload.background, hubBg) {
        if (payload.background == ZoomBackground.Target) resolveEffectiveSolidBackground(target, resolver) else hubBg
    }
    val lensBackdrop = if (payload.background == ZoomBackground.Target) rememberSlideLensBackdrop(target) else null
    val anchors = remember(target.id) { StageAnchorRegistry() }
    val stageRoot = remember(target.id) { StageRootCoordinatesHolder() }
    // Nothing inside a thumbnail is interactive: no keyboard capture, node clicks, clip scrubbing
    // or edit affordances.
    val stillConfig = remember(ctx.config) {
        ctx.config.copy(
            keyboardController = null,
            onNodeClick = null,
            onNodeDoubleClick = null,
            clipScrubbing = false,
            isEditMode = false,
        )
    }
    // A still session of its own: specimens sample the canonical still frame and register no loops,
    // particles keep their own canonical simulation, clips stay on their poster frame.
    val stillSession = remember(doc) { RenderSession.forStill(documentSnapshot = doc) }
    val stillClock = remember(target.id, beat) { DeckClock(DocSegment.Rest(target.id, beat), 0f, 0f) }
    val stillClockProvider = remember(stillClock) { { stillClock } }
    val targetCtx = ctx.copy(
        slide = target,
        beatIndex = beat,
        structuralClock = stillClock,
        clockProvider = stillClockProvider,
        session = stillSession,
        config = stillConfig,
        segmentPlan = SegmentPlan.Empty,
        hasPotentialHeldLoop = false,
        heldLoopProvider = { null },
        frameTransition = null,
        colorResolver = resolver,
        slidePalette = palette,
        effectiveSolidBg = solidBg,
        isAnimatedMount = false,
        isGhostSubtree = false,
        isHiddenSubtree = false,
        // The hub's live specimen chains, loupe and container context do not belong to the target.
        movableSpecimenSlotKeys = emptyMap(),
        loupeTargets = emptyList(),
        parentNodeId = null,
        parentContentPadLeftPx = 0.0,
        parentContentPadTopPx = 0.0,
        parentContentCoordsHolder = null,
        containerMotion = null,
        connectorEndpointRemap = emptyMap(),
        suppressedNodeIds = emptySet(),
        unmatchedFadingNodeIds = emptySet(),
        unmatchedAlphaProvider = { 1f },
        incomingTransition = null,
        resolveNodeAtBeat = JsonMergePatch::resolveNodeAtBeat,
        resolveNodeAfterBuild = JsonMergePatch::resolveNodeAfterBuild,
        lookaheadStore = null,
        // Read from the hub's slide: the target reads its own.
        markAnchorIds = null,
        leafDocument = null,
        leafSlide = null,
        particlesInputs = null,
    )
    Layout(
        modifier = framed.clip(RoundedCornerShape(0.dp)).testTag("doc-zoom-${payload.target}"),
        content = {
            CompositionLocalProvider(
                LocalInsideZoomThumbnail provides true,
                LocalIsGhostSubtree provides true,
                LocalStageInspectionRegistry provides null,
                LocalStagePickSlide provides null,
                LocalStageAnchorRegistry provides anchors,
                LocalOverlayStageAnchorRegistry provides null,
                LocalMovableSpecimenSlotPool provides null,
                LocalRenderSession provides stillSession,
                LocalDeckClock provides stillClock,
                LocalDeckClockProvider provides stillClockProvider,
                LocalDocumentRenderConfig provides stillConfig,
                LocalDocumentKeyboardController provides null,
                // The target's own slide context, and none of the hub's stage, transition or Studio
                // state: drag previews, parent ids, observers and loupe registries stay with the hub.
                LocalSlidePalette provides palette,
                LocalEffectiveBackgroundColor provides (solidBg ?: Color.Unspecified),
                LocalStageRootCoordinates provides stageRoot,
                LocalSlideRootCoordinates provides stageRoot,
                LocalStageDragPreview provides null,
                LocalStageParentElementId provides null,
                LocalStoryboardTransition provides null,
                LocalActiveCrossSlideContext provides null,
                LocalCrossSlideLookaheadGeometryStore provides null,
                LocalWarpChildConstraintsObserver provides null,
                LocalShaderUniformObserver provides null,
                LocalLoupeGeometryObserver provides null,
                LocalGlassLoupeGeometryObserver provides null,
                LocalLoupeBitmapRegistry provides null,
                LocalGlassLensBackdrop provides lensBackdrop,
                LocalReviewStageBridge provides null,
                LocalWarpSegmentObserver provides null,
                LocalWarpTimingObserver provides null,
            ) {
                // Drawn as a normal subtree (a ghost subtree draws nothing); its semantics are cleared
                // so the thumbnail's nodes never shadow the target slide's own test tags.
                Box(
                    Modifier
                        .fillMaxSize()
                        .clearAndSetSemantics {}
                        .onPlaced { stageRoot.coordinates = it }
                        // Keyboard traversal never enters the thumbnail.
                        .focusProperties { onEnter = { cancelFocusChange() } }
                        .focusGroup(),
                ) {
                    if (payload.background == ZoomBackground.Target) {
                        DocumentFillBackgroundBox(
                            fill = target.background,
                            fallbackColor = resolver.resolve("canvas", ctx.theme.colors.background),
                            colorResolver = resolver,
                            deckId = doc.id,
                            assetsRootDir = ctx.config.assetsRootDir,
                            modifier = Modifier.fillMaxSize().recordGlassLensBackdrop(lensBackdrop),
                        )
                    }
                    DocumentSlideRootNodes(nodes = target.nodes, ctx = targetCtx, modifier = Modifier.fillMaxSize())
                    // A blocker on top takes every pointer hit, so nothing inside the thumbnail sees
                    // presses, clicks or hover. It consumes nothing, so the zoom node itself (and the
                    // hub around it) still receives them like any other node.
                    Box(Modifier.matchParentSize().testTag("doc-zoom-input-blocker").pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } })
                }
            }
        },
    ) { measurables, constraints ->
        // The target lays out at full stage size, then scales into the frame as a cached layer.
        val stageW = stage.width.roundToInt().coerceAtLeast(1)
        val stageH = stage.height.roundToInt().coerceAtLeast(1)
        val placeable = measurables.firstOrNull()?.measure(Constraints.fixed(stageW, stageH))
        val w = constraints.maxWidth.takeIf { it != Constraints.Infinity } ?: constraints.minWidth
        val h = constraints.maxHeight.takeIf { it != Constraints.Infinity } ?: constraints.minHeight
        layout(w, h) {
            val rect = zoomContentRect(Size(w.toFloat(), h.toFloat()), Size(stageW.toFloat(), stageH.toFloat()))
            val k = if (stageW > 0) rect.width / stageW else 1f
            placeable?.placeWithLayer(0, 0) {
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = k
                scaleY = k
                translationX = rect.left
                translationY = rect.top
            }
        }
    }
}

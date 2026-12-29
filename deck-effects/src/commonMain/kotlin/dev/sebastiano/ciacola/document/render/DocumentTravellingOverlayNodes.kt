package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import dev.sebastiano.ciacola.document.autofitFrameHeight
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DecomposedTransform
import dev.sebastiano.ciacola.document.MatchedPair
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenDeclaration
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TrackHandle
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.effects.v2.LayerState
import dev.sebastiano.ciacola.inspector.LocalEffectiveBackgroundColor
import dev.sebastiano.ciacola.theme.LocalSlidePalette
import kotlin.math.roundToInt

@Composable
internal fun DocumentStaticRootOverlayNode(
    node: NodeSpec,
    slide: SlideSpec,
    restingBeat: Int,
    isFromSide: Boolean,
    trackAlphaProvider: () -> Float,
    transitionSpec: TransitionSpec,
    toSlideTransition: TransitionSpec?,
    ctx: DocumentNodeRenderContext,
    hooksEnabled: Boolean = true,
    rawNode: NodeSpec = node,
    /** Deferred build effect layer for an unmatched object (Magic Move `unmatchedExit` / `unmatchedEnter`). */
    effectLayerProvider: () -> LayerState? = { null },
    /** Set on a further copy of [node], drawn above this travelling pair. The first copy records the place of the node. */
    abovePairId: String? = null,
) {
    val lookaheadStore = ctx.lookaheadStore
    LocalNodeRecompositionObserver.current?.invoke("overlay-static:${node.id}")
    val slotPool = LocalMovableSpecimenSlotPool.current
    val slideId = slide.id
    val stageW = ctx.stageSize.width.roundToInt().coerceAtLeast(1)
    val stageH = ctx.stageSize.height.roundToInt().coerceAtLeast(1)
    val effectiveAlphaProvider: () -> Float = remember(node.opacity, trackAlphaProvider) {
        {
            val raw = (node.opacity.toFloat() * trackAlphaProvider()).coerceIn(0f, 1f)
            if (raw >= 0.9999f) 1f else raw
        }
    }
    val stageHooksMod = rememberStageNodeHooksModifier(
        nodeId = node.id,
        node = node,
        sceneIndex = ctx.sceneIndex,
        beatIndex = ctx.beatIndex,
        effectiveAlphaProvider = effectiveAlphaProvider,
        enabled = hooksEnabled && abovePairId == null,
        // The static subtree below registers each descendant with this node's alpha already in it.
        contentAlphaProvider = NO_EXTRA_CONTENT_ALPHA,
    )
    // Particles, repeat copies and glass lenses draw outside the node frame, so such a node fades without a bounded layer.
    val holdsNestedParticles = remember(node) {
        node.particles == null && (containsParticles(node) || containsRepeater(node) || containsGlassLoupe(node))
    }
    val fadesUnbounded = holdsNestedParticles ||
        (node.particles == null && leavingLoopFadesUnbounded(node, rawNode, restingBeat, isFromSide))
    val overflow = ctx.textReach.let { text -> remember(node, rawNode, text) { NodeVisualOverflow.of(node, rawNode, text = text) } }
    val isMark = node.kind == NodeKind.Mark
    val playsLoop = leavesWithLoop(rawNode, restingBeat, isFromSide)
    val rootMod = Modifier
        .testTag(if (isFromSide) "doc-overlay-exit-${node.id}" else "doc-overlay-enter-${node.id}" + abovePairId?.let { "-above-$it" }.orEmpty())
        .trackLookaheadGeometry(lookaheadStore)
        .graphicsLayer {
            // A mark sits on its text's glyphs by itself (see markBox), so it takes the stage as is.
            val t = if (isMark) MARK_OVERLAY_TRANSFORM else lookaheadStore?.get(slideId, node.id)?.decomposed
                ?: CrossSlideGeometry.nodeLocalTransform(
                    node = node,
                    x = node.frame?.x ?: 0.0,
                    y = node.frame?.y ?: 0.0,
                    w = node.frame?.w ?: 0.0,
                    h = node.layoutFrameHeight ?: 0.0,
                ).decompose()
                ?: DecomposedTransform(
                    tx = node.frame?.x ?: 0.0,
                    ty = node.frame?.y ?: 0.0,
                    rotationDeg = 0.0,
                    scaleX = 1.0,
                    scaleY = 1.0,
                )
            transformOrigin = TransformOrigin(0f, 0f)
            translationX = t.tx.toFloat()
            translationY = t.ty.toFloat()
            rotationZ = t.rotationDeg.toFloat()
            scaleX = t.scaleX.toFloat()
            scaleY = t.scaleY.toFloat()
            // A particles system fades itself (see LocalParticlesLayerAlpha), and a container that
            // holds one or plays a loop fades in a layer without bounds (see unboundedFade). A node carried by an
            // unmatched effect fades in the effect's own layer below: fading here would composite
            // it offscreen at its resting bounds and clip the motion that carries it out of them.
            alpha = if (node.particles != null || fadesUnbounded || effectLayerProvider() != null) {
                1f
            } else {
                effectiveAlphaProvider()
            }
            overflow.applyTo(this)
        }
        .unboundedFade(fadesUnbounded, effectiveAlphaProvider)
        .applyDocumentLayerState(overflow = overflow) {
            val layer = effectLayerProvider() ?: return@applyDocumentLayerState LayerState.Identity
            if (node.particles != null || fadesUnbounded) layer else layer.copy(alpha = effectiveAlphaProvider())
        }
        // An unmatched node keeps the copies of the beat it rests on while it fades. A loop draws them itself.
        .let { if (node.kind != NodeKind.Loupe && node.repeat != null && !playsLoop) it.documentRepeat(node.repeat, ctx.colorResolver) { null } else it }
        .then(stageHooksMod)
        .approachSlideConstraints(
            store = lookaheadStore,
            progressKeyProvider = { 1f },
        ) { _ ->
            if (isMark) return@approachSlideConstraints Constraints.fixed(stageW, stageH)
            val geo = lookaheadStore?.get(slideId, node.id)
            val rawW = geo?.widthPx ?: node.frame?.w?.roundToInt()
            val rawH = geo?.heightPx ?: node.layoutFrameHeight?.roundToInt()
            val ignoreZeroW = rawW == 0 && node.frame?.w == null && containsUnsizedZeroSpecimen(node, slideId, slotPool)
            val ignoreZeroH = rawH == 0 && node.frame?.h == null && containsUnsizedZeroSpecimen(node, slideId, slotPool)
            val w = if (ignoreZeroW) null else rawW
            val h = if (ignoreZeroH) null else rawH
            when {
                w != null && h != null -> Constraints.fixed(w, h)
                w != null -> Constraints(minWidth = w, maxWidth = w, minHeight = 0, maxHeight = stageH)
                h != null -> Constraints(minWidth = 0, maxWidth = stageW, minHeight = h, maxHeight = h)
                else -> Constraints(minWidth = 0, maxWidth = stageW, minHeight = 0, maxHeight = stageH)
            }
        }

    CompositionLocalProvider(
        LocalSlidePalette provides ctx.slidePalette,
        LocalEffectiveBackgroundColor provides (ctx.effectiveSolidBg ?: ctx.theme.colors.background),
        LocalParticlesLayerAlpha provides effectiveAlphaProvider.takeIf { node.particles != null },
    ) {
        RenderStaticOverlaySubtree(
            node = node,
            rawNode = rawNode,
            slide = slide,
            restingBeat = restingBeat,
            isFromSide = isFromSide,
            transitionSpec = transitionSpec,
            toSlideTransition = toSlideTransition,
            ctx = ctx,
            maxWidthPx = resolveStackChildMaxWidthPx(node, ctx.stageSize.width.roundToInt()),
            modifier = rootMod,
            effectiveAlpha = 1f,
            hooksEnabled = hooksEnabled,
            attachSelfHooks = false,
            effectiveAlphaProvider = trackAlphaProvider,
        )
    }
}

/**
 * Renders a single travelling matched cross-slide `magicMove` node in the Root Transition Overlay
 * at stage origin `(0, 0)` transformed via [EvaluatedTravellingNode.transform] (`TransformOrigin(0, 0)`)
 * and completely unclipped.
 */
@Composable
internal fun DocumentTravellingOverlayNode(
    pair: MatchedPair,
    evalProvider: () -> EvaluatedTravellingNode,
    /** The node some milliseconds before or after now, inside the same transition. */
    evalNear: (offsetMs: Float) -> EvaluatedTravellingNode,
    fromSlide: SlideSpec,
    transitionSpec: TransitionSpec,
    toSlideTransition: TransitionSpec?,
    moveTrack: TrackPlan?,
    ctx: DocumentNodeRenderContext,
) {
    val density = LocalDensity.current
    val baseNode = pair.toNode
    val fromLastBeat = fromSlide.beats.lastIndex.coerceAtLeast(0)
    val lookaheadStore = ctx.lookaheadStore
    LocalNodeRecompositionObserver.current?.invoke("overlay-matched:${pair.nodeId}")
    val fromSlideId = fromSlide.id
    val toSlideId = ctx.slide.id
    val slotPool = LocalMovableSpecimenSlotPool.current
    val stageHooksMod = rememberStageNodeHooksModifier(
        nodeId = pair.nodeId,
        node = baseNode,
        sceneIndex = ctx.sceneIndex,
        beatIndex = ctx.beatIndex,
        effectiveAlphaProvider = {
            val eval = evalProvider()
            (eval.resolvedNode.opacity.toFloat() * eval.opacity).coerceIn(0f, 1f)
        },
        enabled = true,
    )

    val fromRepeat = pair.fromNode.repeat
    val toRepeat = pair.toNode.repeat
    val drawsRepeat = baseNode.kind != NodeKind.Loupe && (fromRepeat != null || toRepeat != null)
    // Particles, repeat copies and glass lenses draw outside the node frame, so such a node fades without a bounded layer.
    val holdsNestedParticles = remember(pair) {
        baseNode.particles == null &&
            (
                containsParticles(baseNode) || containsRepeater(pair.fromNode) || containsRepeater(pair.toNode) ||
                    containsGlassLoupe(pair.fromNode) || containsGlassLoupe(pair.toNode)
                )
    }
    val overflow = ctx.textReach.let { text -> remember(pair, text) { NodeVisualOverflow.of(pair.fromNode, pair.toNode, text = text) } }
    val codeGrowthPx: () -> Float = remember(pair, lookaheadStore, fromSlideId, toSlideId) {
        if (containsCode(pair.toNode)) {
            { travellingCodeGrowthPx(lookaheadStore?.get(fromSlideId, pair.fromNodeId), lookaheadStore?.get(toSlideId, pair.nodeId)) }
        } else {
            { 0f }
        }
    }
    val shutterMs = LocalLiveMotionBlurMs.current
    val smearSource = remember(pair, evalProvider, evalNear, shutterMs, overflow, codeGrowthPx, lookaheadStore, fromSlideId, toSlideId) {
        if (shutterMs <= 0f || containsLoupe(pair.fromNode) || containsLoupe(pair.toNode)) {
            null
        } else {
            TravelSmearSource(pair.fromNode, pair.toNode, shutterMs / 2, overflow, codeGrowthPx) { offsetMs ->
                val fromGeo = lookaheadStore?.get(fromSlideId, pair.fromNodeId)
                val toGeo = lookaheadStore?.get(toSlideId, pair.nodeId)
                travelPlace(pair, if (offsetMs == 0f) evalProvider() else evalNear(offsetMs), fromGeo, toGeo)
            }
        }
    }
    val overlayTransformMod = Modifier
        .testTag("doc-overlay-node-${pair.nodeId}")
        .trackLookaheadGeometry(lookaheadStore)
        .travelMotionBlur(smearSource)
        .graphicsLayer {
            val eval = evalProvider()
            val fromGeo = lookaheadStore?.get(fromSlideId, pair.fromNodeId)
            val toGeo = lookaheadStore?.get(toSlideId, pair.nodeId)
            val t = travelTransform(pair, eval, fromGeo, toGeo)
            transformOrigin = TransformOrigin(0f, 0f)
            translationX = t.tx.toFloat() + eval.pathOffset.x
            translationY = t.ty.toFloat() + eval.pathOffset.y
            rotationZ = t.rotationDeg.toFloat()
            scaleX = t.scaleX.toFloat()
            scaleY = t.scaleY.toFloat()
            // A particles system fades itself (see LocalParticlesLayerAlpha), and a container that
            // holds one fades in a layer without bounds (see unboundedFade).
            alpha = if (baseNode.particles != null || holdsNestedParticles) 1f else eval.opacity
            overflow.applyTo(this, codeGrowthPx())
        }
        .unboundedFade(holdsNestedParticles) { evalProvider().opacity }
        // The copies follow the move: they blend from the outgoing slide's repeat to the incoming one's.
        .let {
            if (drawsRepeat) {
                it.documentRepeatTransition(fromRepeat, toRepeat, ctx.colorResolver) { evalProvider().moveProgress }
            } else {
                it
            }
        }
        .then(stageHooksMod)
        .approachSlideConstraints(
            store = lookaheadStore,
            progressKeyProvider = { evalProvider().moveProgress },
        ) { _ ->
            // Compose guarantees approachMeasure executes strictly after SceneA/SceneB Lookahead
            // placements have populated lookaheadStore on the very same frame (zero 1-frame lag).
            val p = evalProvider().moveProgress
            val stageW = ctx.stageSize.width.roundToInt().coerceAtLeast(1)
            val stageH = ctx.stageSize.height.roundToInt().coerceAtLeast(1)
            val fromGeo = lookaheadStore?.get(fromSlideId, pair.fromNodeId)
            val toGeo = lookaheadStore?.get(toSlideId, pair.nodeId)
            val rawFromW = fromGeo?.widthPx ?: pair.fromNode.frame?.w?.roundToInt()
            val rawFromH = fromGeo?.heightPx ?: pair.fromNode.layoutFrameHeight?.roundToInt()
            val rawToW = toGeo?.widthPx ?: pair.toNode.frame?.w?.roundToInt()
            val rawToH = toGeo?.heightPx ?: pair.toNode.layoutFrameHeight?.roundToInt()
            val fromW = if (rawFromW == 0 && pair.fromNode.frame?.w == null && containsUnsizedZeroSpecimen(pair.fromNode, fromSlideId, slotPool)) null else rawFromW
            val fromH = if (rawFromH == 0 && pair.fromNode.frame?.h == null && containsUnsizedZeroSpecimen(pair.fromNode, fromSlideId, slotPool)) null else rawFromH
            val toW = if (rawToW == 0 && pair.toNode.frame?.w == null && containsUnsizedZeroSpecimen(pair.toNode, toSlideId, slotPool)) null else rawToW
            val toH = if (rawToH == 0 && pair.toNode.frame?.h == null && containsUnsizedZeroSpecimen(pair.toNode, toSlideId, slotPool)) null else rawToH
            when {
                fromW != null && toW != null && fromH != null && toH != null -> {
                    val iw = (fromW + (toW - fromW) * p).roundToInt().coerceAtLeast(0)
                    val ih = (fromH + (toH - fromH) * p).roundToInt().coerceAtLeast(0)
                    Constraints.fixed(iw, ih)
                }
                fromW != null && toW != null -> {
                    val iw = (fromW + (toW - fromW) * p).roundToInt().coerceAtLeast(0)
                    Constraints(minWidth = iw, maxWidth = iw, minHeight = 0, maxHeight = stageH)
                }
                fromH != null && toH != null -> {
                    val ih = (fromH + (toH - fromH) * p).roundToInt().coerceAtLeast(0)
                    Constraints(minWidth = 0, maxWidth = stageW, minHeight = ih, maxHeight = ih)
                }
                else -> Constraints(minWidth = 0, maxWidth = stageW, minHeight = 0, maxHeight = stageH)
            }
        }

    when (baseNode.kind) {
        NodeKind.Text -> {
            val lazyTextRenderState: () -> DocumentTextRenderState = remember(
                lookaheadStore, fromSlideId, toSlideId, pair, moveTrack, ctx.clockProvider,
                transitionSpec, toSlideTransition, evalProvider, ctx.colorResolver,
            ) {
                {
                    val fromGeo = lookaheadStore?.get(fromSlideId, pair.fromNodeId)
                    val toGeo = lookaheadStore?.get(toSlideId, pair.nodeId)
                    DocumentMotionEvaluator.resolveTravellingTextRenderState(
                        fromNode = pair.fromNode,
                        toNode = pair.toNode,
                        nodeId = pair.nodeId,
                        fromEndpointMinWidthPx = fromGeo?.measuredTextMinWidthPx,
                        toEndpointMinWidthPx = toGeo?.measuredTextMinWidthPx,
                        fromEndpointMaxWidthPx = fromGeo?.measuredTextMaxWidthPx,
                        toEndpointMaxWidthPx = toGeo?.measuredTextMaxWidthPx,
                        fromEndpointSurfacePadPx = fromGeo?.surfaceHorizontalPadPx,
                        toEndpointSurfacePadPx = toGeo?.surfaceHorizontalPadPx,
                        fallbackFromAvailableWidth = pair.fromAvailableWidth,
                        fallbackToAvailableWidth = pair.toAvailableWidth,
                        moveTrack = moveTrack,
                        clock = ctx.clockProvider(),
                        transitionSpec = transitionSpec,
                        toSlideTransition = toSlideTransition,
                        isDescendant = false,
                        fromEndpointLayoutWidthPx = fromGeo?.measuredTextLayoutWidthPx,
                        toEndpointLayoutWidthPx = toGeo?.measuredTextLayoutWidthPx,
                        colorResolver = ctx.colorResolver,
                    ) ?: evalProvider().textState ?: DocumentTextRenderState.Rest(
                        payload = pair.toNode.text ?: pair.fromNode.text ?: TextPayload(RichTextValue.Plain("")),
                    )
                }
            }
            val textSurface = pair.toNode.text?.surface ?: pair.fromNode.text?.surface
            val travellingVerticalAlign = remember(pair.fromNode.text, pair.toNode.text, evalProvider) {
                travellingTextVerticalAlignment(pair.fromNode.text, pair.toNode.text) { evalProvider().moveProgress }
            }
            // A mark on the outgoing slide also follows this text while it fades out.
            ProvideTextGlyphSink(pair.nodeId, ctx.slide, outgoing = fromSlide, outgoingId = pair.fromNodeId) {
            DocumentTextPayloadView(
                renderState = lazyTextRenderState,
                surface = textSurface,
                document = ctx.document,
                theme = ctx.theme,
                colorResolver = ctx.colorResolver,
                fontResolverHandle = ctx.fontResolverHandle,
                density = density,
                reducedMotion = ctx.reducedMotion,
                deckId = ctx.document.id,
                assetsRootDir = ctx.config.assetsRootDir,
                maxWidthPx = baseNode.frame?.w?.roundToInt() ?: Int.MAX_VALUE,
                modifier = overlayTransformMod,
                verticalAlign = travellingVerticalAlign,
                autofitHeight = pair.toNode.autofitFrameHeight,
                // Set when either side shrinks, so a morph from such a text is fitted too.
                autofitHeightProvider = remember(pair) {
                    (pair.fromNode.autofitFrameHeight ?: pair.toNode.autofitFrameHeight)?.let { { pair.toNode.autofitFrameHeight } }
                },
                surfaceProvider = if (pair.fromNode.text?.surface != null || pair.toNode.text?.surface != null) {
                    { evalProvider().resolvedNode.text?.surface }
                } else {
                    null
                },
            )
            }
        }
        NodeKind.Shape -> {
            val baseShape = baseNode.shape!!
            DocumentShapePayloadView(
                payload = baseShape,
                colorResolver = ctx.colorResolver,
                density = density,
                deckId = ctx.document.id,
                assetsRootDir = ctx.config.assetsRootDir,
                pathTrim = null,
                modifier = overlayTransformMod,
                shapeReferenceSize = null,
                payloadProvider = { evalProvider().resolvedNode.shape ?: baseShape },
                shapeReferenceSizeProvider = { evalProvider().shapeReferenceSize },
            )
        }
        NodeKind.Image -> {
            val img = baseNode.image!!
            DocumentImagePayloadView(
                deckId = ctx.document.id,
                src = img.src,
                fit = img.fit ?: "contain",
                tint = img.tint?.let { ctx.colorResolver.resolveOrNull(it) },
                assetsRootDir = ctx.config.assetsRootDir,
                modifier = overlayTransformMod,
                playback = overlayImagePlayback(ctx, fromSlideId, pair.fromNodeId, img, outgoing = pair.fromNode.image),
                payloadProvider = if (pair.fromNode.image != pair.toNode.image) {
                    { evalProvider().resolvedNode.image ?: img }
                } else {
                    null
                },
                colorResolver = ctx.colorResolver,
            )
        }
        NodeKind.Specimen -> {
            val payload = baseNode.specimen!!
            val decl = ctx.config.specimens.find(payload.ref)
            DocumentSpecimenPayloadView(
                nodeId = pair.nodeId,
                interactive = baseNode.interactive,
                payload = payload,
                fromParams = pair.fromNode.specimen?.params.orEmpty(),
                toParams = pair.toNode.specimen?.params,
                paramProgress = 0f,
                trackProgress = { 0f },
                ctx = ctx,
                modifier = overlayTransformMod,
                isTravelling = true,
                clockProvider = ctx.clockProvider,
                evalParamProvider = {
                    val eval = evalProvider()
                    Triple(eval.specimenFromParams, eval.specimenToParams, eval.specimenParamProgress)
                },
                trackProgressProvider = {
                    val eval = evalProvider()
                    buildTravellingSpecimenTrackProgress(
                        fromNode = pair.fromNode,
                        toNode = pair.toNode,
                        fromLastBeat = fromLastBeat,
                        moveProgress = eval.moveProgress,
                        specimenDecl = decl,
                        fromSettledBeat = fromSlide.settledFromBeat,
                        toSettledBeat = ctx.slide.settledFromBeat,
                    )
                },
            )
        }
        NodeKind.Code -> TravellingCode(
            fromNode = pair.fromNode,
            rawFromNode = pair.rawFromNode,
            toNode = baseNode,
            rawToNode = pair.rawToNode,
            fromSlide = fromSlide,
            ctx = ctx,
            moveProgress = remember(evalProvider) { { evalProvider().moveProgress } },
            resolvedNode = remember(evalProvider) { { evalProvider().resolvedNode } },
            modifier = overlayTransformMod,
        )
        NodeKind.Stack -> {
            val resolvedNodeProvider = remember(evalProvider) { { evalProvider().resolvedNode } }
            val moveProgressProvider = remember(evalProvider) { { evalProvider().moveProgress } }
            val exitAlphaProvider = remember(evalProvider) { { evalProvider().exitAlpha } }
            val enterAlphaProvider = remember(evalProvider) { { evalProvider().enterAlpha } }
            TravellingStackContainer(
                fromNode = pair.fromNode,
                toNode = pair.toNode,
                settledNode = baseNode,
                fromSlide = fromSlide,
                resolvedNodeProvider = resolvedNodeProvider,
                moveProgressProvider = moveProgressProvider,
                exitAlphaProvider = exitAlphaProvider,
                enterAlphaProvider = enterAlphaProvider,
                transitionSpec = transitionSpec,
                toSlideTransition = toSlideTransition,
                moveTrack = moveTrack,
                ctx = ctx,
                modifier = overlayTransformMod,
                rawFromNode = pair.rawFromNode,
                rawToNode = pair.rawToNode,
            )
        }
        NodeKind.Row, NodeKind.Column -> {
            val resolvedNodeProvider = remember(evalProvider) { { evalProvider().resolvedNode } }
            val moveProgressProvider = remember(evalProvider) { { evalProvider().moveProgress } }
            val exitAlphaProvider = remember(evalProvider) { { evalProvider().exitAlpha } }
            val enterAlphaProvider = remember(evalProvider) { { evalProvider().enterAlpha } }
            TravellingFlowContainer(
                fromNode = pair.fromNode,
                toNode = pair.toNode,
                settledNode = baseNode,
                isRow = baseNode.kind == NodeKind.Row,
                fromSlide = fromSlide,
                resolvedNodeProvider = resolvedNodeProvider,
                moveProgressProvider = moveProgressProvider,
                exitAlphaProvider = exitAlphaProvider,
                enterAlphaProvider = enterAlphaProvider,
                transitionSpec = transitionSpec,
                toSlideTransition = toSlideTransition,
                moveTrack = moveTrack,
                ctx = ctx,
                modifier = overlayTransformMod,
                rawFromNode = pair.rawFromNode,
                rawToNode = pair.rawToNode,
            )
        }
        NodeKind.Connector -> {
            val baseConn = ctx.connectorPayload(baseNode.connector!!)
            DocumentConnectorPayloadView(
                payload = baseConn,
                colorResolver = ctx.colorResolver,
                density = density,
                pathTrim = null,
                modifier = overlayTransformMod,
                payloadProvider = if (pair.fromNode.connector != pair.toNode.connector) {
                    { evalProvider().resolvedNode.connector?.let { ctx.connectorPayload(it) } ?: baseConn }
                } else {
                    null
                },
            )
        }
        NodeKind.Loupe -> {
            val resolvedNodeProvider = remember(evalProvider) { { evalProvider().resolvedNode } }
            val moveProgressProvider = remember(evalProvider) { { evalProvider().moveProgress } }
            val exitAlphaProvider = remember(evalProvider) { { evalProvider().exitAlpha } }
            val enterAlphaProvider = remember(evalProvider) { { evalProvider().enterAlpha } }
            TravellingLoupeContainer(
                fromNode = pair.fromNode,
                toNode = pair.toNode,
                settledNode = baseNode,
                fromSlide = fromSlide,
                resolvedNodeProvider = resolvedNodeProvider,
                moveProgressProvider = moveProgressProvider,
                exitAlphaProvider = exitAlphaProvider,
                enterAlphaProvider = enterAlphaProvider,
                transitionSpec = transitionSpec,
                toSlideTransition = toSlideTransition,
                moveTrack = moveTrack,
                ctx = ctx,
                modifier = overlayTransformMod,
                rawFromNode = pair.rawFromNode,
                rawToNode = pair.rawToNode,
            )
        }
        NodeKind.Particles -> CompositionLocalProvider(LocalParticlesLayerAlpha provides { evalProvider().opacity }) {
            DocumentParticlesPayloadView(
                rawNode = pair.rawToNode,
                resolvedNode = baseNode,
                payload = baseNode.particles!!,
                ctx = ctx,
                modifier = overlayTransformMod,
            )
        }
        NodeKind.Zoom -> DocumentZoomPayloadView(payload = baseNode.zoom!!, ctx = ctx, modifier = overlayTransformMod)
        NodeKind.Mark -> StaticMarkView(baseNode.mark!!, ctx.colorResolver, { ctx.clockProvider() }, overlayTransformMod) {
            evalProvider().resolvedNode.mark
        }
        NodeKind.Chart, NodeKind.Table -> TravellingChartOrTable(
            fromNode = pair.fromNode,
            rawFromNode = pair.rawFromNode,
            toNode = baseNode,
            rawToNode = pair.rawToNode,
            fromSlide = fromSlide,
            ctx = ctx,
            moveProgress = remember(evalProvider) { { evalProvider().moveProgress } },
            resolvedNode = remember(evalProvider) { { evalProvider().resolvedNode } },
            modifier = overlayTransformMod,
        )
        null -> Unit
    }
}

/**
 * The progress of each specimen track while its specimen travels from one slide to the next: from
 * where the outgoing slide left the track to where the incoming slide starts it. [fromSettledBeat]
 * and [toSettledBeat] are the slides' [SlideSpec.settledFromBeat]: a reprise shows every track as
 * it stands on its hub's last beat, both when it arrives and when it leaves.
 */
internal fun buildTravellingSpecimenTrackProgress(
    fromNode: NodeSpec,
    toNode: NodeSpec,
    fromLastBeat: Int,
    moveProgress: Float,
    specimenDecl: SpecimenDeclaration?,
    fromSettledBeat: Int? = null,
    toSettledBeat: Int? = null,
): (TrackHandle) -> Float {
    if (specimenDecl == null) return { 0f }
    val fromOverrides = fromNode.specimen?.tracks.orEmpty()
    val toOverrides = toNode.specimen?.tracks.orEmpty()
    val p = moveProgress.coerceIn(0f, 1f)
    return { handle ->
        val decl = specimenDecl.tracks.firstOrNull { it.name == handle.name }
        val fromBeat = fromOverrides[handle.name]?.beat ?: decl?.beat ?: 0
        val toBeat = toOverrides[handle.name]?.beat ?: decl?.beat ?: 0
        val fromVal = if ((fromSettledBeat ?: fromLastBeat) >= fromBeat) 1f else 0f
        // At slide B's Start (before Entrance(B)), beat-0 and later tracks are at 0f.
        val toVal = if (toBeat <= (toSettledBeat ?: -1)) 1f else 0f
        fromVal + (toVal - fromVal) * p
    }
}

/**
 * Memoizes [MagicMoveUnmatchedEffects.evaluate] per segment timestamp and lookahead geometry
 * revision so cross-slide unmatched effect layer states stay crisp once lookahead sizes arrive.
 */

/** An unmatched mark in the overlay: placed at the stage origin, like on its slide. */
private val MARK_OVERLAY_TRANSFORM = DecomposedTransform(tx = 0.0, ty = 0.0, rotationDeg = 0.0, scaleX = 1.0, scaleY = 1.0)

/**
 * The transform of a travelling element, without its [EvaluatedTravellingNode.pathOffset]. A curve such
 * as a spring can take it past its end, but not turn it over.
 */
private fun travelTransform(
    pair: MatchedPair,
    eval: EvaluatedTravellingNode,
    fromGeo: MeasuredEndpointGeometry?,
    toGeo: MeasuredEndpointGeometry?,
): DecomposedTransform {
    val start = fromGeo?.decomposed ?: pair.fromTransform
    val end = toGeo?.decomposed ?: pair.toTransform
    val from = start.withLeastTurnTo(end)
    val to = end.withLeastTurnTo(start)
    val now = DecomposedTransform.lerpAboutPivot(
        from = from,
        to = to,
        p = eval.moveProgress.toDouble(),
        fromPivot = pivotOf(pair.fromNode, fromGeo?.widthPx, fromGeo?.heightPx),
        toPivot = pivotOf(pair.toNode, toGeo?.widthPx, toGeo?.heightPx),
    )
    fun scale(a: Double, b: Double, at: Double): Double = if (a >= 0.0 && b >= 0.0) at.coerceAtLeast(0.0) else at
    return now.copy(scaleX = scale(from.scaleX, to.scaleX, now.scaleX), scaleY = scale(from.scaleY, to.scaleY, now.scaleY))
}

/** Where a travelling element is, and its size when both slides tell it. */
private fun travelPlace(
    pair: MatchedPair,
    eval: EvaluatedTravellingNode,
    fromGeo: MeasuredEndpointGeometry?,
    toGeo: MeasuredEndpointGeometry?,
): TravelPlace {
    val p = eval.moveProgress
    fun between(from: Double?, to: Double?): Float? =
        if (from == null || to == null) null else (from + (to - from) * p).toFloat().coerceAtLeast(0f)
    return TravelPlace(
        transform = travelTransform(pair, eval, fromGeo, toGeo),
        dx = eval.pathOffset.x,
        dy = eval.pathOffset.y,
        width = between(fromGeo?.widthPx?.toDouble() ?: pair.fromNode.frame?.w, toGeo?.widthPx?.toDouble() ?: pair.toNode.frame?.w),
        height = between(fromGeo?.heightPx?.toDouble() ?: pair.fromNode.layoutFrameHeight, toGeo?.heightPx?.toDouble() ?: pair.toNode.layoutFrameHeight),
    )
}

/** The point that [node] turns about, in its own coordinates. A size that is not measured yet comes from its frame. */
private fun pivotOf(node: NodeSpec, widthPx: Int?, heightPx: Int?): Vec2 = Vec2(
    x = (node.origin?.x ?: 0.5) * (widthPx?.toDouble() ?: node.frame?.w ?: 0.0),
    y = (node.origin?.y ?: 0.5) * (heightPx?.toDouble() ?: node.layoutFrameHeight ?: 0.0),
)

package dev.sebastiano.ciacola.document.render

import androidx.compose.animation.core.Transition
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import dev.bnorm.storyboard.Frame
import dev.bnorm.storyboard.layout.decorated.DecorationScope
import dev.sebastiano.ciacola.effects.loupeClipBoundary
import dev.sebastiano.ciacola.effects.loupeVisibilityAlpha
import dev.sebastiano.ciacola.effects.LocalWarpSegmentObserver
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.ClipPlayback
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DecomposedTransform
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.effects.LocalStageAnchorRegistry
import dev.sebastiano.ciacola.effects.GlassLoupeEmergence
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.effects.v2.EffectTier
import dev.sebastiano.ciacola.effects.v2.LayerState
import dev.sebastiano.ciacola.inspector.LocalEffectiveBackgroundColor
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.LocalStageParentElementId
import dev.sebastiano.ciacola.review.LocalReviewStageBridge
import dev.sebastiano.ciacola.review.reviewTarget
import dev.sebastiano.ciacola.theme.DeckTheme
import dev.sebastiano.ciacola.theme.SlidePalette
import kotlin.math.roundToInt

/** Optional test observer invoked whenever a structural stack layout or node item composes. */
@Composable
internal fun BoxScope.DocumentContainerSurfaceImageFill(
    surface: SurfaceSpec?,
    ctx: DocumentNodeRenderContext,
) {
    val imageFill = surface?.fill as? Fill.Image ?: return
    DocumentImageFillView(
        deckId = ctx.document.id,
        src = imageFill.image.src,
        fit = imageFill.image.fit ?: "cover",
        tint = imageFill.image.tint?.let { ctx.colorResolver.resolveOrNull(it) },
        assetsRootDir = ctx.config.assetsRootDir,
        modifier = Modifier.matchParentSize(),
    )
}

@Composable
internal fun DocumentStackContainer(
    rawNode: NodeSpec,
    container: ContainerPayload,
    desc: StructuralNodeDescriptor,
    evalProvider: () -> EvaluatedNodeFrame,
    ctx: DocumentNodeRenderContext,
    parentAlreadyFading: Boolean,
    modifier: Modifier,
) {
    val density = LocalDensity.current
    val totalPad = combinePadding(container.padding, container.surface?.padding)
    val contentCoordsHolder = remember(rawNode.id) { arrayOfNulls<LayoutCoordinates>(1) }
    val childCtx = ctx.copy(
        parentNodeId = rawNode.id,
        parentContentPadLeftPx = totalPad.left,
        parentContentPadTopPx = totalPad.top,
        parentContentCoordsHolder = contentCoordsHolder,
    )
    val surfaceMod = if (desc.hasBeatChangeBuild) {
        modifier
            .let { if (container.clip) it.loupeClipBoundary().clipToBounds() else it }
            .applyDocumentSurfaceChrome(
                surfaceProvider = { evalProvider().resolvedNode.stack?.surface },
                fallbackSurface = container.surface,
                colorResolver = ctx.colorResolver,
                density = density,
                deckId = ctx.document.id,
                assetsRootDir = ctx.config.assetsRootDir,
            )
    } else {
        modifier
            .let { if (container.clip) it.loupeClipBoundary().clipToBounds() else it }
            .applyDocumentSurfaceChrome(container.surface, ctx.colorResolver, density)
    }
    val contentRecordMod = if (ctx.lookaheadStore != null) {
        Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            val lookingAhead = isLookingAhead
            layout(placeable.width, placeable.height) {
                if (lookingAhead) {
                    contentCoordsHolder[0] = coordinates
                }
                placeable.place(0, 0)
            }
        }
    } else {
        Modifier
    }

    CompositionLocalProvider(LocalStageParentElementId provides rawNode.id) {
        Box(modifier = surfaceMod, propagateMinConstraints = true) {
            if (!desc.hasBeatChangeBuild) {
                DocumentContainerSurfaceImageFill(container.surface, ctx)
            }
            val childDeliveriesProvider = remember(desc.nodeCanDeliverChildren, evalProvider) {
                if (desc.nodeCanDeliverChildren) ({ evalProvider().childDeliveries }) else EmptyChildDeliveriesProvider
            }
            val padMod = if (desc.hasBeatChangeBuild) {
                Modifier.fillMaxSize().deferredPadding(density) {
                    val live = evalProvider().resolvedNode.stack
                    combinePadding(live?.padding, live?.surface?.padding)
                }
            } else {
                Modifier.fillMaxSize().padding(totalPad.toPaddingValues(density))
            }
            DocumentStackChildrenLayout(
                children = rawNode.children,
                defaultAlign = container.alignItems ?: "topStart",
                ctx = childCtx,
                density = density,
                inheritedDeliveriesProvider = childDeliveriesProvider,
                parentAlreadyFading = parentAlreadyFading,
                parentCanDeliverChildren = desc.nodeCanDeliverChildren,
                modifier = padMod.then(contentRecordMod),
            )
        }
    }
}

private class DeferredHorizontalArrangement(
    private val justify: String?,
    private val gapProvider: () -> Double,
    private val stageDensity: Density,
) : Arrangement.Horizontal {
    override val spacing: Dp
        get() = parseHorizontalArrangement(justify, gapProvider().toStageDp(stageDensity)).spacing

    override fun Density.arrange(
        totalSize: Int,
        sizes: IntArray,
        layoutDirection: LayoutDirection,
        outPositions: IntArray,
    ) {
        val delegate = parseHorizontalArrangement(justify, gapProvider().toStageDp(stageDensity))
        with(delegate) { arrange(totalSize, sizes, layoutDirection, outPositions) }
    }
}

private class DeferredVerticalArrangement(
    private val justify: String?,
    private val gapProvider: () -> Double,
    private val stageDensity: Density,
) : Arrangement.Vertical {
    override val spacing: Dp
        get() = parseVerticalArrangement(justify, gapProvider().toStageDp(stageDensity)).spacing

    override fun Density.arrange(
        totalSize: Int,
        sizes: IntArray,
        outPositions: IntArray,
    ) {
        val delegate = parseVerticalArrangement(justify, gapProvider().toStageDp(stageDensity))
        with(delegate) { arrange(totalSize, sizes, outPositions) }
    }
}

@Composable
internal fun DocumentFlowContainer(
    rawNode: NodeSpec,
    container: ContainerPayload,
    isRow: Boolean,
    desc: StructuralNodeDescriptor,
    evalProvider: () -> EvaluatedNodeFrame,
    ctx: DocumentNodeRenderContext,
    parentAlreadyFading: Boolean,
    modifier: Modifier,
) {
    val density = LocalDensity.current
    val totalPad = combinePadding(container.padding, container.surface?.padding)
    val gapDp = (container.gap ?: 0.0).toStageDp(density)
    val contentCoordsHolder = remember(rawNode.id) { arrayOfNulls<LayoutCoordinates>(1) }
    val childCtx = ctx.copy(
        parentNodeId = rawNode.id,
        parentContentPadLeftPx = totalPad.left,
        parentContentPadTopPx = totalPad.top,
        parentContentCoordsHolder = contentCoordsHolder,
    )
    val containerMod = if (desc.hasBeatChangeBuild) {
        modifier
            .let { if (container.clip) it.loupeClipBoundary().clipToBounds() else it }
            .applyDocumentSurfaceChrome(
                surfaceProvider = {
                    val live = evalProvider().resolvedNode
                    (if (isRow) live.row else live.column)?.surface
                },
                fallbackSurface = container.surface,
                colorResolver = ctx.colorResolver,
                density = density,
                deckId = ctx.document.id,
                assetsRootDir = ctx.config.assetsRootDir,
            )
    } else {
        modifier
            .let { if (container.clip) it.loupeClipBoundary().clipToBounds() else it }
            .applyDocumentSurfaceChrome(container.surface, ctx.colorResolver, density)
    }
    val contentRecordMod = if (ctx.lookaheadStore != null) {
        Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            val lookingAhead = isLookingAhead
            layout(placeable.width, placeable.height) {
                if (lookingAhead) {
                    contentCoordsHolder[0] = coordinates
                }
                placeable.place(0, 0)
            }
        }
    } else {
        Modifier
    }

    val descriptors = rememberStructuralNodeDescriptors(
        children = rawNode.children,
        ctx = childCtx,
        parentAlreadyFading = parentAlreadyFading,
        parentCanDeliverChildren = desc.nodeCanDeliverChildren,
    )
    val evalHoldersById = remember { HashMap<String, NodeEvalCache>() }
    val evalHolders = ArrayList<NodeEvalCache>(descriptors.size)
    val activeIds = HashSet<String>(descriptors.size)
    val deliveriesProviderOrNull: (() -> Map<String, ChildDeliveryOverride>)? = remember(
        desc.nodeCanDeliverChildren,
        evalProvider,
    ) {
        if (desc.nodeCanDeliverChildren) ({ evalProvider().childDeliveries }) else null
    }
    for (childDesc in descriptors) {
        val id = childDesc.rawNode.id
        activeIds.add(id)
        val existing = evalHoldersById[id]
        val holder = existing ?: NodeEvalCache(childDesc, childCtx, density.density, deliveriesProviderOrNull).also {
            evalHoldersById[id] = it
        }
        evalHolders += holder
    }
    if (evalHoldersById.size > activeIds.size) {
        evalHoldersById.keys.retainAll(activeIds)
    }
    SideEffect {
        for (i in descriptors.indices) {
            evalHolders[i].commit(descriptors[i], childCtx, density.density, deliveriesProviderOrNull)
        }
    }

    CompositionLocalProvider(LocalStageParentElementId provides rawNode.id) {
        Box(modifier = containerMod, propagateMinConstraints = true) {
            if (!desc.hasBeatChangeBuild) {
                DocumentContainerSurfaceImageFill(container.surface, ctx)
            }
            val innerMod = if (desc.hasBeatChangeBuild) {
                Modifier
                    .deferredPadding(density) {
                        val liveNode = evalProvider().resolvedNode
                        val live = if (isRow) liveNode.row else liveNode.column
                        combinePadding(live?.padding, live?.surface?.padding)
                    }
                    .then(contentRecordMod)
            } else {
                Modifier
                    .padding(totalPad.toPaddingValues(density))
                    .then(contentRecordMod)
            }
            if (isRow) {
                val arrangement = if (desc.hasBeatChangeBuild) {
                    remember(container.justify, container.gap, evalProvider, density) {
                        DeferredHorizontalArrangement(
                            justify = container.justify,
                            gapProvider = { evalProvider().resolvedNode.row?.gap ?: container.gap ?: 0.0 },
                            stageDensity = density,
                        )
                    }
                } else {
                    parseHorizontalArrangement(container.justify, gapDp)
                }
                Row(
                    modifier = innerMod,
                    horizontalArrangement = arrangement,
                    verticalAlignment = parseVerticalAlignment(container.alignItems),
                ) {
                    for (i in descriptors.indices) {
                        val childDesc = descriptors[i]
                        val holder = evalHolders[i]
                        key(childDesc.rawNode.id) {
                            val w = childDesc.settledNode.weight
                            val weightMod = if (w != null && w > 0.0) Modifier.weight(w.toFloat()) else Modifier
                            DocumentFlowChildSlot(
                                desc = childDesc,
                                evalProvider = holder.evaluate,
                                evalCache = holder,
                                childCtx = childCtx,
                                parentAlreadyFading = parentAlreadyFading,
                                modifier = weightMod,
                            )
                        }
                    }
                }
            } else {
                val arrangement = if (desc.hasBeatChangeBuild) {
                    remember(container.justify, container.gap, evalProvider, density) {
                        DeferredVerticalArrangement(
                            justify = container.justify,
                            gapProvider = { evalProvider().resolvedNode.column?.gap ?: container.gap ?: 0.0 },
                            stageDensity = density,
                        )
                    }
                } else {
                    parseVerticalArrangement(container.justify, gapDp)
                }
                Column(
                    modifier = innerMod,
                    verticalArrangement = arrangement,
                    horizontalAlignment = parseHorizontalAlignment(container.alignItems),
                ) {
                    for (i in descriptors.indices) {
                        val childDesc = descriptors[i]
                        val holder = evalHolders[i]
                        key(childDesc.rawNode.id) {
                            val w = childDesc.settledNode.weight
                            val weightMod = if (w != null && w > 0.0) Modifier.weight(w.toFloat()) else Modifier
                            DocumentFlowChildSlot(
                                desc = childDesc,
                                evalProvider = holder.evaluate,
                                evalCache = holder,
                                childCtx = childCtx,
                                parentAlreadyFading = parentAlreadyFading,
                                modifier = weightMod,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DocumentFlowChildSlot(
    desc: StructuralNodeDescriptor,
    evalProvider: () -> EvaluatedNodeFrame,
    evalCache: NodeEvalCache,
    childCtx: DocumentNodeRenderContext,
    parentAlreadyFading: Boolean,
    modifier: Modifier,
) {
    val itemCtx = if (desc.isGhostChild && !childCtx.isGhostSubtree) childCtx.copy(isGhostSubtree = true) else childCtx
    DocumentNodeItem(
        desc = desc,
        evalProvider = evalProvider,
        evalCache = evalCache,
        ctx = itemCtx,
        parentAlreadyFading = parentAlreadyFading || desc.usesUnmatchedAlpha,
        maxWidthPx = Int.MAX_VALUE,
        modifier = modifier,
    )
}

@Composable
internal fun DocumentLoupeContainer(
    rawNode: NodeSpec,
    loupe: LoupePayload,
    desc: StructuralNodeDescriptor,
    evalProvider: () -> EvaluatedNodeFrame,
    ctx: DocumentNodeRenderContext,
    parentAlreadyFading: Boolean,
    modifier: Modifier,
) {
    val density = LocalDensity.current
    val effectiveBg = ctx.effectiveSolidBg ?: ctx.theme.colors.background
    val contentCoordsHolder = remember(rawNode.id) { arrayOfNulls<LayoutCoordinates>(1) }
    val contentRecordMod = if (ctx.lookaheadStore != null) {
        Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            val lookingAhead = isLookingAhead
            layout(placeable.width, placeable.height) {
                if (lookingAhead) {
                    contentCoordsHolder[0] = coordinates
                }
                placeable.place(0, 0)
            }
        }
    } else {
        Modifier
    }

    CompositionLocalProvider(LocalEffectiveBackgroundColor provides effectiveBg) {
        DocumentLoupeStage(
            loupe = loupe,
            progress = {
                val eval = evalProvider()
                val (_, glassFade) = loupeGlassPresentation(eval.contentEffect, ctx.reducedMotion)
                if (eval.isEffectivelyHidden) 0f else eval.layerState.alpha.coerceIn(0f, 1f) * glassFade
            },
            ctx = ctx,
            modifier = modifier.fillMaxSize(),
            emergence = { loupeGlassPresentation(evalProvider().contentEffect, ctx.reducedMotion).first },
            loupeProvider = if (desc.hasBeatChangeBuild) ({ evalProvider().resolvedNode.loupe ?: loupe }) else null,
        ) {
            val childCtx = ctx.copy(
                loupeDecorationScope = this,
                loupeTargetId = loupe.target,
                parentNodeId = rawNode.id,
                parentContentPadLeftPx = 0.0,
                parentContentPadTopPx = 0.0,
                parentContentCoordsHolder = contentCoordsHolder,
            )
            val childDeliveriesProvider = remember(desc.nodeCanDeliverChildren, evalProvider) {
                if (desc.nodeCanDeliverChildren) ({ evalProvider().childDeliveries }) else EmptyChildDeliveriesProvider
            }
            DocumentStackChildrenLayout(
                children = rawNode.children,
                defaultAlign = "topStart",
                ctx = childCtx,
                density = density,
                inheritedDeliveriesProvider = childDeliveriesProvider,
                parentAlreadyFading = parentAlreadyFading,
                parentCanDeliverChildren = desc.nodeCanDeliverChildren,
                modifier = Modifier.fillMaxSize().then(contentRecordMod),
            )
        }
    }
}

/**
 * Maps an active `emerge` / `melt` build on a glass loupe to how far the lens has risen: an
 * entrance rises (0 to 1), an exit sinks (1 to 0). `melt` spreads like a puddle, `emerge` uses the
 * swelling droplet in either direction.
 */
/**
 * How a glass loupe's `emerge` / `melt` shows: the emergence frame and an extra visibility factor.
 * With reduced motion the lens stays at its resting geometry and dissolves instead.
 */
internal fun loupeGlassPresentation(
    effect: ContentEffectInvocation?,
    reducedMotion: Boolean,
): Pair<GlassLoupeEmergence, Float> {
    val emergence = loupeGlassEmergence(effect)
    return if (reducedMotion) GlassLoupeEmergence.Resting to emergence.progress else emergence to 1f
}

internal fun loupeGlassEmergence(effect: ContentEffectInvocation?): GlassLoupeEmergence {
    if (effect == null || effect.effectId !in LoupeGlass.GLASS_EFFECTS) return GlassLoupeEmergence.Resting
    val p = effect.progress.coerceIn(0f, 1f)
    return GlassLoupeEmergence(
        progress = if (effect.kind == EffectBuildKind.Exit) 1f - p else p,
        melting = effect.effectId == LoupeGlass.MELT,
    )
}


internal fun parseBoxAlignment(value: String?): Alignment = when (value?.lowercase()) {
    "topstart", "topleft" -> Alignment.TopStart
    "topcenter", "top" -> Alignment.TopCenter
    "topend", "topright" -> Alignment.TopEnd
    "centerstart", "centerleft", "left", "start" -> Alignment.CenterStart
    "center" -> Alignment.Center
    "centerend", "centerright", "right", "end" -> Alignment.CenterEnd
    "bottomstart", "bottomleft" -> Alignment.BottomStart
    "bottomcenter", "bottom" -> Alignment.BottomCenter
    "bottomend", "bottomright" -> Alignment.BottomEnd
    else -> Alignment.TopStart
}

internal fun parseHorizontalAlignment(value: String?): Alignment.Horizontal = when (value?.lowercase()) {
    "center" -> Alignment.CenterHorizontally
    "end", "right" -> Alignment.End
    else -> Alignment.Start
}

internal fun parseVerticalAlignment(value: String?): Alignment.Vertical = when (value?.lowercase()) {
    "center" -> Alignment.CenterVertically
    "end", "bottom" -> Alignment.Bottom
    else -> Alignment.Top
}

internal fun parseHorizontalArrangement(justify: String?, gapDp: androidx.compose.ui.unit.Dp): Arrangement.Horizontal =
    when (justify?.lowercase()) {
        "center" -> Arrangement.spacedBy(gapDp, Alignment.CenterHorizontally)
        "end", "right" -> Arrangement.spacedBy(gapDp, Alignment.End)
        "spacebetween" -> Arrangement.SpaceBetween
        "spacearound" -> Arrangement.SpaceAround
        "spaceevenly" -> Arrangement.SpaceEvenly
        else -> Arrangement.spacedBy(gapDp, Alignment.Start)
    }

internal fun parseVerticalArrangement(justify: String?, gapDp: androidx.compose.ui.unit.Dp): Arrangement.Vertical =
    when (justify?.lowercase()) {
        "center" -> Arrangement.spacedBy(gapDp, Alignment.CenterVertically)
        "end", "bottom" -> Arrangement.spacedBy(gapDp, Alignment.Bottom)
        "spacebetween" -> Arrangement.SpaceBetween
        "spacearound" -> Arrangement.SpaceAround
        "spaceevenly" -> Arrangement.SpaceEvenly
        else -> Arrangement.spacedBy(gapDp, Alignment.Top)
    }

internal fun documentImagePlayback(
    ctx: DocumentNodeRenderContext,
    rawNode: NodeSpec,
    image: ImagePayload,
): DocumentImagePlayback {
    val live = ctx.isAnimatedMount && ctx.session.purpose == RenderPurpose.Present && !ctx.isGhostSubtree
    val beat = clipBeat(ctx)
    // Before its `enter` or after its `exit` the node, or a container holding it, is drawn invisible:
    // it must not play or take clicks.
    val present = !ctx.isHiddenSubtree && isNodePresent(ctx, rawNode, beat)
    return DocumentImagePlayback(
        payload = image,
        builds = rawNode.builds,
        // Keyed by source too, so a `change` build swapping `src` starts the new clip on its own playhead.
        retainKey = clipRetainKey(ctx.slide.id, rawNode.id, image),
        session = ctx.session,
        beat = beat,
        live = live,
        present = present,
        scrubbable = live && present && ctx.config.clipScrubbing,
        mirrorOf = ctx.session.clipMirrorSource,
    )
}

internal val HIDEABLE_CONTAINERS = setOf(NodeKind.Stack, NodeKind.Row, NodeKind.Column)

internal fun clipBeat(ctx: DocumentNodeRenderContext): Int? =
    ClipPlayback.effectiveBeat(ctx.structuralClock, ctx.slide.id, lastBeat = ctx.slide.beats.lastIndex)
        // A reprise plays its clips as the hub has them at its last beat, already when it arrives.
        ?.let { ctx.slide.settledFromBeat ?: it }

internal fun isNodePresent(ctx: DocumentNodeRenderContext, rawNode: NodeSpec, beat: Int? = clipBeat(ctx)): Boolean =
    beat == null || beat < 0 || JsonMergePatch.isNodePresentAtBeat(rawNode, beat)

/** Key of the [ClipPlayhead] a [RenderSession] retains for [image] on node [nodeId] of slide [slideId]. */
fun clipRetainKey(slideId: String, nodeId: String, image: ImagePayload): String = "clip:$slideId/$nodeId/${image.src}"

/**
 * Playback for an image drawn by a magicMove overlay: in show mode it shows the frame the node's
 * clip on [slideId] is on, elsewhere its poster frame.
 */
internal fun overlayImagePlayback(ctx: DocumentNodeRenderContext, slideId: String, nodeId: String, image: ImagePayload) =
    DocumentImagePlayback(
        payload = image,
        builds = emptyList(),
        retainKey = clipRetainKey(slideId, nodeId, image),
        session = ctx.session,
        beat = null,
        live = false,
        present = true,
        scrubbable = false,
        mirrorOf = if (ctx.isAnimatedMount && ctx.session.purpose == RenderPurpose.Present) ctx.session else ctx.session.clipMirrorSource,
    )

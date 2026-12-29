package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import dev.sebastiano.ciacola.effects.loupeClipBoundary
import dev.sebastiano.ciacola.document.ClipPlayback
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.effects.GlassLoupeEmergence
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.inspector.LocalEffectiveBackgroundColor
import dev.sebastiano.ciacola.inspector.LocalStageParentElementId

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
    val deferSurface = desc.hasBeatChangeBuild || desc.surfaceFollowsPieces
    val surfaceMod = if (deferSurface) {
        modifier
            .let { if (container.clip) it.loupeClipBoundary().clipToBounds() else it }
            .applyDocumentSurfaceChrome(
                surfaceProvider = { evalProvider().resolvedNode.stack?.surface },
                fallbackSurface = container.surface,
                colorResolver = ctx.colorResolver,
                density = density,
                deckId = ctx.document.id,
                assetsRootDir = ctx.config.assetsRootDir,
                surfaceAlphaProvider = if (desc.surfaceFollowsPieces) ({ evalProvider().surfaceAlpha }) else null,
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
            if (!deferSurface) {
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
    val deferSurface = desc.hasBeatChangeBuild || desc.surfaceFollowsPieces
    val containerMod = if (deferSurface) {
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
                surfaceAlphaProvider = if (desc.surfaceFollowsPieces) ({ evalProvider().surfaceAlpha }) else null,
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
        val holder = existing ?: NodeEvalCache(childDesc, childCtx, density.density, deliveriesProviderOrNull, placedByFrame = false).also {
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
            if (!deferSurface) {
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
                            gapProvider = { liveFlowGap(evalProvider().resolvedNode.row, container) },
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
                            val w = rememberFlowChildWeight(childDesc, childCtx, density.density)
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
                            gapProvider = { liveFlowGap(evalProvider().resolvedNode.column, container) },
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
                            val w = rememberFlowChildWeight(childDesc, childCtx, density.density)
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

/** The gap of [live], or of [settled] without it. A change that clears the gap leaves none: the one before it does not come back. */
private fun liveFlowGap(live: ContainerPayload?, settled: ContainerPayload): Double = (live ?: settled).gap ?: 0.0

@Composable
private fun rememberFlowChildWeight(
    desc: StructuralNodeDescriptor,
    ctx: DocumentNodeRenderContext,
    densityValue: Float,
): Double? {
    if (!desc.hasBeatChangeWeight) return desc.settledNode.weight
    return remember(desc, ctx, densityValue) {
        derivedStateOf {
            DocumentMotionEvaluator.evaluateNode(
                rawNode = desc.rawNode,
                slide = ctx.slide,
                clock = ctx.clockProvider(),
                segmentPlan = ctx.segmentPlan,
                stageSize = ctx.stageSize,
                densityValue = densityValue,
                colorResolver = ctx.colorResolver,
                reducedMotion = ctx.reducedMotion,
                specimenDecl = desc.settledNode.specimen?.ref?.let { ctx.config.specimens.find(it) },
                inheritedDelivery = null,
                magicMoveUnmatchedAlpha = 1f,
                incomingTransition = ctx.incomingTransition,
                resolveNodeAtBeat = ctx.resolveNodeAtBeat,
                resolveNodeAfterBuild = ctx.resolveNodeAfterBuild,
                heldLoop = null,
            ).resolvedNode.weight
        }
    }.value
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
    DocumentChildNodeItem(
        desc = desc,
        evalCache = evalCache,
        ctx = itemCtx,
        parentAlreadyFading = parentAlreadyFading || desc.usesUnmatchedAlpha,
        maxWidthPx = Int.MAX_VALUE,
        // Kept across recompositions, so a child that has not changed can skip.
        modifier = remember(modifier, evalProvider) { modifier.flowChildTextBoxConstraints { evalProvider().resolvedNode } },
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
            onLens = rememberStagePickLens(desc),
        ) {
            val childCtx = ctx.copy(
                loupeTargets = ctx.loupeTargets + LoupeTarget(this, loupe.target),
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

/**
 * Playback for the [image] of [rawNode]. With [changes], a `change` build of the node plays now, and
 * [image] is the one before it.
 */
internal fun documentImagePlayback(
    ctx: DocumentNodeRenderContext,
    rawNode: NodeSpec,
    image: ImagePayload,
    changes: Boolean = false,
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
        change = if (changes && beat != null && beat >= 0) {
            imageChange(image, ctx.resolveNodeAtBeat(rawNode, beat).image, ctx.slide.id, rawNode.id, incomingArrives = false)
        } else {
            null
        },
    )
}

/** The change from [outgoing] to [incoming], or `null` when nothing but the tint differs. */
private fun imageChange(
    outgoing: ImagePayload?,
    incoming: ImagePayload?,
    slideId: String,
    nodeId: String,
    incomingArrives: Boolean,
): DocumentImageChange? {
    if (outgoing == null || incoming == null || outgoing.copy(tint = null) == incoming.copy(tint = null)) return null
    return DocumentImageChange(outgoing, incoming, slideId, nodeId, incomingArrives)
}

/**
 * This playback for [shown], the image that the running change draws now. [shown] comes without its
 * tint, which can blend on every frame: a clip takes the tint of the side that it belongs to.
 */
internal fun DocumentImagePlayback.showing(shown: ImagePayload): DocumentImagePlayback {
    val change = change ?: return this
    val side = if (shown == change.incoming.copy(tint = null)) change.incoming else change.outgoing
    val image = shown.copy(tint = side.tint)
    return copy(
        payload = image,
        retainKey = clipRetainKey(change.slideId, change.nodeId, image),
        waitsOnPoster = change.incomingArrives && image.src != change.outgoing.src,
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
 * clip on [slideId] is on, elsewhere its poster frame. [outgoing] is the image that the node has on
 * [slideId], when it moves to a node with [image]. With [arrives], [slideId] is the slide that comes in,
 * and its clip has not started: it waits on its poster, also when an earlier visit left a playhead.
 */
internal fun overlayImagePlayback(
    ctx: DocumentNodeRenderContext,
    slideId: String,
    nodeId: String,
    image: ImagePayload,
    outgoing: ImagePayload? = null,
    arrives: Boolean = false,
) =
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
        waitsOnPoster = arrives,
        change = imageChange(outgoing, image, slideId, nodeId, incomingArrives = true),
    )

package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.offset
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.isWidthlessTextBox
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.document.parseBoxAlignment
import dev.sebastiano.ciacola.effects.loupeClipBoundary
import dev.sebastiano.ciacola.inspector.LocalEffectiveBackgroundColor
import kotlin.math.roundToInt

@Composable
internal fun TravellingStackContainer(
    fromNode: NodeSpec,
    toNode: NodeSpec,
    settledNode: NodeSpec,
    fromSlide: SlideSpec,
    resolvedNodeProvider: () -> NodeSpec,
    moveProgressProvider: () -> Float,
    exitAlphaProvider: () -> Float,
    enterAlphaProvider: () -> Float,
    transitionSpec: TransitionSpec,
    toSlideTransition: TransitionSpec?,
    moveTrack: TrackPlan?,
    ctx: DocumentNodeRenderContext,
    modifier: Modifier,
    rawFromNode: NodeSpec = fromNode,
    rawToNode: NodeSpec = toNode,
) {
    LocalNodeRecompositionObserver.current?.invoke("overlay-container:${settledNode.id}")
    val density = LocalDensity.current
    val container = settledNode.stack ?: return
    val fromPad = remember(fromNode) { combinePadding(fromNode.stack?.padding, fromNode.stack?.surface?.padding) }
    val toPad = remember(toNode) { combinePadding(toNode.stack?.padding, toNode.stack?.surface?.padding) }
    val surfaceProvider: () -> SurfaceSpec? = remember(resolvedNodeProvider) {
        { resolvedNodeProvider().stack?.surface }
    }
    val containerMod = modifier
        .let { if (container.clip) it.loupeClipBoundary().clipToBounds() else it }
        .applyDocumentSurfaceChrome(
            surfaceProvider = surfaceProvider,
            fallbackSurface = container.surface,
            colorResolver = ctx.colorResolver,
            density = density,
            deckId = ctx.document.id,
            assetsRootDir = ctx.config.assetsRootDir,
        )

    Box(modifier = containerMod, propagateMinConstraints = true) {
        TravellingStackChildrenLayout(
            fromChildren = fromNode.children,
            toChildren = toNode.children,
            rawFromChildren = rawFromNode.children,
            rawToChildren = rawToNode.children,
            defaultAlign = container.alignItems ?: toNode.stack?.alignItems ?: fromNode.stack?.alignItems ?: "topStart",
            fromPad = fromPad,
            toPad = toPad,
            fromSlide = fromSlide,
            moveProgressProvider = moveProgressProvider,
            exitAlphaProvider = exitAlphaProvider,
            enterAlphaProvider = enterAlphaProvider,
            transitionSpec = transitionSpec,
            toSlideTransition = toSlideTransition,
            moveTrack = moveTrack,
            ctx = ctx,
            density = density,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
internal fun TravellingLoupeContainer(
    fromNode: NodeSpec,
    toNode: NodeSpec,
    settledNode: NodeSpec,
    fromSlide: SlideSpec,
    resolvedNodeProvider: () -> NodeSpec,
    moveProgressProvider: () -> Float,
    exitAlphaProvider: () -> Float,
    enterAlphaProvider: () -> Float,
    transitionSpec: TransitionSpec,
    toSlideTransition: TransitionSpec?,
    moveTrack: TrackPlan?,
    ctx: DocumentNodeRenderContext,
    modifier: Modifier,
    rawFromNode: NodeSpec = fromNode,
    rawToNode: NodeSpec = toNode,
) {
    LocalNodeRecompositionObserver.current?.invoke("overlay-container:${settledNode.id}")
    val density = LocalDensity.current
    val loupe = settledNode.loupe ?: return
    val fromLastBeat = fromSlide.beats.lastIndex.coerceAtLeast(0)
    val fromLensVisible = JsonMergePatch.isNodePresentAtBeat(fromNode, fromLastBeat)
    val toLensVisible = JsonMergePatch.isNodePresentAtStart(toNode)
    val change = remember(fromNode, toNode, fromLensVisible, toLensVisible, ctx.travellingChildFromIds, resolvedNodeProvider, moveProgressProvider) {
        loupeLensChange(fromNode, toNode, fromLensVisible, toLensVisible, ctx.travellingChildFromIds, resolvedNodeProvider, moveProgressProvider)
    }
    val changesMode = change != null && change.outgoing.isGlass != loupe.isGlass
    val effectiveBg = ctx.effectiveSolidBg ?: ctx.theme.colors.background

    CompositionLocalProvider(LocalEffectiveBackgroundColor provides effectiveBg) {
        DocumentLoupeStage(
            loupe = loupe,
            progress = {
                // The layer of the travelling node already draws the node's own opacity.
                when {
                    !fromLensVisible && !toLensVisible -> 0f
                    // The lens of the outgoing slide fades out by itself.
                    change is LoupeLensChange.Fade && !toLensVisible -> 0f
                    fromLensVisible && toLensVisible -> 1f
                    toLensVisible -> moveProgressProvider().coerceIn(0f, 1f)
                    else -> (1f - moveProgressProvider()).coerceIn(0f, 1f)
                }
            },
            ctx = ctx,
            modifier = modifier.fillMaxSize(),
            // Two lenses with different modes each keep the settings of their own slide.
            loupeProvider = { resolvedNodeProvider().loupe?.takeIf { !changesMode } ?: loupe },
            change = change,
        ) {
            val childCtx = ctx.copy(
                loupeTargets = ctx.loupeTargets + loupeTargets(loupe, change),
            )
            TravellingStackChildrenLayout(
                fromChildren = fromNode.children,
                toChildren = toNode.children,
                rawFromChildren = rawFromNode.children,
                rawToChildren = rawToNode.children,
                defaultAlign = "topStart",
                fromPad = PaddingSpec(),
                toPad = PaddingSpec(),
                fromSlide = fromSlide,
                moveProgressProvider = moveProgressProvider,
                exitAlphaProvider = exitAlphaProvider,
                enterAlphaProvider = enterAlphaProvider,
                transitionSpec = transitionSpec,
                toSlideTransition = toSlideTransition,
                moveTrack = moveTrack,
                ctx = childCtx,
                density = density,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun TravellingStackChildrenLayout(
    fromChildren: List<NodeSpec>,
    toChildren: List<NodeSpec>,
    rawFromChildren: List<NodeSpec>,
    rawToChildren: List<NodeSpec>,
    defaultAlign: String?,
    fromPad: PaddingSpec,
    toPad: PaddingSpec,
    fromSlide: SlideSpec,
    moveProgressProvider: () -> Float,
    exitAlphaProvider: () -> Float,
    enterAlphaProvider: () -> Float,
    transitionSpec: TransitionSpec,
    toSlideTransition: TransitionSpec?,
    moveTrack: TrackPlan?,
    ctx: DocumentNodeRenderContext,
    density: Density,
    modifier: Modifier,
) {
    val fromLastBeat = fromSlide.beats.lastIndex.coerceAtLeast(0)
    val rawFromById = remember(rawFromChildren) { rawFromChildren.associateBy { it.id } }
    val rawToById = remember(rawToChildren) { rawToChildren.associateBy { it.id } }
    val entries = remember(fromChildren, toChildren, rawFromById, rawToById, fromLastBeat, ctx.travellingChildFromIds) {
        buildTravellingChildEntries(
            fromChildren = fromChildren,
            toChildren = toChildren,
            rawFromById = rawFromById,
            rawToById = rawToById,
            fromLastBeat = fromLastBeat,
            childFromIds = ctx.travellingChildFromIds,
        )
    }
    val evalCachesByKey = remember { HashMap<String, TravellingChildEvalCache>() }
    val evalCaches = ArrayList<TravellingChildEvalCache?>(entries.size)
    val activeMatchedKeys = HashSet<String>(entries.size)
    for (entry in entries) {
        if (entry is TravellingChildEntry.Matched) {
            activeMatchedKeys.add(entry.key)
            val cache = evalCachesByKey[entry.key] ?: TravellingChildEvalCache(
                entry = entry,
                fromLastBeat = fromLastBeat,
                transitionSpec = transitionSpec,
                toSlideTransition = toSlideTransition,
                moveTrack = moveTrack,
                ctx = ctx,
                moveProgressProvider = moveProgressProvider,
            ).also { evalCachesByKey[entry.key] = it }
            evalCaches += cache
        } else {
            evalCaches += null
        }
    }
    if (evalCachesByKey.size > activeMatchedKeys.size) {
        evalCachesByKey.keys.retainAll(activeMatchedKeys)
    }
    SideEffect {
        for (i in entries.indices) {
            val entry = entries[i]
            val cache = evalCaches[i]
            if (entry is TravellingChildEntry.Matched && cache != null) {
                cache.commit(entry, fromLastBeat, transitionSpec, toSlideTransition, moveTrack, ctx, moveProgressProvider)
            }
        }
    }

    val lookaheadStore = ctx.lookaheadStore
    val fromSlideId = fromSlide.id
    val toSlideId = ctx.slide.id

    Layout(
        modifier = modifier.trackLookaheadGeometry(lookaheadStore),
        content = {
            for (i in entries.indices) {
                val entry = entries[i]
                val evalCache = evalCaches[i]
                key(entry.key) {
                    val childMaxW = resolveStackChildMaxWidthPx(entry.settledLayoutNode, ctx.stageSize.width.roundToInt())
                    val childMod = if (lookaheadStore != null) {
                        Modifier.approachSlideConstraints(
                            store = lookaheadStore,
                            progressKeyProvider = moveProgressProvider,
                        ) { constraints ->
                            val mp = moveProgressProvider()
                            val effPad = DocumentMotionEvaluator.interpolatePadding(fromPad, toPad, mp.toDouble())
                            val box = resolveChildLookaheadBox(
                                entry, fromSlideId, toSlideId, mp, fromPad, toPad, effPad, lookaheadStore,
                            )
                            if (box != null) Constraints.fixed(box.width, box.height) else constraints
                        }
                    } else {
                        Modifier
                    }
                    RenderTravellingChildEntry(
                        entry = entry,
                        evalProvider = evalCache?.evaluate,
                        fromSlide = fromSlide,
                        moveProgressProvider = moveProgressProvider,
                        exitAlphaProvider = exitAlphaProvider,
                        enterAlphaProvider = enterAlphaProvider,
                        transitionSpec = transitionSpec,
                        toSlideTransition = toSlideTransition,
                        moveTrack = moveTrack,
                        ctx = ctx,
                        maxWidthPx = childMaxW,
                        modifier = childMod,
                        placeFraction = {
                            travellingPlaceFraction(entry, fromSlideId, toSlideId, moveProgressProvider(), fromPad, toPad, density, lookaheadStore)
                        },
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val mp = moveProgressProvider()
        val effectivePad = DocumentMotionEvaluator.interpolatePadding(fromPad, toPad, mp.toDouble())
        val padLeftPx = with(density) { effectivePad.left.toStageDp(density).roundToPx() }.coerceAtLeast(0)
        val padTopPx = with(density) { effectivePad.top.toStageDp(density).roundToPx() }.coerceAtLeast(0)
        val padRightPx = with(density) { effectivePad.right.toStageDp(density).roundToPx() }.coerceAtLeast(0)
        val padBottomPx = with(density) { effectivePad.bottom.toStageDp(density).roundToPx() }.coerceAtLeast(0)

        val innerConstraints = constraints.offset(-(padLeftPx + padRightPx), -(padTopPx + padBottomPx))
        val boxW = if (innerConstraints.hasBoundedWidth) innerConstraints.maxWidth else (ctx.stageSize.width.roundToInt() - padLeftPx - padRightPx).coerceAtLeast(0)
        val boxH = if (innerConstraints.hasBoundedHeight) innerConstraints.maxHeight else (ctx.stageSize.height.roundToInt() - padTopPx - padBottomPx).coerceAtLeast(0)

        val placeables = ArrayList<Placeable>(measurables.size)
        val positions = ArrayList<Pair<Int, Int>>(measurables.size)

        for (i in measurables.indices) {
            val entry = entries[i]
            val lookaheadBox = resolveChildLookaheadBox(
                entry, fromSlideId, toSlideId, mp, fromPad, toPad, effectivePad, lookaheadStore,
            )
            if (lookaheadBox != null) {
                val placeable = measurables[i].measure(Constraints.fixed(lookaheadBox.width, lookaheadBox.height))
                placeables += placeable
                positions += (lookaheadBox.x to lookaheadBox.y)
            } else {
                val node = evalCaches[i]?.evaluate?.invoke()?.resolvedNode ?: entry.settledLayoutNode
                val frame = node.frame
                val hasExplicitPos = frame?.x != null || frame?.y != null
                val xPx = (frame?.x ?: 0.0).roundToInt()
                val yPx = (frame?.y ?: 0.0).roundToInt()
                val wPx = frame?.w?.roundToInt()?.coerceAtLeast(0)
                val hPx = node.layoutFrameHeight?.roundToInt()?.coerceAtLeast(0)

                val childMaxW = when {
                    wPx != null -> wPx
                    node.isWidthlessTextBox -> Constraints.Infinity
                    hasExplicitPos -> (boxW - xPx).coerceAtLeast(0)
                    else -> boxW
                }
                val childMaxH = when {
                    hPx != null -> hPx
                    node.text?.isTextBox == true -> Constraints.Infinity
                    hasExplicitPos -> (boxH - yPx).coerceAtLeast(0)
                    else -> boxH
                }
                val childConstraints = Constraints(
                    minWidth = wPx ?: 0,
                    maxWidth = childMaxW.coerceAtLeast(wPx ?: 0),
                    minHeight = hPx ?: 0,
                    maxHeight = childMaxH.coerceAtLeast(hPx ?: 0),
                )
                val placeable = measurables[i].measure(childConstraints)
                placeables += placeable

                if (hasExplicitPos) {
                    positions += (xPx to yPx)
                } else {
                    val align = parseBoxAlignment(node.align ?: defaultAlign)
                    val offset = align.align(
                        size = IntSize(placeable.width, placeable.height),
                        space = IntSize(boxW, boxH),
                        layoutDirection = layoutDirection,
                    )
                    positions += (offset.x to offset.y)
                }
            }
        }

        val outW = if (constraints.hasBoundedWidth) constraints.maxWidth else {
            val maxRight = placeables.indices.maxOfOrNull { positions[it].first + placeables[it].width } ?: 0
            (maxRight + padLeftPx + padRightPx).coerceIn(constraints.minWidth, constraints.maxWidth)
        }
        val outH = if (constraints.hasBoundedHeight) constraints.maxHeight else {
            val maxBottom = placeables.indices.maxOfOrNull { positions[it].second + placeables[it].height } ?: 0
            (maxBottom + padTopPx + padBottomPx).coerceIn(constraints.minHeight, constraints.maxHeight)
        }

        layout(outW, outH) {
            for (i in placeables.indices) {
                val (px, py) = positions[i]
                placeables[i].place(px + padLeftPx, py + padTopPx)
            }
        }
    }
}

@Composable
internal fun TravellingFlowContainer(
    fromNode: NodeSpec,
    toNode: NodeSpec,
    settledNode: NodeSpec,
    isRow: Boolean,
    fromSlide: SlideSpec,
    resolvedNodeProvider: () -> NodeSpec,
    moveProgressProvider: () -> Float,
    exitAlphaProvider: () -> Float,
    enterAlphaProvider: () -> Float,
    transitionSpec: TransitionSpec,
    toSlideTransition: TransitionSpec?,
    moveTrack: TrackPlan?,
    ctx: DocumentNodeRenderContext,
    modifier: Modifier,
    rawFromNode: NodeSpec = fromNode,
    rawToNode: NodeSpec = toNode,
) {
    LocalNodeRecompositionObserver.current?.invoke("overlay-container:${settledNode.id}")
    val density = LocalDensity.current
    val container = (if (isRow) settledNode.row else settledNode.column) ?: return
    val fromContainer = if (isRow) fromNode.row else fromNode.column
    val toContainer = if (isRow) toNode.row else toNode.column

    val fromPad = remember(fromContainer) { combinePadding(fromContainer?.padding, fromContainer?.surface?.padding) }
    val toPad = remember(toContainer) { combinePadding(toContainer?.padding, toContainer?.surface?.padding) }
    val surfaceProvider: () -> SurfaceSpec? = remember(resolvedNodeProvider, isRow) {
        { (if (isRow) resolvedNodeProvider().row else resolvedNodeProvider().column)?.surface }
    }
    val containerMod = modifier
        .let { if (container.clip) it.loupeClipBoundary().clipToBounds() else it }
        .applyDocumentSurfaceChrome(
            surfaceProvider = surfaceProvider,
            fallbackSurface = container.surface,
            colorResolver = ctx.colorResolver,
            density = density,
            deckId = ctx.document.id,
            assetsRootDir = ctx.config.assetsRootDir,
        )

    val fromLastBeat = fromSlide.beats.lastIndex.coerceAtLeast(0)
    val rawFromById = remember(rawFromNode) { rawFromNode.children.associateBy { it.id } }
    val rawToById = remember(rawToNode) { rawToNode.children.associateBy { it.id } }
    val entries = remember(fromNode.children, toNode.children, rawFromById, rawToById, fromLastBeat, ctx.travellingChildFromIds) {
        buildTravellingChildEntries(
            fromChildren = fromNode.children,
            toChildren = toNode.children,
            rawFromById = rawFromById,
            rawToById = rawToById,
            fromLastBeat = fromLastBeat,
            childFromIds = ctx.travellingChildFromIds,
        )
    }
    val evalCachesByKey = remember { HashMap<String, TravellingChildEvalCache>() }
    val evalCaches = ArrayList<TravellingChildEvalCache?>(entries.size)
    val activeMatchedKeys = HashSet<String>(entries.size)
    for (entry in entries) {
        if (entry is TravellingChildEntry.Matched) {
            activeMatchedKeys.add(entry.key)
            val cache = evalCachesByKey[entry.key] ?: TravellingChildEvalCache(
                entry = entry,
                fromLastBeat = fromLastBeat,
                transitionSpec = transitionSpec,
                toSlideTransition = toSlideTransition,
                moveTrack = moveTrack,
                ctx = ctx,
                moveProgressProvider = moveProgressProvider,
            ).also { evalCachesByKey[entry.key] = it }
            evalCaches += cache
        } else {
            evalCaches += null
        }
    }
    if (evalCachesByKey.size > activeMatchedKeys.size) {
        evalCachesByKey.keys.retainAll(activeMatchedKeys)
    }
    SideEffect {
        for (i in entries.indices) {
            val entry = entries[i]
            val cache = evalCaches[i]
            if (entry is TravellingChildEntry.Matched && cache != null) {
                cache.commit(entry, fromLastBeat, transitionSpec, toSlideTransition, moveTrack, ctx, moveProgressProvider)
            }
        }
    }

    val lookaheadStore = ctx.lookaheadStore
    val fromSlideId = fromSlide.id
    val toSlideId = ctx.slide.id

    Box(modifier = containerMod, propagateMinConstraints = true) {
        Layout(
            modifier = Modifier
                .matchParentSize()
                .trackLookaheadGeometry(lookaheadStore),
            content = {
                for (i in entries.indices) {
                    val entry = entries[i]
                    val evalCache = evalCaches[i]
                    key(entry.key) {
                        val childMod = if (lookaheadStore != null) {
                            Modifier.approachSlideConstraints(
                                store = lookaheadStore,
                                progressKeyProvider = moveProgressProvider,
                            ) { constraints ->
                                val mp = moveProgressProvider()
                                val effPad = DocumentMotionEvaluator.interpolatePadding(fromPad, toPad, mp.toDouble())
                                val box = resolveChildLookaheadBox(
                                    entry, fromSlideId, toSlideId, mp, fromPad, toPad, effPad, lookaheadStore,
                                )
                                if (box != null) Constraints.fixed(box.width, box.height) else constraints
                            }
                        } else {
                            Modifier
                        }
                        RenderTravellingChildEntry(
                            entry = entry,
                            evalProvider = evalCache?.evaluate,
                            fromSlide = fromSlide,
                            moveProgressProvider = moveProgressProvider,
                            exitAlphaProvider = exitAlphaProvider,
                            enterAlphaProvider = enterAlphaProvider,
                            transitionSpec = transitionSpec,
                            toSlideTransition = toSlideTransition,
                            moveTrack = moveTrack,
                            ctx = ctx,
                            maxWidthPx = Int.MAX_VALUE,
                            modifier = childMod,
                            placeFraction = {
                                travellingPlaceFraction(entry, fromSlideId, toSlideId, moveProgressProvider(), fromPad, toPad, density, lookaheadStore)
                            },
                        )
                    }
                }
            },
        ) { measurables, constraints ->
            val mp = moveProgressProvider()
            val effectivePad = DocumentMotionEvaluator.interpolatePadding(fromPad, toPad, mp.toDouble())
            val padLeftPx = with(density) { effectivePad.left.toStageDp(density).roundToPx() }.coerceAtLeast(0)
            val padTopPx = with(density) { effectivePad.top.toStageDp(density).roundToPx() }.coerceAtLeast(0)
            val padRightPx = with(density) { effectivePad.right.toStageDp(density).roundToPx() }.coerceAtLeast(0)
            val padBottomPx = with(density) { effectivePad.bottom.toStageDp(density).roundToPx() }.coerceAtLeast(0)
            val innerConstraints = constraints.offset(-(padLeftPx + padRightPx), -(padTopPx + padBottomPx))

            val liveNode = resolvedNodeProvider()
            val liveContainer = if (isRow) liveNode.row else liveNode.column
            val gapPx = with(density) { ((liveContainer?.gap ?: container.gap ?: 0.0)).toStageDp(density).roundToPx() }.coerceAtLeast(0)
            val placeables = ArrayList<Placeable>(measurables.size)
            val positions = ArrayList<Pair<Int, Int>>(measurables.size)
            var fallbackX = 0
            var fallbackY = 0

            for (i in measurables.indices) {
                val entry = entries[i]
                val lookaheadBox = resolveChildLookaheadBox(
                    entry, fromSlideId, toSlideId, mp, fromPad, toPad, effectivePad, lookaheadStore,
                )
                if (lookaheadBox != null) {
                    val pl = measurables[i].measure(Constraints.fixed(lookaheadBox.width, lookaheadBox.height))
                    placeables += pl
                    positions += (lookaheadBox.x to lookaheadBox.y)
                    if (isRow) {
                        fallbackX = maxOf(fallbackX, lookaheadBox.x + pl.width + gapPx)
                    } else {
                        fallbackY = maxOf(fallbackY, lookaheadBox.y + pl.height + gapPx)
                    }
                } else {
                    val node = evalCaches[i]?.evaluate?.invoke()?.resolvedNode ?: entry.settledLayoutNode
                    val f = node.frame
                    val wPx = f?.w?.roundToInt()?.coerceAtLeast(0)
                    val hPx = node.layoutFrameHeight?.roundToInt()?.coerceAtLeast(0)
                    // A text box lays out as in a stack: unbounded in width without a width, and in height.
                    val fallbackConstraints = Constraints(
                        minWidth = wPx ?: 0,
                        maxWidth = wPx ?: if (node.isWidthlessTextBox) Constraints.Infinity else innerConstraints.maxWidth,
                        minHeight = hPx ?: 0,
                        maxHeight = hPx ?: if (node.text?.isTextBox == true) Constraints.Infinity else innerConstraints.maxHeight,
                    )
                    val pl = measurables[i].measure(fallbackConstraints)
                    placeables += pl
                    positions += (fallbackX to fallbackY)
                    if (isRow) {
                        fallbackX += pl.width + gapPx
                    } else {
                        fallbackY += pl.height + gapPx
                    }
                }
            }

            val outW = if (constraints.hasBoundedWidth) constraints.maxWidth else {
                val maxRight = placeables.indices.maxOfOrNull { positions[it].first + placeables[it].width } ?: 0
                (maxRight + padLeftPx + padRightPx).coerceIn(constraints.minWidth, constraints.maxWidth)
            }
            val outH = if (constraints.hasBoundedHeight) constraints.maxHeight else {
                val maxBottom = placeables.indices.maxOfOrNull { positions[it].second + placeables[it].height } ?: 0
                (maxBottom + padTopPx + padBottomPx).coerceIn(constraints.minHeight, constraints.maxHeight)
            }
            layout(outW, outH) {
                for (i in placeables.indices) {
                    val (px, py) = positions[i]
                    placeables[i].place(px + padLeftPx, py + padTopPx)
                }
            }
        }
    }
}

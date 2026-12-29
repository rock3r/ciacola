package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.CrossSlideOwner
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurveEvaluator
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DocumentTransformResult
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MatchedPair
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.effects.LocalStageAnchorRegistry
import dev.sebastiano.ciacola.effects.StageAnchorRegistry
import dev.sebastiano.ciacola.effects.v2.LayerState
import dev.sebastiano.ciacola.theme.DeckTheme
import dev.sebastiano.ciacola.theme.SlidePalette

private sealed interface RootOverlayEntry {
    data class Matched(val pair: MatchedPair) : RootOverlayEntry

    /**
     * [hiddenIds] are drawn by another copy of the same node. [abovePairId] is set on the copy that holds
     * what the node draws over that travelling pair (see [leavingGroupParts]).
     */
    data class Exiting(
        val rawNode: NodeSpec,
        val node: NodeSpec,
        val hiddenIds: Set<String> = emptySet(),
        val abovePairId: String? = null,
    ) : RootOverlayEntry

    /** [hiddenIds] and [abovePairId] are as in [Exiting] (see [arrivingGroupParts]). */
    data class Entering(
        val rawNode: NodeSpec,
        val node: NodeSpec,
        val hiddenIds: Set<String> = emptySet(),
        val abovePairId: String? = null,
    ) : RootOverlayEntry
}

/** Where this entry paints at [beat] of the [source] slide, or `null` when the document does not tell. */
private fun RootOverlayEntry.sourcePaintBox(source: SlideSpec, beat: Int): Rect? = when (this) {
    is RootOverlayEntry.Matched -> paintStageBounds(pair.fromNode, pair.fromAffine).takeIf { pair.isDocumentDetermined }
    is RootOverlayEntry.Exiting ->
        (CrossSlideGeometry.computeDocumentTransform(source, node.id, beat) as? DocumentTransformResult.Determined)
            ?.let { paintStageBounds(node, it.affine) }
    is RootOverlayEntry.Entering -> null
}

/**
 * These entries with each leaving group in parts: what the group draws over an element that travels out of
 * it goes right above that element (see [leavingGroupParts]). A group above the element stays whole.
 */
private fun List<RootOverlayEntry>.withLeavingGroupParts(travellingIds: Set<String>, source: SlideSpec, lastBeat: Int): List<RootOverlayEntry> {
    val partByPairId = HashMap<String, RootOverlayEntry.Exiting>()
    val firstParts = mapIndexed { index, entry ->
        if (entry !is RootOverlayEntry.Exiting) return@mapIndexed entry
        val pairsAbove = drop(index + 1).filterIsInstance<RootOverlayEntry.Matched>().map { it.pair }
            .filter { entry.node.holdsAny(setOf(it.fromNodeId)) }
        if (pairsAbove.isEmpty()) return@mapIndexed entry
        val (first, above) = leavingGroupParts(entry.node, pairsAbove, travellingIds, source, lastBeat)
        above.forEachIndexed { i, part ->
            val pairId = pairsAbove[i].nodeId
            if (part != null) partByPairId[pairId] = RootOverlayEntry.Exiting(entry.rawNode, part.node, part.hiddenIds, pairId)
        }
        entry.copy(hiddenIds = first.hiddenIds)
    }
    return firstParts.flatMap { entry ->
        listOfNotNull(entry, (entry as? RootOverlayEntry.Matched)?.let { partByPairId[it.pair.nodeId] })
    }
}

private class RootOverlaySkeleton(
    val entries: List<RootOverlayEntry>,
    val collidingUnmatchedIds: Set<String>,
    val exitingBaseOpacityById: Map<String, Float>,
    val enteringBaseOpacityById: Map<String, Float>,
    /** Blend of the two copies of each colliding id; absent ids use [CollidingCrossfade.Dissolve]. */
    val collidingModeById: Map<String, CollidingCrossfade> = emptyMap(),
)

internal fun containsUnsizedZeroSpecimen(
    node: NodeSpec,
    slideId: String,
    slotPool: MovableSpecimenSlotPool?,
): Boolean {
    if (node.kind == NodeKind.Specimen) {
        val explicitZero = node.frame?.w == 0.0 || node.frame?.h == 0.0
        return !explicitZero && slotPool?.lastKnownSize(slideId, node.id) == null
    }
    return node.children.any { containsUnsizedZeroSpecimen(it, slideId, slotPool) }
}

/**
 * Renders the anchor-interleaved Root Transition Overlay (`doc-transition-overlay`) during
 * cross-slide `magicMove` transitions, keeping unmatched exiting/entering root nodes in exact
 * anchor Z-order with matched travelling nodes and nested matched pairs.
 */
@Composable
internal fun DocumentMagicMoveOverlayLayer(
    doc: DeckDocument,
    nonSkipped: List<SlideSpec>,
    fromSlide: SlideSpec,
    toSlide: SlideSpec,
    transitionSpec: TransitionSpec,
    plan: SegmentPlan,
    matchedPairs: List<MatchedPair>,
    structuralClock: DeckClock,
    clockProvider: () -> DeckClock,
    session: RenderSession,
    config: DocumentRenderConfig,
    theme: DeckTheme,
    activeThemeSpec: DeckThemeSpec?,
    fontResolverHandle: Any?,
    reducedMotion: Boolean,
    stageSize: Size,
    renderCache: DocumentRenderCache,
    lookaheadStore: CrossSlideLookaheadGeometryStore?,
    overlayAnchorRegistry: StageAnchorRegistry?,
) {
    val colorResolverA = remember(activeThemeSpec, theme, fromSlide.palette, doc.palettes, fontResolverHandle) {
        DocumentColorResolver(
            themeSpec = activeThemeSpec,
            baseTheme = theme,
            slidePaletteSpec = fromSlide.palette?.let { doc.palettes[it] },
            fontResolverHandle = fontResolverHandle,
        )
    }
    val slidePaletteA = remember(fromSlide.palette, doc.palettes, colorResolverA) {
        resolveSlidePalette(fromSlide, doc, colorResolverA)
    }
    val solidBgA = remember(fromSlide.background, colorResolverA) {
        resolveEffectiveSolidBackground(fromSlide, colorResolverA)
    }
    val colorResolverB = remember(activeThemeSpec, theme, toSlide.palette, doc.palettes, colorResolverA, fontResolverHandle) {
        val paletteB = toSlide.palette?.let { doc.palettes[it] }
        DocumentColorResolver(
            themeSpec = activeThemeSpec,
            baseTheme = theme,
            slidePaletteSpec = paletteB,
            fontResolverHandle = fontResolverHandle,
        )
    }
    val coloredPairs = remember(matchedPairs, colorResolverA, colorResolverB) {
        matchedPairs.withOutgoingPalette(outgoing = colorResolverA, incoming = colorResolverB)
    }
    val slidePaletteB = remember(toSlide.palette, doc.palettes, colorResolverB) {
        resolveSlidePalette(toSlide, doc, colorResolverB)
    }
    val solidBgB = remember(toSlide.background, colorResolverB) {
        resolveEffectiveSolidBackground(toSlide, colorResolverB)
    }
    val fromLastBeat = fromSlide.beats.lastIndex.coerceAtLeast(0)
    val toSlideTransition = remember(toSlide, activeThemeSpec) {
        effectiveSlideTransition(toSlide, activeThemeSpec)
    }
    val overlaySceneIdxA = nonSkipped.indexOfFirst { it.id == fromSlide.id }.coerceAtLeast(0)
    val overlaySceneIdxB = nonSkipped.indexOfFirst { it.id == toSlide.id }.coerceAtLeast(0)

    val pairsById = remember(coloredPairs) { coloredPairs.associateBy { it.nodeId } }
    val matchedPairIds = pairsById.keys
    val toIdByFromId = remember(matchedPairs) { matchedPairs.associate { it.fromNodeId to it.nodeId } }
    val childFromIds = remember(matchedPairs) { buildMap { for (pair in matchedPairs) putAll(pair.childFromIds) } }
    val renamedPairIds = remember(toIdByFromId, childFromIds) {
        (toIdByFromId + childFromIds.entries.associate { (to, from) -> from to to }).filter { (from, to) -> from != to }
    }

    val restDirections = remember(fromSlide, toSlide, toIdByFromId, childFromIds, lookaheadStore) {
        val travelling = toIdByFromId + childFromIds.entries.associate { (to, from) -> from to to }
        lookaheadStore?.let { MagicMoveRestDirections(fromSlide, toSlide, travelling, it) }
    }

    fun buildOverlayCtx(
        targetSlide: SlideSpec,
        sceneIdx: Int,
        beatIdx: Int,
        palette: SlidePalette?,
        solidBg: Color?,
        resolver: DocumentColorResolver,
        incoming: TransitionSpec?,
    ) = DocumentNodeRenderContext(
        document = doc,
        slide = targetSlide,
        sceneIndex = sceneIdx,
        beatIndex = beatIdx,
        structuralClock = structuralClock,
        clockProvider = clockProvider,
        segmentPlan = plan,
        frameTransition = null,
        session = session,
        config = config,
        theme = theme,
        slidePalette = palette,
        effectiveSolidBg = solidBg,
        colorResolver = resolver,
        fontResolverHandle = fontResolverHandle,
        reducedMotion = reducedMotion,
        stageSize = stageSize,
        isAnimatedMount = true,
        suppressedNodeIds = if (targetSlide.id == fromSlide.id) toIdByFromId.keys else matchedPairIds,
        outgoingSuppressedNodeIds = toIdByFromId.keys,
        movableSpecimenSlotKeys = renderCache.movableSpecimenSlotKeys,
        incomingTransition = incoming,
        resolveNodeAtBeat = { rawNode, beat ->
            renderCache.resolveNodeAtBeat(targetSlide.id, rawNode, beat)
        },
        resolveNodeAfterBuild = { rawNode, bIdx ->
            renderCache.resolveNodeAfterBuild(targetSlide.id, rawNode, bIdx)
        },
        lookaheadStore = lookaheadStore,
        // Outgoing connectors find a source node paired under another id by its travelling id.
        connectorEndpointRemap = if (targetSlide.id == fromSlide.id) renamedPairIds else emptyMap(),
        outgoingConnectorEndpointRemap = renamedPairIds,
        travellingChildFromIds = childFromIds,
        magicMoveRestDirections = restDirections,
    )

    val overlayCtxA = remember(
        doc, fromSlide, overlaySceneIdxA, fromLastBeat, slidePaletteA, solidBgA, colorResolverA,
        structuralClock, clockProvider, plan, session, config, theme, fontResolverHandle, reducedMotion,
        stageSize, toIdByFromId, renderCache, lookaheadStore, renamedPairIds, childFromIds, restDirections,
    ) {
        buildOverlayCtx(
            targetSlide = fromSlide,
            sceneIdx = overlaySceneIdxA,
            beatIdx = fromLastBeat,
            palette = slidePaletteA,
            solidBg = solidBgA,
            resolver = colorResolverA,
            incoming = renderCache.incomingTransitionForSlide(fromSlide.id),
        )
    }
    val overlayCtxB = remember(
        doc, toSlide, overlaySceneIdxB, slidePaletteB, solidBgB, colorResolverB,
        structuralClock, clockProvider, plan, session, config, theme, fontResolverHandle, reducedMotion,
        stageSize, matchedPairIds, toIdByFromId, renderCache, lookaheadStore, transitionSpec, renamedPairIds, childFromIds, restDirections,
    ) {
        buildOverlayCtx(
            targetSlide = toSlide,
            sceneIdx = overlaySceneIdxB,
            beatIdx = 0,
            palette = slidePaletteB,
            solidBg = solidBgB,
            resolver = colorResolverB,
            incoming = transitionSpec,
        )
    }

    val currentOwner by remember(fromSlide.id, toSlide.id, clockProvider) {
        derivedStateOf {
            CrossSlideGeometry.owner(
                fromSlideId = fromSlide.id,
                toSlideId = toSlide.id,
                clock = clockProvider(),
            )
        }
    }

    val trackIndex = remember(plan, transitionSpec) {
        val exitTracks = HashMap<String, TrackPlan>()
        val enterTracks = HashMap<String, TrackPlan>()
        val moveTracks = HashMap<String, TrackPlan>()
        for (track in plan.tracks) {
            when (track.kind) {
                TrackKind.TransitionExit -> exitTracks[track.nodeId] = track
                TrackKind.TransitionEnter -> enterTracks[track.nodeId] = track
                TrackKind.TransitionMove -> moveTracks.putIfAbsent(track.nodeId, track)
                else -> Unit
            }
        }
        Triple(exitTracks, enterTracks, moveTracks)
    }
    val exitTracksById = trackIndex.first
    val enterTracksById = trackIndex.second
    val moveTracksById = trackIndex.third
    val unmatchedCutInMs = remember(plan, transitionSpec) {
        SegmentPlanner.unmatchedCutInMs(plan.tracks, transitionSpec)
    }
    val resolveFromAfterBuild: (NodeSpec, Int) -> NodeSpec = remember(fromSlide.id, renderCache) {
        { raw, idx -> renderCache.resolveNodeAfterBuild(fromSlide.id, raw, idx) }
    }
    val resolveToAfterBuild: (NodeSpec, Int) -> NodeSpec = remember(toSlide.id, renderCache) {
        { raw, idx -> renderCache.resolveNodeAfterBuild(toSlide.id, raw, idx) }
    }
    val density = LocalDensity.current.density
    val unmatchedEffectsCache = remember(
        transitionSpec, plan, reducedMotion, fromSlide, toSlide, colorResolverB, stageSize, density, lookaheadStore,
    ) {
        UnmatchedEffectsEvalCache(
            transitionSpec = transitionSpec,
            plan = plan,
            reducedMotion = reducedMotion,
            fromSlide = fromSlide,
            toSlide = toSlide,
            colorResolver = colorResolverB,
            stageSize = stageSize,
            density = density,
            lookaheadStore = lookaheadStore,
        )
    }

    CompositionLocalProvider(
        LocalStageAnchorRegistry provides (LocalStageAnchorRegistry.current ?: overlayAnchorRegistry),
        LocalLeavingLoop provides rememberHeldLoopProvider(fromSlide, structuralClock.segment, session, renderCache, reducedMotion),
    ) {
        // Unbounded top-left root overlay layout so oversized nodes (w > stageW or h > stageH)
        // never undergo Compose Placeable constraint-coercion centering (`apparentToRealOffset`).
        Layout(
            modifier = Modifier.fillMaxSize().testTag("doc-transition-overlay"),
            content = {
                if (currentOwner == CrossSlideOwner.Overlay) {
                    val overlayCurve = transitionSpec.curve ?: Curve.EaseInOut

                    val skeleton = remember(fromSlide, toSlide, coloredPairs, renderCache, solidBgA, solidBgB, transitionSpec) {
                        val presentFrom = fromSlide.nodes
                            .filter { it.kind == NodeKind.Loupe || JsonMergePatch.isNodePresentAtBeat(it, fromLastBeat) }
                            .map { it to renderCache.resolveNodeAtBeat(fromSlide.id, it, fromLastBeat) }
                        val presentTo = toSlide.nodes
                            .filter { it.kind == NodeKind.Loupe || JsonMergePatch.isNodePresentAtStart(it) }
                            .map { it to renderCache.resolveNodeAtBeat(toSlide.id, it, 0) }
                        val toRootIds = presentTo.mapTo(HashSet(presentTo.size)) { it.second.id }

                        fun containsNodeId(node: NodeSpec, targetId: String): Boolean {
                            if (node.id == targetId) return true
                            return node.children.any { containsNodeId(it, targetId) }
                        }

                        val nestedPairsByToRootId = HashMap<String, MutableList<MatchedPair>>()
                        val unanchoredPairs = ArrayList<MatchedPair>()
                        for (pair in coloredPairs) {
                            if (pair.nodeId !in toRootIds) {
                                val hostRoot = presentTo.firstOrNull { containsNodeId(it.second, pair.nodeId) }?.second
                                if (hostRoot != null) {
                                    nestedPairsByToRootId.getOrPut(hostRoot.id) { ArrayList() }.add(pair)
                                } else {
                                    unanchoredPairs += pair
                                }
                            }
                        }

                        val entries = ArrayList<RootOverlayEntry>(presentFrom.size + presentTo.size + matchedPairs.size)
                        interleaveByAnchor(
                            presentFrom = presentFrom,
                            presentTo = presentTo,
                            matchedIds = matchedPairIds,
                            toIdOfFrom = { toIdByFromId[it] },
                            matchedInsideFrom = { (_, fromNode) ->
                                coloredPairs.filter { containsNodeId(fromNode, it.fromNodeId) }.map { it.nodeId }
                            },
                            matchedInsideTo = { (_, toNode) -> nestedPairsByToRootId[toNode.id].orEmpty().map { it.nodeId } },
                            idOfFrom = { it.second.id },
                            idOfTo = { it.second.id },
                            emitMatched = { (_, toNode) ->
                                pairsById[toNode.id]?.let { entries += RootOverlayEntry.Matched(it) }
                            },
                            emitUnmatchedExiting = { (rawFrom, fromNode) ->
                                entries += RootOverlayEntry.Exiting(rawFrom, fromNode)
                            },
                            emitUnmatchedEntering = { (rawTo, toNode) ->
                                val nestedPairs = nestedPairsByToRootId[toNode.id].orEmpty()
                                val (first, above) = arrivingGroupParts(toNode, nestedPairs, toSlide)
                                entries += RootOverlayEntry.Entering(rawTo, first.node, first.hiddenIds)
                                nestedPairs.forEachIndexed { index, nestedPair ->
                                    entries += RootOverlayEntry.Matched(nestedPair)
                                    above[index]?.let { entries += RootOverlayEntry.Entering(rawTo, it.node, it.hiddenIds, nestedPair.nodeId) }
                                }
                            },
                        )
                        for (pair in unanchoredPairs) {
                            entries += RootOverlayEntry.Matched(pair)
                        }
                        // Named unmatched effects (zoom, moveIn, ...) can carry a node outside its frame.
                        // Fading outgoing nodes draw below the incoming nodes they overlap.
                        val layered = lowerExitsBelowOverlappingEntrances(
                            // A leaving container draws below its own children that travel.
                            entries = lowerExitsBelowOwnMatches(
                                entries = entries,
                                roleOf = ::overlayRoleOf,
                                holds = { exit, match ->
                                    exit is RootOverlayEntry.Exiting && match is RootOverlayEntry.Matched &&
                                        containsNodeId(exit.node, match.pair.fromNodeId)
                                },
                                covers = { exit, other ->
                                    // An unknown box counts as covered.
                                    overlayBoundsOverlap(exit.sourcePaintBox(fromSlide, fromLastBeat), other.sourcePaintBox(fromSlide, fromLastBeat))
                                },
                            ).withLeavingGroupParts(toIdByFromId.keys, fromSlide, fromLastBeat),
                            roleOf = ::overlayRoleOf,
                            boundsOf = {
                                when (it) {
                                    is RootOverlayEntry.Matched -> it.pair.fromStageBounds()
                                    is RootOverlayEntry.Exiting -> overlayUnmatchedStageBounds(it.node, MagicMoveUnmatchedEffects.effectFor(transitionSpec, it.node, exiting = true))
                                    is RootOverlayEntry.Entering -> overlayUnmatchedStageBounds(it.node, MagicMoveUnmatchedEffects.effectFor(transitionSpec, it.node, exiting = false))
                                }
                            },
                        )
                        entries.clear()
                        entries.addAll(layered)

                        val exitingOpacityById = HashMap<String, Float>()
                        val enteringOpacityById = HashMap<String, Float>()
                        for (e in entries) {
                            when (e) {
                                is RootOverlayEntry.Exiting -> exitingOpacityById[e.node.id] = e.node.opacity.toFloat()
                                is RootOverlayEntry.Entering -> enteringOpacityById[e.node.id] = e.node.opacity.toFloat()
                                is RootOverlayEntry.Matched -> Unit
                            }
                        }
                        val colliding = HashSet<String>()
                        for (id in exitingOpacityById.keys) {
                            if (id in enteringOpacityById) colliding += id
                        }
                        val collidingModes = HashMap<String, CollidingCrossfade>()
                        for (id in colliding) {
                            val exitIdx = entries.indexOfFirst { it is RootOverlayEntry.Exiting && it.node.id == id }
                            val enterIdx = entries.indexOfFirst { it is RootOverlayEntry.Entering && it.node.id == id }
                            val exitNode = (entries[exitIdx] as RootOverlayEntry.Exiting).node
                            val enterEntry = entries[enterIdx] as RootOverlayEntry.Entering
                            val nodeBounds = overlayUnmatchedStageBounds(
                                exitNode,
                                MagicMoveUnmatchedEffects.effectFor(transitionSpec, exitNode, exiting = true)
                                    ?: MagicMoveUnmatchedEffects.effectFor(transitionSpec, enterEntry.node, exiting = false),
                            )
                            collidingModes[id] = collidingCrossfadeMode(
                                exitNode = exitNode,
                                enterNode = enterEntry.node,
                                rawExit = (entries[exitIdx] as RootOverlayEntry.Exiting).rawNode,
                                rawEnter = enterEntry.rawNode,
                                exitBeatCount = fromSlide.beats.size,
                                enterBeatCount = toSlide.beats.size,
                                sameStacking = unchangedKeepsStacking(entries, exitIdx, enterIdx, ::overlayRoleOf) {
                                    when (it) {
                                        // A moving node counts with the whole area it sweeps.
                                        is RootOverlayEntry.Matched -> overlayBoundsOverlap(nodeBounds, it.pair.sweptStageBounds())
                                        is RootOverlayEntry.Exiting -> overlayBoundsOverlap(nodeBounds, overlayUnmatchedStageBounds(it.node, MagicMoveUnmatchedEffects.effectFor(transitionSpec, it.node, exiting = true)))
                                        is RootOverlayEntry.Entering -> overlayBoundsOverlap(nodeBounds, overlayUnmatchedStageBounds(it.node, MagicMoveUnmatchedEffects.effectFor(transitionSpec, it.node, exiting = false)))
                                    }
                                },
                                // Cut transitions keep each copy on its own cut track.
                                fadeUnmatched = transitionSpec.fadeUnmatched,
                                // Both copies share the theme; the palette and background can differ per slide.
                                sameColorContext = fromSlide.palette == toSlide.palette && solidBgA == solidBgB,
                            )
                        }
                        RootOverlaySkeleton(
                            entries = entries,
                            collidingUnmatchedIds = colliding,
                            exitingBaseOpacityById = exitingOpacityById,
                            enteringBaseOpacityById = enteringOpacityById,
                            collidingModeById = collidingModes,
                        )
                    }

                    for (entry in skeleton.entries) {
                        when (entry) {
                            is RootOverlayEntry.Matched -> key("overlay:${entry.pair.nodeId}") {
                                val moveTrack = moveTracksById[entry.pair.nodeId]
                                val evalHolder = remember(
                                    entry.pair, moveTrack, transitionSpec, colorResolverB, toSlideTransition,
                                    fromLastBeat, resolveFromAfterBuild, resolveToAfterBuild, unmatchedCutInMs, clockProvider, activeThemeSpec,
                                ) {
                                    object {
                                        var lastClock: DeckClock? = null
                                        var lastEval: EvaluatedTravellingNode? = null
                                        fun evaluateAt(clk: DeckClock) = DocumentMotionEvaluator.evaluateTravellingNode(
                                            pair = entry.pair,
                                            moveTrack = moveTrack,
                                            clock = clk,
                                            transitionSpec = transitionSpec,
                                            colorResolver = colorResolverB,
                                            toSlideTransition = toSlideTransition,
                                            fromSlideLastBeat = fromLastBeat,
                                            resolveFromNodeAfterBuild = resolveFromAfterBuild,
                                            resolveToNodeAfterBuild = resolveToAfterBuild,
                                            unmatchedCutInMs = unmatchedCutInMs,
                                            themeMotion = activeThemeSpec?.motion,
                                        )
                                        val readNear: (Float) -> EvaluatedTravellingNode = { evaluateAt(clockProvider().near(it)) }
                                        val read: () -> EvaluatedTravellingNode = {
                                            val clk = clockProvider()
                                            val prev = lastEval
                                            if (prev != null && lastClock == clk) {
                                                prev
                                            } else {
                                                evaluateAt(clk).also {
                                                    lastClock = clk
                                                    lastEval = it
                                                }
                                            }
                                        }
                                    }
                                }
                                DocumentTravellingOverlayNode(
                                    pair = entry.pair,
                                    evalProvider = evalHolder.read,
                                    evalNear = evalHolder.readNear,
                                    fromSlide = fromSlide,
                                    transitionSpec = transitionSpec,
                                    toSlideTransition = toSlideTransition,
                                    moveTrack = moveTrack,
                                    ctx = overlayCtxB,
                                )
                            }
                            is RootOverlayEntry.Exiting -> key("overlay-exit:${entry.node.id}", entry.abovePairId) {
                                val nodeId = entry.node.id
                                val exitTrack = exitTracksById[nodeId]
                                val enterTrack = enterTracksById[nodeId]
                                val isColliding = nodeId in skeleton.collidingUnmatchedIds
                                val collidingMode = skeleton.collidingModeById[nodeId] ?: CollidingCrossfade.Dissolve
                                val exitAlphaProvider: () -> Float = remember(
                                    nodeId, exitTrack, enterTrack, overlayCurve, clockProvider, unmatchedEffectsCache, collidingMode,
                                ) {
                                    {
                                        val clk = clockProvider()
                                        val effects = unmatchedEffectsCache.evaluate(clk.t)
                                        val exitLayer = effects.exits[nodeId]
                                        if (exitLayer != null) {
                                            exitLayer.alpha
                                        } else {
                                            val defaultP = CurveEvaluator.evaluateFraction(overlayCurve, clk.progress()).coerceIn(0f, 1f)
                                            val trackAlpha = if (exitTrack != null) {
                                                1f - exitTrack.progressAt(clk.t).coerceIn(0f, 1f)
                                            } else {
                                                1f - defaultP
                                            }.coerceIn(0f, 1f)
                                            if (collidingMode == CollidingCrossfade.Dissolve || effects.enters[nodeId] != null) {
                                                trackAlpha
                                            } else {
                                                val enterFade = (enterTrack?.progressAt(clk.t) ?: defaultP).coerceIn(0f, 1f)
                                                collidingLayerAlphas(collidingMode, trackAlpha, enterFade).first
                                            }
                                        }
                                    }
                                }
                                val hooksEnabled = if (isColliding) {
                                    val enterBaseOpacity = skeleton.enteringBaseOpacityById[nodeId] ?: 1f
                                    remember(
                                        nodeId, exitTrack, enterTrack, overlayCurve,
                                        clockProvider, unmatchedEffectsCache,
                                        entry.node.opacity, enterBaseOpacity, collidingMode,
                                    ) {
                                        derivedStateOf {
                                            val clk = clockProvider()
                                            val defaultP = CurveEvaluator.evaluateFraction(overlayCurve, clk.progress()).coerceIn(0f, 1f)
                                            val exitFade = (exitTrack?.let { 1f - it.progressAt(clk.t) } ?: (1f - defaultP)).coerceIn(0f, 1f)
                                            val enterFade = (enterTrack?.progressAt(clk.t) ?: defaultP).coerceIn(0f, 1f)
                                            unmatchedEffectsCache.evaluate(clk.t).collidingHookOwners(
                                                id = nodeId,
                                                exitFadeAlpha = exitFade,
                                                enterFadeAlpha = enterFade,
                                                exitOpacity = entry.node.opacity.toFloat(),
                                                enterOpacity = enterBaseOpacity,
                                                mode = collidingMode,
                                            ).first
                                        }
                                    }.value
                                } else {
                                    true
                                }
                                val effectLayerProvider: () -> LayerState? = remember(
                                    nodeId, clockProvider, unmatchedEffectsCache,
                                ) {
                                    { unmatchedEffectsCache.evaluate(clockProvider().t).exits[nodeId]?.copy(alpha = 1f) }
                                }
                                DocumentStaticRootOverlayNode(
                                    node = entry.node,
                                    rawNode = entry.rawNode,
                                    slide = fromSlide,
                                    restingBeat = fromLastBeat,
                                    isFromSide = true,
                                    trackAlphaProvider = exitAlphaProvider,
                                    transitionSpec = transitionSpec,
                                    toSlideTransition = toSlideTransition,
                                    ctx = remember(overlayCtxA, entry.hiddenIds) {
                                        if (entry.hiddenIds.isEmpty()) overlayCtxA else overlayCtxA.copy(suppressedNodeIds = overlayCtxA.suppressedNodeIds + entry.hiddenIds)
                                    },
                                    hooksEnabled = hooksEnabled,
                                    abovePairId = entry.abovePairId,
                                    effectLayerProvider = effectLayerProvider,
                                )
                            }
                            is RootOverlayEntry.Entering -> key("overlay-enter:${entry.node.id}", entry.abovePairId) {
                                val nodeId = entry.node.id
                                val exitTrack = exitTracksById[nodeId]
                                val enterTrack = enterTracksById[nodeId]
                                val isColliding = nodeId in skeleton.collidingUnmatchedIds
                                val collidingMode = skeleton.collidingModeById[nodeId] ?: CollidingCrossfade.Dissolve
                                val enterAlphaProvider: () -> Float = remember(
                                    nodeId, enterTrack, overlayCurve, clockProvider, unmatchedEffectsCache, collidingMode,
                                ) {
                                    {
                                        val clk = clockProvider()
                                        val effects = unmatchedEffectsCache.evaluate(clk.t)
                                        val enterLayer = effects.enters[nodeId]
                                        if (enterLayer != null) {
                                            enterLayer.alpha
                                        } else {
                                            val trackAlpha = if (enterTrack != null) {
                                                enterTrack.progressAt(clk.t).coerceIn(0f, 1f)
                                            } else {
                                                CurveEvaluator.evaluateFraction(overlayCurve, clk.progress()).coerceIn(0f, 1f)
                                            }.coerceIn(0f, 1f)
                                            if (collidingMode == CollidingCrossfade.Dissolve || effects.exits[nodeId] != null) {
                                                trackAlpha
                                            } else {
                                                collidingLayerAlphas(collidingMode, 1f - trackAlpha, trackAlpha).second
                                            }
                                        }
                                    }
                                }
                                val hooksEnabled = if (isColliding) {
                                    val exitBaseOpacity = skeleton.exitingBaseOpacityById[nodeId] ?: 1f
                                    remember(
                                        nodeId, exitTrack, enterTrack, overlayCurve,
                                        clockProvider, unmatchedEffectsCache,
                                        exitBaseOpacity, entry.node.opacity, collidingMode,
                                    ) {
                                        derivedStateOf {
                                            val clk = clockProvider()
                                            val defaultP = CurveEvaluator.evaluateFraction(overlayCurve, clk.progress()).coerceIn(0f, 1f)
                                            val exitFade = (exitTrack?.let { 1f - it.progressAt(clk.t) } ?: (1f - defaultP)).coerceIn(0f, 1f)
                                            val enterFade = (enterTrack?.progressAt(clk.t) ?: defaultP).coerceIn(0f, 1f)
                                            unmatchedEffectsCache.evaluate(clk.t).collidingHookOwners(
                                                id = nodeId,
                                                exitFadeAlpha = exitFade,
                                                enterFadeAlpha = enterFade,
                                                exitOpacity = exitBaseOpacity,
                                                enterOpacity = entry.node.opacity.toFloat(),
                                                mode = collidingMode,
                                            ).second
                                        }
                                    }.value
                                } else {
                                    true
                                }
                                val effectLayerProvider: () -> LayerState? = remember(
                                    nodeId, clockProvider, unmatchedEffectsCache,
                                ) {
                                    { unmatchedEffectsCache.evaluate(clockProvider().t).enters[nodeId]?.copy(alpha = 1f) }
                                }
                                DocumentStaticRootOverlayNode(
                                    node = entry.node,
                                    rawNode = entry.rawNode,
                                    slide = toSlide,
                                    restingBeat = -1,
                                    isFromSide = false,
                                    trackAlphaProvider = enterAlphaProvider,
                                    transitionSpec = transitionSpec,
                                    toSlideTransition = toSlideTransition,
                                    ctx = remember(overlayCtxB, entry.hiddenIds) {
                                        if (entry.hiddenIds.isEmpty()) overlayCtxB else overlayCtxB.copy(suppressedNodeIds = overlayCtxB.suppressedNodeIds + entry.hiddenIds)
                                    },
                                    hooksEnabled = hooksEnabled,
                                    abovePairId = entry.abovePairId,
                                    effectLayerProvider = effectLayerProvider,
                                )
                            }
                        }
                    }
                }
            },
        ) { measurables, constraints ->
            val childConstraints = Constraints(
                minWidth = 0,
                maxWidth = Constraints.Infinity,
                minHeight = 0,
                maxHeight = Constraints.Infinity,
            )
            val placeables = ArrayList<Placeable>(measurables.size)
            for (measurable in measurables) {
                placeables += measurable.measure(childConstraints)
            }
            val outW = if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                placeables.maxOfOrNull { it.width } ?: constraints.minWidth
            }
            val outH = if (constraints.hasBoundedHeight) {
                constraints.maxHeight
            } else {
                placeables.maxOfOrNull { it.height } ?: constraints.minHeight
            }
            layout(outW, outH) {
                for (p in placeables) {
                    p.place(0, 0)
                }
            }
        }
    }
}

/**
 * Merges [presentFrom] and [presentTo] in anchor-interleaved Z-order:
 * - Unmatched exiting items in [presentFrom] before the first matched item stay below everything.
 * - Walking [presentTo] in document order, each unmatched entering item emits in place, and each
 *   matched item emits followed immediately by any unmatched exiting items anchored after it in
 *   [presentFrom].
 *
 * A matched item can also be inside an unmatched one: in a group that leaves, or in one that arrives.
 * An exiting item after such an item in [presentFrom] stays above it too.
 */
internal inline fun <F, T> interleaveByAnchor(
    presentFrom: List<F>,
    presentTo: List<T>,
    matchedIds: Set<String>,
    idOfFrom: (F) -> String,
    idOfTo: (T) -> String,
    emitMatched: (T) -> Unit,
    emitUnmatchedExiting: (F) -> Unit,
    emitUnmatchedEntering: (T) -> Unit,
    /** Destination id of a matched source id (`match` keys can pair different ids), or `null` when unmatched. */
    toIdOfFrom: (String) -> String? = { it.takeIf { id -> id in matchedIds } },
    /** Destination ids of the matched items inside an unmatched source item. */
    matchedInsideFrom: (F) -> List<String> = { emptyList() },
    /** Ids of the matched items inside an unmatched destination item, which [emitUnmatchedEntering] emits with it. */
    matchedInsideTo: (T) -> List<String> = { emptyList() },
) {
    val rootOrder = HashMap<String, Int>()
    val insideOrder = HashMap<String, Int>()
    for ((index, toItem) in presentTo.withIndex()) {
        val id = idOfTo(toItem)
        if (id in matchedIds) {
            rootOrder[id] = index
        } else {
            for (insideId in matchedInsideTo(toItem)) insideOrder[insideId] = index
        }
    }
    // An item that the destination does not place is drawn last.
    val drawnAt = { id: String -> rootOrder[id] ?: insideOrder[id] ?: Int.MAX_VALUE }
    val exitsBeforeFirstMatch = ArrayList<F>()
    val exitsAfterAnchor = LinkedHashMap<String, MutableList<F>>()
    var currentAnchorId: String? = null
    for (fromItem in presentFrom) {
        val anchorId = toIdOfFrom(idOfFrom(fromItem))
        val anchorBefore = currentAnchorId
        if (anchorId != null) {
            // An item that goes into a group must not take what follows below an earlier anchor.
            val staysAbove = anchorBefore != null && anchorId in insideOrder && drawnAt(anchorBefore) > drawnAt(anchorId)
            if (!staysAbove) currentAnchorId = anchorId
        } else {
            if (anchorBefore == null) {
                exitsBeforeFirstMatch += fromItem
            } else {
                exitsAfterAnchor.getOrPut(anchorBefore) { ArrayList() }.add(fromItem)
            }
            // What follows was above this item, so also above the matched items that leave it.
            val lastInside = matchedInsideFrom(fromItem).maxByOrNull(drawnAt)
            if (lastInside != null && (anchorBefore == null || drawnAt(lastInside) > drawnAt(anchorBefore))) currentAnchorId = lastInside
        }
    }

    for (exitItem in exitsBeforeFirstMatch) {
        emitUnmatchedExiting(exitItem)
    }
    val visitedMatched = HashSet<String>(matchedIds.size)
    for (toItem in presentTo) {
        val id = idOfTo(toItem)
        if (id in matchedIds) {
            visitedMatched += id
            emitMatched(toItem)
            val anchoredExits = exitsAfterAnchor[id]
            if (anchoredExits != null) {
                for (exitItem in anchoredExits) {
                    emitUnmatchedExiting(exitItem)
                }
            }
        } else {
            emitUnmatchedEntering(toItem)
            val insideIds = matchedInsideTo(toItem).toSet()
            visitedMatched += insideIds
            // In the order of the source: the group can hold the items in another order.
            for ((anchorId, exits) in exitsAfterAnchor) {
                if (anchorId in insideIds) exits.forEach { emitUnmatchedExiting(it) }
            }
        }
    }
    for ((anchorId, exits) in exitsAfterAnchor) {
        if (anchorId !in visitedMatched) {
            for (exitItem in exits) {
                emitUnmatchedExiting(exitItem)
            }
        }
    }
}

/**
 * Renders an unmatched exiting (`SceneA`) or entering (`SceneB`) root node inside
 * `doc-transition-overlay` at its Lookahead-measured stage position and size, interleaved in
 * anchor Z-order with matched travelling nodes.
 */

internal class UnmatchedEffectsEvalCache(
    private val transitionSpec: TransitionSpec,
    private val plan: SegmentPlan,
    private val reducedMotion: Boolean,
    private val fromSlide: SlideSpec,
    private val toSlide: SlideSpec,
    private val colorResolver: DocumentColorResolver,
    private val stageSize: Size,
    private val density: Float,
    private val lookaheadStore: CrossSlideLookaheadGeometryStore?,
) {
    private var lastT: Float = Float.NaN
    private var lastLookaheadVersion: Long = Long.MIN_VALUE
    private var lastValue: MagicMoveUnmatchedEffects = MagicMoveUnmatchedEffects.None

    fun evaluate(tMs: Float): MagicMoveUnmatchedEffects {
        val lv = lookaheadStore?.version ?: 0L
        if (tMs == lastT && lv == lastLookaheadVersion) return lastValue
        val res = MagicMoveUnmatchedEffects.evaluate(
            transition = transitionSpec,
            plan = plan,
            tMs = tMs,
            nodesById = { id -> fromSlide.nodes.firstOrNull { it.id == id } ?: toSlide.nodes.firstOrNull { it.id == id } },
            stageSize = stageSize,
            density = density,
            reducedMotion = reducedMotion,
            colorResolver = colorResolver,
            measuredSizeOf = { id, exiting ->
                lookaheadStore?.get(if (exiting) fromSlide.id else toSlide.id, id)
                    ?.let { Size(it.widthPx.toFloat(), it.heightPx.toFloat()) }
            },
            // The node as the move shows it: a build of an earlier step can have changed its text size.
            nodeOnSide = { id, exiting ->
                val slide = if (exiting) fromSlide else toSlide
                val beat = if (exiting) slide.beats.lastIndex.coerceAtLeast(0) else 0
                slide.findNodeDeep(id)?.let { JsonMergePatch.resolveNodeAtBeat(it, beat) }
            },
        )
        lastT = tMs
        lastLookaheadVersion = lv
        lastValue = res
        return res
    }
}

private fun overlayRoleOf(entry: RootOverlayEntry): OverlayLayerRole = when (entry) {
    is RootOverlayEntry.Matched -> OverlayLayerRole.Matched
    is RootOverlayEntry.Exiting -> OverlayLayerRole.Exiting
    is RootOverlayEntry.Entering -> OverlayLayerRole.Entering
}

private fun SlideSpec.findNodeDeep(id: String): NodeSpec? {
    fun walk(nodes: List<NodeSpec>): NodeSpec? {
        for (n in nodes) {
            if (n.id == id) return n
            walk(n.children)?.let { return it }
        }
        return null
    }
    return walk(nodes)
}

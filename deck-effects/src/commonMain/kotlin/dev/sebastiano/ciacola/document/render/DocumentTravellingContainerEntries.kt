package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.offset
import dev.sebastiano.ciacola.document.autofitFrameHeight
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.PieceSchedule
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TravellingChildPairing
import dev.sebastiano.ciacola.document.isWidthlessTextBox
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.document.needsTextMorph
import dev.sebastiano.ciacola.document.nestedTextMorphSchedule
import kotlin.math.roundToInt

internal sealed interface TravellingChildEntry {
    val key: String
    val settledLayoutNode: NodeSpec

    data class Matched(
        override val key: String,
        val fromNode: NodeSpec,
        val toNode: NodeSpec,
        val rawFromNode: NodeSpec,
        val rawToNode: NodeSpec,
    ) : TravellingChildEntry {
        override val settledLayoutNode: NodeSpec get() = toNode
    }

    data class UnmatchedExiting(
        override val key: String,
        val fromNode: NodeSpec,
        val rawFromNode: NodeSpec = fromNode,
    ) : TravellingChildEntry {
        override val settledLayoutNode: NodeSpec get() = fromNode
    }

    data class UnmatchedEntering(
        override val key: String,
        val toNode: NodeSpec,
        val rawToNode: NodeSpec = toNode,
    ) : TravellingChildEntry {
        override val settledLayoutNode: NodeSpec get() = toNode
    }
}

internal class TravellingChildEvalCache(
    private var entry: TravellingChildEntry.Matched,
    private var fromLastBeat: Int,
    private var transitionSpec: TransitionSpec,
    private var toSlideTransition: TransitionSpec?,
    private var moveTrack: TrackPlan?,
    private var ctx: DocumentNodeRenderContext,
    private var moveProgressProvider: () -> Float,
) {
    private var lastClock: DeckClock? = null
    private var lastMoveProgress: Float = Float.NaN
    private var lastEval: EvaluatedTravellingDescendant? = null

    fun commit(
        entry: TravellingChildEntry.Matched,
        fromLastBeat: Int,
        transitionSpec: TransitionSpec,
        toSlideTransition: TransitionSpec?,
        moveTrack: TrackPlan?,
        ctx: DocumentNodeRenderContext,
        moveProgressProvider: () -> Float,
    ) {
        val same = this.entry == entry &&
            this.fromLastBeat == fromLastBeat &&
            this.transitionSpec == transitionSpec &&
            this.toSlideTransition == toSlideTransition &&
            this.moveTrack == moveTrack &&
            this.ctx == ctx &&
            this.moveProgressProvider === moveProgressProvider
        if (!same) {
            this.entry = entry
            this.fromLastBeat = fromLastBeat
            this.transitionSpec = transitionSpec
            this.toSlideTransition = toSlideTransition
            this.moveTrack = moveTrack
            this.ctx = ctx
            this.moveProgressProvider = moveProgressProvider
            lastClock = null
            lastMoveProgress = Float.NaN
            lastEval = null
        }
    }

    val evaluate: () -> EvaluatedTravellingDescendant = {
        val clk = ctx.clockProvider()
        val mp = moveProgressProvider()
        val cached = lastEval
        if (cached != null && lastClock == clk && lastMoveProgress == mp) {
            cached
        } else {
            DocumentMotionEvaluator.evaluateTravellingDescendant(
                fromNode = entry.fromNode,
                toNode = entry.toNode,
                moveProgress = mp,
                moveTrack = moveTrack,
                clock = clk,
                transitionSpec = transitionSpec,
                colorResolver = ctx.colorResolver,
                toSlideTransition = toSlideTransition,
                rawFromNode = entry.rawFromNode,
                rawToNode = entry.rawToNode,
                fromSlideLastBeat = fromLastBeat,
                resolveToNodeAfterBuild = ctx.resolveNodeAfterBuild,
            ).also {
                lastClock = clk
                lastMoveProgress = mp
                lastEval = it
            }
        }
    }
}

/**
 * The children of a travelling container in drawing order. [childFromIds] gives the source id of each
 * child that moves, by its destination id: a `match` key can pair different ids.
 */
internal fun buildTravellingChildEntries(
    fromChildren: List<NodeSpec>,
    toChildren: List<NodeSpec>,
    rawFromById: Map<String, NodeSpec>,
    rawToById: Map<String, NodeSpec>,
    fromLastBeat: Int,
    childFromIds: Map<String, String>,
): List<TravellingChildEntry> {
    val presentFrom = TravellingChildPairing.leaving(fromChildren, fromLastBeat)
    val presentTo = TravellingChildPairing.arriving(toChildren)
    val fromById = presentFrom.associateBy { it.id }

    val matchedFromByToId = HashMap<String, NodeSpec>()
    val toIdByFromId = HashMap<String, String>()
    for (tc in presentTo) {
        val fc = childFromIds[tc.id]?.let { fromById[it] } ?: continue
        matchedFromByToId[tc.id] = fc
        toIdByFromId[fc.id] = tc.id
    }

    val entries = ArrayList<TravellingChildEntry>(presentFrom.size + presentTo.size)
    interleaveByAnchor(
        presentFrom = presentFrom,
        presentTo = presentTo,
        matchedIds = matchedFromByToId.keys,
        toIdOfFrom = { toIdByFromId[it] },
        idOfFrom = { it.id },
        idOfTo = { it.id },
        emitMatched = { tc ->
            val fc = matchedFromByToId.getValue(tc.id)
            entries += TravellingChildEntry.Matched(
                key = "matched:${tc.id}",
                fromNode = fc,
                toNode = tc,
                rawFromNode = rawFromById[fc.id] ?: fc,
                rawToNode = rawToById[tc.id] ?: tc,
            )
        },
        emitUnmatchedExiting = { fc ->
            entries += TravellingChildEntry.UnmatchedExiting(
                key = "exit:${fc.id}",
                fromNode = fc,
                rawFromNode = rawFromById[fc.id] ?: fc,
            )
        },
        emitUnmatchedEntering = { tc ->
            entries += TravellingChildEntry.UnmatchedEntering(
                key = "enter:${tc.id}",
                toNode = tc,
                rawToNode = rawToById[tc.id] ?: tc,
            )
        },
    )
    return entries
}

internal data class ResolvedLookaheadChildBox(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
)

internal fun resolveChildLookaheadBox(
    entry: TravellingChildEntry,
    fromSlideId: String,
    toSlideId: String,
    moveProgress: Float,
    fromPad: PaddingSpec,
    toPad: PaddingSpec,
    effectivePad: PaddingSpec,
    lookaheadStore: CrossSlideLookaheadGeometryStore?,
): ResolvedLookaheadChildBox? {
    if (lookaheadStore == null) return null
    return when (entry) {
        is TravellingChildEntry.Matched -> {
            val geoA = lookaheadStore.get(fromSlideId, entry.fromNode.id) ?: return null
            val geoB = lookaheadStore.get(toSlideId, entry.toNode.id) ?: return null
            // Not limited to 0..1: a child bounces on a spring like its container.
            val p = moveProgress
            ResolvedLookaheadChildBox(
                x = (geoA.localX + (geoB.localX - geoA.localX) * p).roundToInt(),
                y = (geoA.localY + (geoB.localY - geoA.localY) * p).roundToInt(),
                width = (geoA.widthPx + (geoB.widthPx - geoA.widthPx) * p).roundToInt().coerceAtLeast(0),
                height = (geoA.heightPx + (geoB.heightPx - geoA.heightPx) * p).roundToInt().coerceAtLeast(0),
            )
        }
        is TravellingChildEntry.UnmatchedExiting -> {
            val geoA = lookaheadStore.get(fromSlideId, entry.fromNode.id) ?: return null
            ResolvedLookaheadChildBox(
                x = (geoA.localX + fromPad.left - effectivePad.left).roundToInt(),
                y = (geoA.localY + fromPad.top - effectivePad.top).roundToInt(),
                width = geoA.widthPx.coerceAtLeast(0),
                height = geoA.heightPx.coerceAtLeast(0),
            )
        }
        is TravellingChildEntry.UnmatchedEntering -> {
            val geoB = lookaheadStore.get(toSlideId, entry.toNode.id) ?: return null
            ResolvedLookaheadChildBox(
                x = (geoB.localX + toPad.left - effectivePad.left).roundToInt(),
                y = (geoB.localY + toPad.top - effectivePad.top).roundToInt(),
                width = geoB.widthPx.coerceAtLeast(0),
                height = geoB.heightPx.coerceAtLeast(0),
            )
        }
    }
}


/**
 * Draws the `repeat` copies of a travelling container's child, as the overlay does for a root node:
 * a matched child's copies blend between both slides with the move, and an unmatched child keeps the
 * copies of its own slide while it fades. A child that leaves with a loop draws its copies itself.
 */
private fun Modifier.travellingChildRepeat(
    entry: TravellingChildEntry,
    ctx: DocumentNodeRenderContext,
    playsLoop: Boolean,
    moveProgress: () -> Float,
): Modifier {
    val node = entry.settledLayoutNode
    if (node.kind == NodeKind.Loupe) return this
    if (entry is TravellingChildEntry.Matched) {
        val from = entry.fromNode.repeat
        val to = entry.toNode.repeat
        return if (from == null && to == null) this else documentRepeatTransition(from, to, ctx.colorResolver, moveProgress)
    }
    // A child that travels by itself leaves only an empty box here.
    val travelling = if (entry is TravellingChildEntry.UnmatchedExiting) ctx.outgoingSuppressedNodeIds else ctx.suppressedNodeIds
    return if (node.repeat == null || playsLoop || node.id in travelling) this else documentRepeat(node.repeat, ctx.colorResolver) { null }
}

@Composable
internal fun RenderTravellingChildEntry(
    entry: TravellingChildEntry,
    evalProvider: (() -> EvaluatedTravellingDescendant)?,
    fromSlide: SlideSpec,
    moveProgressProvider: () -> Float,
    exitAlphaProvider: () -> Float,
    enterAlphaProvider: () -> Float,
    transitionSpec: TransitionSpec,
    toSlideTransition: TransitionSpec?,
    moveTrack: TrackPlan?,
    ctx: DocumentNodeRenderContext,
    maxWidthPx: Int,
    modifier: Modifier,
    /** What the child's layer adds to its whole-pixel place (see [travellingPlaceFraction]). */
    placeFraction: () -> Offset,
) {
    val settledNode = entry.settledLayoutNode
    LocalNodeRecompositionObserver.current?.invoke("overlay-child:${settledNode.id}")
    val density = LocalDensity.current
    val fromLastBeat = fromSlide.beats.lastIndex.coerceAtLeast(0)

    val effectiveAlphaProvider: () -> Float = when (entry) {
        is TravellingChildEntry.Matched -> remember(evalProvider) {
            { evalProvider!!.invoke().resolvedNode.opacity.toFloat().coerceIn(0f, 1f) }
        }
        is TravellingChildEntry.UnmatchedExiting -> remember(settledNode, exitAlphaProvider) {
            { (settledNode.opacity.toFloat() * exitAlphaProvider()).coerceIn(0f, 1f) }
        }
        is TravellingChildEntry.UnmatchedEntering -> remember(settledNode, enterAlphaProvider) {
            { (settledNode.opacity.toFloat() * enterAlphaProvider()).coerceIn(0f, 1f) }
        }
    }

    val childHooksMod = rememberStageNodeHooksModifier(
        nodeId = settledNode.id,
        node = settledNode,
        sceneIndex = ctx.sceneIndex,
        beatIndex = ctx.beatIndex,
        effectiveAlphaProvider = effectiveAlphaProvider,
        enabled = entry is TravellingChildEntry.Matched,
        nodeProvider = if (entry is TravellingChildEntry.Matched) ({ evalProvider!!.invoke().resolvedNode }) else null,
    )
    var childMod = modifier
        .testTag("doc-overlay-child-${settledNode.id}")
        .let { m ->
            if (ctx.lookaheadStore == null) {
                if (entry is TravellingChildEntry.Matched) {
                    m.layout { measurable, constraints ->
                        val rn = evalProvider!!.invoke().resolvedNode
                        val fwPx = rn.frame?.w?.roundToInt()?.coerceAtLeast(0)
                        val fhPx = rn.layoutFrameHeight?.roundToInt()?.coerceAtLeast(0)
                        val c = Constraints(
                            minWidth = fwPx ?: constraints.minWidth,
                            maxWidth = fwPx ?: if (rn.isWidthlessTextBox) Constraints.Infinity else constraints.maxWidth,
                            minHeight = fhPx ?: constraints.minHeight,
                            maxHeight = fhPx ?: if (rn.text?.isTextBox == true) Constraints.Infinity else constraints.maxHeight,
                        )
                        val p = measurable.measure(c)
                        // A text box can lay out past the parent's constraints. Report a size inside them
                        // and place the box at the start, so the text runs past the edge instead of
                        // being centred on it.
                        val w = if (fwPx == null) p.width.coerceIn(constraints.minWidth, constraints.maxWidth) else p.width
                        val h = if (fhPx == null) p.height.coerceIn(constraints.minHeight, constraints.maxHeight) else p.height
                        layout(w, h) { p.place(0, 0) }
                    }
                } else {
                    var sized = m
                    val fw = settledNode.frame?.w
                    val fh = settledNode.layoutFrameHeight
                    if (fw != null) sized = sized.requiredWidth(fw.toStageDp(density))
                    if (fh != null) sized = sized.requiredHeight(fh.toStageDp(density))
                    sized
                }
            } else {
                m
            }
        }

    // A child that is or holds a particles system, repeat copies or a glass loupe fades without cutting
    // what it draws outside its frame.
    val fromChild = (entry as? TravellingChildEntry.Matched)?.fromNode
    val holdsParticles = remember(settledNode, fromChild) {
        containsParticles(settledNode) || containsRepeater(settledNode) || containsGlassLoupe(settledNode) ||
            (fromChild != null && (containsRepeater(fromChild) || containsGlassLoupe(fromChild)))
    }
    val overflow = ctx.textReach.let { text -> remember(settledNode, fromChild, text) { NodeVisualOverflow.of(settledNode, fromChild, text = text) } }
    if (entry is TravellingChildEntry.Matched) {
        val ev = evalProvider!!
        val holdsCode = remember(entry) { containsCode(entry.toNode) }
        childMod = childMod.graphicsLayer {
            val node = ev().resolvedNode
            val fraction = placeFraction()
            translationX = (node.offset?.x ?: 0.0).toFloat() + fraction.x
            translationY = (node.offset?.y ?: 0.0).toFloat() + fraction.y
            rotationZ = node.rotation.toFloat()
            scaleX = (node.scale?.scaleX ?: 1.0).toFloat()
            scaleY = (node.scale?.scaleY ?: 1.0).toFloat()
            transformOrigin = node.origin?.let { TransformOrigin(it.x.toFloat(), it.y.toFloat()) } ?: TransformOrigin.Center
            alpha = if (holdsParticles) 1f else node.opacity.toFloat().coerceIn(0f, 1f)
            val growthPx = if (holdsCode) {
                travellingCodeGrowthPx(ctx.lookaheadStore?.get(fromSlide.id, entry.fromNode.id), ctx.lookaheadStore?.get(ctx.slide.id, entry.toNode.id))
            } else {
                0f
            }
            overflow.applyTo(this, growthPx)
        }.unboundedFade(holdsParticles) { ev().resolvedNode.opacity.toFloat() }
    } else {
        val nodeTx = (settledNode.offset?.x ?: 0.0).toFloat()
        val nodeTy = (settledNode.offset?.y ?: 0.0).toFloat()
        val nodeRot = settledNode.rotation.toFloat()
        val nodeSx = (settledNode.scale?.scaleX ?: 1.0).toFloat()
        val nodeSy = (settledNode.scale?.scaleY ?: 1.0).toFloat()
        val nodeOrigin = settledNode.origin?.let { TransformOrigin(it.x.toFloat(), it.y.toFloat()) } ?: TransformOrigin.Center
        val fadesUnbounded = holdsParticles ||
            (entry is TravellingChildEntry.UnmatchedExiting && leavingLoopFadesUnbounded(settledNode, entry.rawFromNode, fromLastBeat, isFromSide = true))
        childMod = childMod.graphicsLayer {
            translationX = nodeTx
            translationY = nodeTy
            rotationZ = nodeRot
            scaleX = nodeSx
            scaleY = nodeSy
            transformOrigin = nodeOrigin
            alpha = if (fadesUnbounded) 1f else effectiveAlphaProvider()
            overflow.applyTo(this)
        }.unboundedFade(fadesUnbounded, effectiveAlphaProvider)
    }
    // Inside the child's own transform, as on its slide, so a loupe stays on the child where it is drawn.
    val playsLoop = entry is TravellingChildEntry.UnmatchedExiting && leavesWithLoop(entry.rawFromNode, fromLastBeat, isFromSide = true)
    childMod = childMod
        .decorateLoupeTarget(
            targets = ctx.loupeTargets,
            nodeId = settledNode.id,
            outgoingId = if (entry is TravellingChildEntry.UnmatchedEntering) null else (fromChild ?: settledNode).id,
            incomingId = settledNode.id.takeIf { entry !is TravellingChildEntry.UnmatchedExiting },
        )
        .travellingChildRepeat(entry, ctx, playsLoop, moveProgressProvider)
        .then(childHooksMod)

    when (entry) {
        is TravellingChildEntry.Matched -> {
            val ev = evalProvider!!
            val resolvedNodeProvider = remember(ev) { { ev().resolvedNode } }
            when (settledNode.kind) {
                NodeKind.Stack -> TravellingStackContainer(
                    fromNode = entry.fromNode,
                    toNode = entry.toNode,
                    settledNode = settledNode,
                    fromSlide = fromSlide,
                    resolvedNodeProvider = resolvedNodeProvider,
                    moveProgressProvider = moveProgressProvider,
                    exitAlphaProvider = exitAlphaProvider,
                    enterAlphaProvider = enterAlphaProvider,
                    transitionSpec = transitionSpec,
                    toSlideTransition = toSlideTransition,
                    moveTrack = moveTrack,
                    ctx = ctx,
                    modifier = childMod,
                    rawFromNode = entry.rawFromNode,
                    rawToNode = entry.rawToNode,
                )
                NodeKind.Row, NodeKind.Column -> TravellingFlowContainer(
                    fromNode = entry.fromNode,
                    toNode = entry.toNode,
                    settledNode = settledNode,
                    isRow = settledNode.kind == NodeKind.Row,
                    fromSlide = fromSlide,
                    resolvedNodeProvider = resolvedNodeProvider,
                    moveProgressProvider = moveProgressProvider,
                    exitAlphaProvider = exitAlphaProvider,
                    enterAlphaProvider = enterAlphaProvider,
                    transitionSpec = transitionSpec,
                    toSlideTransition = toSlideTransition,
                    moveTrack = moveTrack,
                    ctx = ctx,
                    modifier = childMod,
                    rawFromNode = entry.rawFromNode,
                    rawToNode = entry.rawToNode,
                )
                NodeKind.Loupe -> TravellingLoupeContainer(
                    fromNode = entry.fromNode,
                    toNode = entry.toNode,
                    settledNode = settledNode,
                    fromSlide = fromSlide,
                    resolvedNodeProvider = resolvedNodeProvider,
                    moveProgressProvider = moveProgressProvider,
                    exitAlphaProvider = exitAlphaProvider,
                    enterAlphaProvider = enterAlphaProvider,
                    transitionSpec = transitionSpec,
                    toSlideTransition = toSlideTransition,
                    moveTrack = moveTrack,
                    ctx = ctx,
                    modifier = childMod,
                    rawFromNode = entry.rawFromNode,
                    rawToNode = entry.rawToNode,
                )
                NodeKind.Text -> {
                    val lookaheadStore = ctx.lookaheadStore
                    val fromSlideId = fromSlide.id
                    val toSlideId = ctx.slide.id
                    val nestedSchedule = remember(entry, moveTrack, transitionSpec) { nestedTextSchedule(entry, moveTrack, transitionSpec) }
                    val lazyTextRenderState: () -> DocumentTextRenderState = remember(
                        ev, lookaheadStore, fromSlideId, toSlideId, entry, moveTrack, nestedSchedule, transitionSpec, toSlideTransition, ctx,
                    ) {
                        {
                            val eval = ev()
                            val fromGeo = lookaheadStore?.get(fromSlideId, eval.fromNode.id)
                            val toGeo = lookaheadStore?.get(toSlideId, eval.toNode.id)
                            DocumentMotionEvaluator.resolveTravellingTextRenderState(
                                fromNode = eval.fromNode,
                                toNode = eval.toNode,
                                nodeId = settledNode.id,
                                fromEndpointMinWidthPx = fromGeo?.measuredTextMinWidthPx,
                                toEndpointMinWidthPx = toGeo?.measuredTextMinWidthPx,
                                fromEndpointMaxWidthPx = fromGeo?.measuredTextMaxWidthPx,
                                toEndpointMaxWidthPx = toGeo?.measuredTextMaxWidthPx,
                                fromEndpointSurfacePadPx = fromGeo?.surfaceHorizontalPadPx,
                                toEndpointSurfacePadPx = toGeo?.surfaceHorizontalPadPx,
                                fallbackFromAvailableWidth = null,
                                fallbackToAvailableWidth = null,
                                moveTrack = moveTrack,
                                clock = ctx.clockProvider(),
                                transitionSpec = transitionSpec,
                                toSlideTransition = toSlideTransition,
                                isDescendant = true,
                                nestedSchedule = nestedSchedule,
                                fromEndpointLayoutWidthPx = fromGeo?.measuredTextLayoutWidthPx,
                                toEndpointLayoutWidthPx = toGeo?.measuredTextLayoutWidthPx,
                                colorResolver = ctx.colorResolver,
                            ) ?: eval.textState ?: DocumentTextRenderState.Rest(
                                payload = eval.resolvedNode.text ?: eval.toNode.text ?: eval.fromNode.text
                                ?: TextPayload(RichTextValue.Plain("")),
                            )
                        }
                    }
                    val textSurface = settledNode.text?.surface ?: entry.toNode.text?.surface ?: entry.fromNode.text?.surface
                    val hasAnySurface = entry.fromNode.text?.surface != null || entry.toNode.text?.surface != null
                    val travellingVerticalAlign = remember(entry.fromNode.text, entry.toNode.text, ev) {
                        travellingTextVerticalAlignment(entry.fromNode.text, entry.toNode.text) { ev().moveProgress }
                    }
                    // A mark on the outgoing slide also follows this text while it fades out.
                    ProvideTextGlyphSink(settledNode.id, ctx.slide, outgoing = fromSlide, outgoingId = entry.fromNode.id) {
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
                        maxWidthPx = settledNode.textMaxWidthPx(maxWidthPx),
                        modifier = childMod,
                        surfaceProvider = if (hasAnySurface) ({ ev().resolvedNode.text?.surface }) else null,
                        verticalAlign = travellingVerticalAlign,
                        autofitHeight = settledNode.autofitFrameHeight,
                        // Set when the source shrinks, so a morph from such a text is fitted too.
                        autofitHeightProvider = remember(entry) {
                            entry.fromNode.autofitFrameHeight?.let { { settledNode.autofitFrameHeight } }
                        },
                    )
                    }
                }
                NodeKind.Shape -> {
                    val settledShape = settledNode.shape!!
                    DocumentShapePayloadView(
                        payload = settledShape,
                        colorResolver = ctx.colorResolver,
                        density = density,
                        deckId = ctx.document.id,
                        assetsRootDir = ctx.config.assetsRootDir,
                        pathTrim = null,
                        modifier = childMod,
                        shapeReferenceSize = null,
                        // A line also changes how it runs when only its frame changes.
                        payloadProvider = if (entry.fromNode.shape != entry.toNode.shape || settledShape.geometry == ShapeGeometry.Line) {
                            { ev().resolvedNode.shape ?: settledShape }
                        } else {
                            null
                        },
                        shapeReferenceSizeProvider = { ev().shapeReferenceSize },
                    )
                }
                NodeKind.Image -> {
                    val img = settledNode.image!!
                    DocumentImagePayloadView(
                        deckId = ctx.document.id,
                        src = img.src,
                        fit = img.fit ?: "contain",
                        tint = img.tint?.let { ctx.colorResolver.resolveOrNull(it) },
                        assetsRootDir = ctx.config.assetsRootDir,
                        modifier = childMod,
                        playback = overlayImagePlayback(
                            ctx,
                            slideId = fromSlide.id,
                            nodeId = entry.fromNode.id,
                            image = img,
                            outgoing = entry.fromNode.image,
                        ),
                        payloadProvider = if (entry.fromNode.image != entry.toNode.image) {
                            { ev().resolvedNode.image ?: img }
                        } else {
                            null
                        },
                        colorResolver = ctx.colorResolver,
                    )
                }
                NodeKind.Connector -> {
                    val settledConn = ctx.connectorPayload(settledNode.connector!!)
                    DocumentConnectorPayloadView(
                        payload = settledConn,
                        colorResolver = ctx.colorResolver,
                        density = density,
                        pathTrim = null,
                        modifier = childMod,
                        payloadProvider = if (entry.fromNode.connector != entry.toNode.connector) {
                            {
                                // The first half of the move draws the outgoing connector, which names the outgoing ids.
                                val live = ev().resolvedNode.connector
                                val remap = if (ev().moveProgress < 0.5f) ctx.outgoingConnectorEndpointRemap else ctx.connectorEndpointRemap
                                live?.let { ctx.connectorPayload(it, remap) } ?: settledConn
                            }
                        } else {
                            null
                        },
                        // With other elements or sides on the other slide, the payload blends its ends itself.
                        restDirections = { ctx.magicMoveRestDirections?.of(entry.toNode, isFromSide = false) },
                    )
                }
                NodeKind.Code -> TravellingCode(
                    fromNode = entry.fromNode,
                    rawFromNode = entry.rawFromNode,
                    toNode = settledNode,
                    rawToNode = entry.rawToNode,
                    fromSlide = fromSlide,
                    ctx = ctx,
                    moveProgress = moveProgressProvider,
                    resolvedNode = resolvedNodeProvider,
                    modifier = childMod,
                )
                NodeKind.Specimen -> {
                    val payload = settledNode.specimen!!
                    val decl = ctx.config.specimens.find(payload.ref)
                    DocumentSpecimenPayloadView(
                        nodeId = settledNode.id,
                        interactive = settledNode.interactive,
                        payload = payload,
                        fromParams = entry.fromNode.specimen?.params.orEmpty(),
                        toParams = entry.toNode.specimen?.params,
                        paramProgress = 0f,
                        trackProgress = { 0f },
                        ctx = ctx,
                        modifier = childMod,
                        isTravelling = true,
                        clockProvider = ctx.clockProvider,
                        evalParamProvider = {
                            val e = ev()
                            Triple(e.specimenFromParams, e.specimenToParams, e.specimenParamProgress)
                        },
                        trackProgressProvider = {
                            buildTravellingSpecimenTrackProgress(
                                fromNode = entry.fromNode,
                                toNode = entry.toNode,
                                fromLastBeat = fromLastBeat,
                                moveProgress = moveProgressProvider(),
                                specimenDecl = decl,
                                fromSettledBeat = fromSlide.settledFromBeat,
                                toSettledBeat = ctx.slide.settledFromBeat,
                            )
                        },
                    )
                }
                NodeKind.Particles -> DocumentParticlesPayloadView(
                    rawNode = entry.rawToNode,
                    resolvedNode = settledNode,
                    payload = settledNode.particles!!,
                    ctx = ctx,
                    modifier = childMod,
                )
                NodeKind.Zoom -> DocumentZoomPayloadView(payload = settledNode.zoom!!, ctx = ctx, modifier = childMod)
                NodeKind.Mark -> StaticMarkView(settledNode.mark!!, ctx.colorResolver, { ctx.clockProvider() }, childMod) {
                    ev().resolvedNode.mark
                }
                NodeKind.Chart, NodeKind.Table -> TravellingChartOrTable(
                    fromNode = entry.fromNode,
                    rawFromNode = entry.rawFromNode,
                    toNode = settledNode,
                    rawToNode = entry.toNode,
                    fromSlide = fromSlide,
                    ctx = ctx,
                    moveProgress = moveProgressProvider,
                    resolvedNode = remember(settledNode) { { settledNode } },
                    modifier = childMod,
                )
                null -> Unit
            }
        }
        is TravellingChildEntry.UnmatchedExiting -> {
            RenderStaticOverlaySubtree(
                node = entry.fromNode,
                rawNode = entry.rawFromNode,
                slide = fromSlide,
                restingBeat = fromLastBeat,
                isFromSide = true,
                transitionSpec = transitionSpec,
                toSlideTransition = toSlideTransition,
                ctx = remember(ctx, fromSlide) { ctx.forOutgoingChild(fromSlide) },
                maxWidthPx = maxWidthPx,
                modifier = childMod,
                attachSelfHooks = remember(ctx.slide, settledNode.id) { !ctx.slide.nodes.anyWithId(settledNode.id) },
                effectiveAlphaProvider = exitAlphaProvider,
            )
        }
        is TravellingChildEntry.UnmatchedEntering -> {
            RenderStaticOverlaySubtree(
                node = entry.toNode,
                rawNode = entry.rawToNode,
                slide = ctx.slide,
                restingBeat = -1,
                isFromSide = false,
                transitionSpec = transitionSpec,
                toSlideTransition = toSlideTransition,
                ctx = ctx,
                maxWidthPx = maxWidthPx,
                modifier = childMod,
                attachSelfHooks = remember(fromSlide, settledNode.id) { !fromSlide.nodes.anyWithId(settledNode.id) },
                effectiveAlphaProvider = enterAlphaProvider,
            )
        }
    }
}

/**
 * Whether an element with [id] is in this list, at any depth. A child that fades records its place, so its
 * connectors draw, only when the other slide has no element with its id: one id has one place.
 */
private fun List<NodeSpec>.anyWithId(id: String): Boolean = any { it.id == id || it.children.anyWithId(id) }

/** When the words of a paired text fade and move, inside the move of its container ([moveTrack]). */
private fun nestedTextSchedule(entry: TravellingChildEntry.Matched, moveTrack: TrackPlan?, transitionSpec: TransitionSpec): PieceSchedule? {
    val from = entry.fromNode.text
    val to = entry.toNode.text
    if (moveTrack == null || from == null || to == null || !needsTextMorph(from, to)) return null
    val morph = transitionSpec.text[entry.toNode.id] ?: to.morph ?: from.morph ?: TextMorphSpec()
    return nestedTextMorphSchedule(from, to, morph, moveTrack.curve, moveTrack.durationMs.coerceAtLeast(1))
}

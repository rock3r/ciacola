package dev.sebastiano.ciacola.document.render

import androidx.compose.animation.core.Transition
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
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
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import dev.bnorm.storyboard.Frame
import dev.sebastiano.ciacola.document.autofitFrameHeight
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DecomposedTransform
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeContentExtent
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.hasSameEndsAs
import dev.sebastiano.ciacola.document.isWidthlessTextBox
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.document.parseBoxAlignment
import dev.sebastiano.ciacola.effects.LocalStageAnchorRegistry
import dev.sebastiano.ciacola.effects.LocalWarpSegmentObserver
import dev.sebastiano.ciacola.effects.loupeVisibilityAlpha
import dev.sebastiano.ciacola.effects.v2.LayerState
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.review.LocalReviewStageBridge
import dev.sebastiano.ciacola.review.reviewTarget
import dev.sebastiano.ciacola.theme.DeckTheme
import dev.sebastiano.ciacola.theme.SlidePalette
import kotlin.math.roundToInt

/**
 * Optional test observer invoked whenever a structural stack layout (`stack:<slide>:<parent>`) or a
 * node item (`node:<id>`) composes. Tests in other modules use it to check that an edit recomposes
 * only the nodes it changes.
 */
val LocalNodeRecompositionObserver = compositionLocalOf<((String) -> Unit)?> { null }

internal val EmptyChildDeliveriesProvider: () -> Map<String, ChildDeliveryOverride> = { emptyMap() }

/** Shared render context threaded down a slide's node hierarchy. */
@Stable
internal data class DocumentNodeRenderContext(
    val document: DeckDocument,
    val slide: SlideSpec,
    val sceneIndex: Int,
    val beatIndex: Int,
    val structuralClock: DeckClock,
    val clockProvider: () -> DeckClock,
    val segmentPlan: SegmentPlan,
    val frameTransition: Transition<out Frame<Int>>?,
    val session: RenderSession,
    val config: DocumentRenderConfig,
    val theme: DeckTheme,
    val slidePalette: SlidePalette?,
    val effectiveSolidBg: Color?,
    val colorResolver: DocumentColorResolver,
    val fontResolverHandle: Any?,
    val reducedMotion: Boolean,
    val stageSize: Size,
    val isAnimatedMount: Boolean,
    val suppressedNodeIds: Set<String> = emptySet(),
    /** In a Magic Move overlay: [suppressedNodeIds] of the slide it leaves, whose ids can differ (`match`). */
    val outgoingSuppressedNodeIds: Set<String> = emptySet(),
    val unmatchedFadingNodeIds: Set<String> = emptySet(),
    val unmatchedAlphaProvider: (String) -> Float = { 1f },
    val movableSpecimenSlotKeys: Map<MovableSpecimenKey, String> = emptyMap(),
    val incomingTransition: TransitionSpec? = null,
    val resolveNodeAtBeat: (NodeSpec, Int) -> NodeSpec = JsonMergePatch::resolveNodeAtBeat,
    val resolveNodeAfterBuild: (NodeSpec, Int) -> NodeSpec = JsonMergePatch::resolveNodeAfterBuild,
    /** The targets of the loupes these nodes are in, outermost first. */
    val loupeTargets: List<LoupeTarget> = emptyList(),
    val lookaheadStore: CrossSlideLookaheadGeometryStore? = null,
    val isGhostSubtree: Boolean = false,
    /** True inside a container that is hidden at the current beat (before its `enter`, after its `exit`). */
    val isHiddenSubtree: Boolean = false,
    val parentNodeId: String? = null,
    val parentContentPadLeftPx: Double = 0.0,
    val parentContentPadTopPx: Double = 0.0,
    val parentContentCoordsHolder: Array<LayoutCoordinates?>? = null,
    /** What moves the container these nodes are in; `null` at the root of a slide. */
    val containerMotion: NodeMotion? = null,
    /** Whether looping emphasis builds may play while the current beat is held. */
    val hasPotentialHeldLoop: Boolean = false,
    /** Lazy reader for looping emphasis builds still playing while the current beat is held. */
    val heldLoopProvider: () -> HeldLoop? = { null },
    /**
     * Connector endpoint ids to read under another id: on the outgoing side of a Magic Move, a
     * source node paired under a different id (a `match` key) travels as its destination id.
     */
    val connectorEndpointRemap: Map<String, String> = emptyMap(),
    /** In a Magic Move overlay: [connectorEndpointRemap] of the slide it leaves. */
    val outgoingConnectorEndpointRemap: Map<String, String> = emptyMap(),
    /** In a Magic Move overlay: [dev.sebastiano.ciacola.document.MatchedPair.childFromIds] of all travelling containers. */
    val travellingChildFromIds: Map<String, String> = emptyMap(),
    /** Re-records the slide's nodes in the Studio inspection registry; `null` outside the Studio. */
    val stageRecordRefresher: StageNodeRecordRefresher? = null,
    /** Ids of the texts a mark on the live slide anchors to; `null` reads them from [slide]. */
    val markAnchorIds: Set<String>? = null,
    /**
     * [document] kept the same object while only nodes and beat timing change; `null` outside a
     * stack. Leaf nodes compose with it: see [DocumentStableRenderInputs].
     */
    val leafDocument: DeckDocument? = null,
    /** [slide] kept the same object while only nodes and beat timing change; see [leafDocument]. */
    val leafSlide: SlideSpec? = null,
    /**
     * What a particles system reads from the live slide and plans; `null` makes it read them itself
     * from [document] and [slide]. See [particlesStableContext].
     */
    val particlesInputs: ParticlesSlideInputs? = null,
    /** The root nodes of the live slide, for a draw that looks up other nodes: [slide] can be older than they are. */
    val slideNodes: State<List<NodeSpec>>? = null,
    /** In a Magic Move overlay: where the elements of the connectors rest on both slides. */
    val magicMoveRestDirections: MagicMoveRestDirections? = null,
) {
    /** Live [DeckClock] for callers that read it inside draw/layout/evaluation scopes. */
    val clock: DeckClock
        get() = clockProvider()
}

/**
 * Structural per-(slide, settledBeat, segment) node descriptor cached across all animation frames
 * so `DocumentStackChildrenLayout`, `DocumentFlowContainer`, and `DocumentNodeItem` never
 * recompose when `Transition.playTimeNanos` advances.
 */

/**
 * [payload] with endpoints renamed through [DocumentNodeRenderContext.connectorEndpointRemap]. While a
 * Magic Move changes the ends, the old ones carry the ids of the slide it leaves, so they are renamed
 * through [DocumentNodeRenderContext.outgoingConnectorEndpointRemap].
 */
internal fun DocumentNodeRenderContext.connectorPayload(
    payload: ConnectorPayload,
    remap: Map<String, String> = connectorEndpointRemap,
): ConnectorPayload {
    val blend = payload.endsBlend
    if (blend != null && (outgoingConnectorEndpointRemap.isNotEmpty() || connectorEndpointRemap.isNotEmpty())) {
        val from = blend.from.withEndsRenamed(outgoingConnectorEndpointRemap)
        val to = blend.to.withEndsRenamed(connectorEndpointRemap)
        // The same elements under other ids: the ends stay on them, with nothing to blend.
        if (from.hasSameEndsAs(to)) return payload.copy(from = to.from, to = to.to, endsBlend = null)
        return payload.withEndsRenamed(remap).copy(endsBlend = blend.copy(from = from, to = to))
    }
    return payload.withEndsRenamed(remap)
}

private fun ConnectorPayload.withEndsRenamed(remap: Map<String, String>): ConnectorPayload {
    if (remap.isEmpty()) return this
    val newFrom = remap[from] ?: from
    val newTo = remap[to] ?: to
    return if (newFrom == from && newTo == to) this else copy(from = newFrom, to = newTo)
}

/** Node kinds whose composition reads the playback segment only through [segmentStableLeafContext]. */
private val SEGMENT_STABLE_LEAF_KINDS = setOf(NodeKind.Shape, NodeKind.Text, NodeKind.Connector)

/** The segment a [segmentStableLeafContext] carries in place of the real one. Nothing reads it. */
private val SEGMENT_STABLE_CLOCK = DeckClock(segment = DocSegment.Rest(slideId = "", beat = 0), t = 0f, effMs = 0f)

internal val NO_HELD_LOOP: () -> HeldLoop? = { null }

/**
 * Whether [desc] is a leaf whose composition does not change with the playback segment: a shape,
 * text or connector without `repeat` copies. Its segment-dependent values reach it as the
 * `staticLayer` and `presentAtBeat` parameters of [DocumentNodeItem], and its draw and layout
 * lambdas read the live segment through its [NodeEvalCache].
 */
internal fun isSegmentStableLeaf(desc: StructuralNodeDescriptor): Boolean =
    desc.rawNode.kind in SEGMENT_STABLE_LEAF_KINDS &&
        desc.settledNode.kind in SEGMENT_STABLE_LEAF_KINDS &&
        desc.settledNode.repeat == null &&
        !usesRepeater(desc.rawNode)

/**
 * The context a segment-stable leaf ([isSegmentStableLeaf]) is composed with. The fields that
 * change with every playback segment are fixed, so the context stays equal from one segment to
 * the next and the leaf skips recomposition when nothing it shows has changed. The leaf's
 * [NodeEvalCache] keeps the real context for evaluation. For the same reason the leaf gets the
 * document and slide that stay the same while only beat timing changes, as a Timeline bar drag does,
 * and the transition into the slide without its times.
 *
 * [keepBeatIndex] keeps the real beat for an inspection registry that records it without a
 * [DocumentNodeRenderContext.stageRecordRefresher].
 */
internal fun DocumentNodeRenderContext.segmentStableLeafContext(keepBeatIndex: Boolean): DocumentNodeRenderContext =
    copy(
        document = leafDocument ?: document,
        slide = leafSlide ?: slide,
        incomingTransition = incomingTransition?.withoutTiming(),
        beatIndex = if (keepBeatIndex) beatIndex else 0,
        structuralClock = SEGMENT_STABLE_CLOCK,
        segmentPlan = SegmentPlan.Empty,
        hasPotentialHeldLoop = false,
        heldLoopProvider = NO_HELD_LOOP,
    )

/**
 * Node kinds that compose with [timingStableContext]: they read planned times only from the segment
 * plan, which that context keeps, or through their [NodeEvalCache].
 */
private val TIMING_STABLE_KINDS = setOf(NodeKind.Specimen, NodeKind.Image, NodeKind.Code, NodeKind.Chart, NodeKind.Table)

/**
 * Whether [desc] is a specimen, image, code block, chart or table whose composition may skip an edit
 * that changes only when builds or transitions start, unless that edit changes the plan of the
 * segment on stage. Unlike [isSegmentStableLeaf] they keep the real segment, beat and plan:
 * - a specimen can read the clock, its beat and its tracks while it composes, and an image picks its
 *   clip's playback state from the beat. Track progress and `change` values come through the
 *   [NodeEvalCache], which keeps the real context and invalidates those reads when the timing changes;
 * - code, charts and tables read the planned times of their own builds while they compose, but only
 *   from [DocumentNodeRenderContext.segmentPlan]. The plan is empty at rest and during a slide
 *   transition. While a step plays, an edit that retimes it gives a different plan, so they recompose.
 *   From the slide they read only its id and its number of beats.
 *
 * The other kinds are not timing stable:
 * - particles read other nodes and the start of their simulation: see [particlesStableContext];
 * - a mark draws over another node's text, and a zoom draws another slide;
 * - containers pass the new timing on to their children's [NodeEvalCache]s when they compose.
 */
internal fun isTimingStableNode(desc: StructuralNodeDescriptor): Boolean =
    desc.rawNode.kind in TIMING_STABLE_KINDS &&
        desc.settledNode.kind in TIMING_STABLE_KINDS &&
        desc.settledNode.repeat == null &&
        !usesRepeater(desc.rawNode)

/**
 * The context a timing stable node ([isTimingStableNode]) is composed with: the document and slide
 * that stay the same while only timing changes, the transition into the slide without its times, and
 * no held loop provider, which is a new function for every document and which only the
 * [NodeEvalCache] reads. The clock, segment, segment plan and beat stay real.
 */
internal fun DocumentNodeRenderContext.timingStableContext(): DocumentNodeRenderContext = copy(
    document = leafDocument ?: document,
    slide = leafSlide ?: slide,
    incomingTransition = incomingTransition?.withoutTiming(),
    heldLoopProvider = NO_HELD_LOOP,
)

/**
 * Renders the root node list of a slide inside its `1920x1080` fixed stage using exact stack
 * placement rules matching [dev.sebastiano.ciacola.document.CrossSlideGeometry].
 */
@Composable
internal fun DocumentSlideRootNodes(
    nodes: List<NodeSpec>,
    ctx: DocumentNodeRenderContext,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val rootCoordsHolder = remember(ctx.slide.id) { arrayOfNulls<LayoutCoordinates>(1) }
    val rootCtx = ctx.copy(
        parentNodeId = null,
        parentContentPadLeftPx = 0.0,
        parentContentPadTopPx = 0.0,
        parentContentCoordsHolder = rootCoordsHolder,
        slideNodes = rememberUpdatedState(nodes),
    )
    val rootRecordMod = if (ctx.lookaheadStore != null) {
        Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            val lookingAhead = isLookingAhead
            layout(placeable.width, placeable.height) {
                if (lookingAhead) {
                    rootCoordsHolder[0] = coordinates
                }
                placeable.place(0, 0)
            }
        }
    } else {
        Modifier
    }
    DocumentStackChildrenLayout(
        children = nodes,
        defaultAlign = "topStart",
        ctx = rootCtx,
        density = density,
        inheritedDeliveriesProvider = { emptyMap() },
        parentAlreadyFading = false,
        parentCanDeliverChildren = false,
        modifier = modifier.fillMaxSize().then(rootRecordMod),
    )
}

/**
 * Custom [Layout] implementing stack child placement:
 * - Children with explicit `frame.x` or `frame.y` are placed at `(x, y)` (taking precedence over
 *   `align`) and measured with `maxWidth = w ?: (availableWidth - x)` so unsized text wraps at
 *   the exact width predicted by `CrossSlideGeometry.computeDocumentTransform`.
 * - Children without explicit `x`/`y` are aligned inside the stack's content box via `child.align`
 *   (or [defaultAlign]).
 */
@Composable
internal fun DocumentStackChildrenLayout(
    children: List<NodeSpec>,
    defaultAlign: String?,
    ctx: DocumentNodeRenderContext,
    density: Density,
    inheritedDeliveriesProvider: () -> Map<String, ChildDeliveryOverride>,
    parentAlreadyFading: Boolean,
    parentCanDeliverChildren: Boolean = false,
    modifier: Modifier = Modifier,
) {
    LocalNodeRecompositionObserver.current?.invoke("stack:${ctx.slide.id}:${ctx.parentNodeId ?: "root"}")
    val descriptors = rememberStructuralNodeDescriptors(
        children = children,
        ctx = ctx,
        parentAlreadyFading = parentAlreadyFading,
        parentCanDeliverChildren = parentCanDeliverChildren,
    )
    // Evaluation and leaf nodes get a context that stays equal while an edit changes another node.
    val stableInputs = remember { DocumentStableRenderInputs() }
    val evalCtx = stableInputs.normalize(ctx)
    // Particles, zooms and containers that hold them read other nodes from the live document and slide.
    // They also get the stable ones, for the nodes in them that do not.
    val liveCtx = ctx.copy(markAnchorIds = evalCtx.markAnchorIds, leafDocument = evalCtx.leafDocument, leafSlide = evalCtx.leafSlide)
    val evalHoldersById = remember { HashMap<String, NodeEvalCache>() }
    val evalHolders = ArrayList<NodeEvalCache>(descriptors.size)
    val activeIds = HashSet<String>(descriptors.size)
    val deliveriesProviderOrNull = if (parentCanDeliverChildren) inheritedDeliveriesProvider else null
    for (desc in descriptors) {
        val id = desc.rawNode.id
        activeIds.add(id)
        val existing = evalHoldersById[id]
        val holder = existing ?: NodeEvalCache(desc, evalCtx, density.density, deliveriesProviderOrNull).also {
            evalHoldersById[id] = it
        }
        evalHolders += holder
    }
    if (evalHoldersById.size > activeIds.size) {
        evalHoldersById.keys.retainAll(activeIds)
    }
    SideEffect {
        for (i in descriptors.indices) {
            evalHolders[i].commit(descriptors[i], evalCtx, density.density, deliveriesProviderOrNull)
        }
    }

    Layout(
        modifier = modifier,
        content = {
            for (i in descriptors.indices) {
                val desc = descriptors[i]
                val holder = evalHolders[i]
                key(desc.rawNode.id) {
                    val baseCtx = if (readsOtherNodes(desc.rawNode)) liveCtx else evalCtx
                    val childCtx = if (desc.isGhostChild && !ctx.isGhostSubtree) baseCtx.copy(isGhostSubtree = true) else baseCtx
                    DocumentChildNodeItem(
                        desc = desc,
                        evalCache = holder,
                        ctx = childCtx,
                        parentAlreadyFading = desc.childFading,
                        maxWidthPx = desc.settledMaxWidthPx,
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val boxW = if (constraints.hasBoundedWidth) constraints.maxWidth else ctx.stageSize.width.roundToInt()
        val boxH = if (constraints.hasBoundedHeight) constraints.maxHeight else ctx.stageSize.height.roundToInt()

        val placeables = ArrayList<androidx.compose.ui.layout.Placeable>(measurables.size)
        val positions = ArrayList<Pair<Int, Int>>(measurables.size)

        for (i in measurables.indices) {
            val desc = descriptors[i]
            val evaluated = if (desc.hasBeatChangeBuild) evalHolders[i].evaluate() else null
            val resolvedNode = evaluated?.resolvedNode ?: desc.settledNode
            val blend = evaluated?.placementBlend
            val frame = resolvedNode.frame
            val position = frame.explicitPosition
            val hasExplicitPos = position != null
            val xPx = (position?.x ?: 0.0).roundToInt()
            val yPx = (position?.y ?: 0.0).roundToInt()
            val wPx = frame?.w?.roundToInt()?.coerceAtLeast(0)
            val hPx = resolvedNode.layoutFrameHeight?.roundToInt()?.coerceAtLeast(0)

            val childMaxW = when {
                wPx != null -> wPx
                resolvedNode.isWidthlessTextBox -> Constraints.Infinity
                blend != null -> blend.lerp { boxW - (it.frame.explicitPosition?.x ?: 0.0) }.roundToInt().coerceAtLeast(0)
                hasExplicitPos -> (boxW - xPx).coerceAtLeast(0)
                else -> boxW
            }
            val childMaxH = when {
                hPx != null -> hPx
                // A text box hugs its text: it is never cut to the space left in its parent.
                resolvedNode.text?.isTextBox == true -> Constraints.Infinity
                blend != null -> blend.lerp { boxH - (it.frame.explicitPosition?.y ?: 0.0) }.roundToInt().coerceAtLeast(0)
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

            val size = IntSize(placeable.width, placeable.height)
            fun alignedPlace(node: NodeSpec): IntOffset =
                parseBoxAlignment(node.align ?: defaultAlign).align(size, IntSize(boxW, boxH), layoutDirection)
            positions += when {
                blend != null -> {
                    val x = blend.lerp { it.frame.explicitPosition?.x ?: alignedPlace(it).x.toDouble() }
                    val y = blend.lerp { it.frame.explicitPosition?.y ?: alignedPlace(it).y.toDouble() }
                    x.roundToInt() to y.roundToInt()
                }
                hasExplicitPos -> xPx to yPx
                else -> alignedPlace(resolvedNode).let { it.x to it.y }
            }
        }

        val outW = if (constraints.hasBoundedWidth) constraints.maxWidth else {
            placeables.indices.maxOfOrNull { positions[it].first + placeables[it].width }
                ?.coerceIn(constraints.minWidth, constraints.maxWidth) ?: constraints.minWidth
        }
        val outH = if (constraints.hasBoundedHeight) constraints.maxHeight else {
            placeables.indices.maxOfOrNull { positions[it].second + placeables[it].height }
                ?.coerceIn(constraints.minHeight, constraints.maxHeight) ?: constraints.minHeight
        }

        layout(outW, outH) {
            for (i in placeables.indices) {
                val (px, py) = positions[i]
                placeables[i].place(px, py)
            }
        }
    }
}

/**
 * Renders a child of a container. A segment-stable leaf ([isSegmentStableLeaf]) gets a context
 * that stays equal across segments, plus its segment-dependent values, so it skips recomposition
 * when the slide moves to another segment and nothing it shows has changed. A specimen, image, code
 * block, chart or table ([isTimingStableNode]) gets one that stays equal while only build or
 * transition timing outside the playing segment changes. A particles system ([isParticlesLeaf]) gets
 * one that stays equal while its [ParticlesSlideInputs] do.
 */
@Composable
@NonRestartableComposable
internal fun DocumentChildNodeItem(
    desc: StructuralNodeDescriptor,
    evalCache: NodeEvalCache,
    ctx: DocumentNodeRenderContext,
    parentAlreadyFading: Boolean,
    maxWidthPx: Int,
    modifier: Modifier = Modifier,
) {
    val stableCtx = when {
        isSegmentStableLeaf(desc) -> {
            // The inspection registry records each node's beat; the slide's refresher gives it otherwise.
            val keepBeatIndex = LocalStageInspectionRegistry.current != null && ctx.stageRecordRefresher == null
            ctx.segmentStableLeafContext(keepBeatIndex = keepBeatIndex)
        }
        isTimingStableNode(desc) -> ctx.timingStableContext()
        isParticlesLeaf(desc) -> ctx.particlesStableContext(rememberParticlesSlideInputs(desc.rawNode, desc.settledNode.particles!!, ctx))
        else -> null
    }
    if (stableCtx != null) {
        DocumentNodeItem(
            desc = desc,
            evalProvider = evalCache.evaluate,
            evalCache = evalCache,
            ctx = stableCtx,
            parentAlreadyFading = parentAlreadyFading,
            maxWidthPx = maxWidthPx,
            modifier = modifier,
            staticLayer = if (desc.isAnimatedOnSegment) null else evalCache.peekStaticLayer(desc, ctx, LocalDensity.current.density),
            presentAtBeat = JsonMergePatch.isNodePresentAtBeat(desc.rawNode, ctx.beatIndex),
        )
    } else {
        DocumentNodeItem(
            desc = desc,
            evalProvider = evalCache.evaluate,
            evalCache = evalCache,
            ctx = ctx,
            parentAlreadyFading = parentAlreadyFading,
            maxWidthPx = maxWidthPx,
            modifier = modifier,
        )
    }
}

/**
 * Renders a single structural [NodeSpec] with anchor/inspector registration, drag-preview delta,
 * node transforms, Layer/Content/Path build effects, and payload dispatch without recomposing on
 * per-frame animation ticks.
 */
@Composable
internal fun DocumentNodeItem(
    desc: StructuralNodeDescriptor,
    evalProvider: () -> EvaluatedNodeFrame,
    ctx: DocumentNodeRenderContext,
    parentAlreadyFading: Boolean,
    maxWidthPx: Int,
    modifier: Modifier = Modifier,
    evalCache: NodeEvalCache? = null,
    /** The node's build layer when it does not animate on this segment; `null` computes it here. */
    staticLayer: LayerState? = null,
    /** Whether the node is on the slide at the context's beat. */
    presentAtBeat: Boolean = JsonMergePatch.isNodePresentAtBeat(desc.rawNode, ctx.beatIndex),
) {
    val rawNode = desc.rawNode
    LocalNodeRecompositionObserver.current?.invoke("node:${rawNode.id}")
    val settledNode = desc.settledNode
    val density = LocalDensity.current
    val isGhost = desc.isGhostChild
    val ghostCtx = if (isGhost && !ctx.isGhostSubtree) ctx.copy(isGhostSubtree = true) else ctx
    val dragPreview = LocalStageDragPreview.current
    val motion = remember(rawNode.id, evalProvider, dragPreview, ctx.containerMotion) {
        NodeMotion(rawNode.id, evalProvider, dragPreview, ctx.containerMotion)
    }
    SideEffect { motion.ownTransformCanMove = desc.hasBeatChangeBuild || !desc.isAnimatedOnSegment }
    val visibleCtx = if (!ghostCtx.isHiddenSubtree && rawNode.kind in HIDEABLE_CONTAINERS && rawNode.builds.isNotEmpty() &&
        !isNodePresent(ghostCtx, rawNode)) {
        ghostCtx.copy(isHiddenSubtree = true)
    } else {
        ghostCtx
    }
    val nodeCtx = if (rawNode.children.isEmpty()) visibleCtx else visibleCtx.copy(containerMotion = motion)
    val slotPool = LocalMovableSpecimenSlotPool.current
    val textMetricsHolder = remember(rawNode.id) {
        if (settledNode.kind == NodeKind.Text || rawNode.kind == NodeKind.Text) LookaheadTextMetricsHolder() else null
    }
    // A code card can draw less than its frame; it reports what it covers so chrome hugs it.
    val contentExtent = if (settledNode.kind == NodeKind.Code) remember(rawNode.id) { NodeContentExtent() } else null
    val stageHooksMod = rememberStageNodeHooksModifier(
        nodeId = rawNode.id,
        node = settledNode,
        sceneIndex = ctx.sceneIndex,
        beatIndex = ctx.beatIndex,
        effectiveAlphaProvider = {
            val eval = evalProvider()
            (eval.resolvedNode.opacity.toFloat() * eval.layerState.alpha).coerceIn(0f, 1f)
        },
        enabled = !isGhost,
        nodeProvider = if (desc.hasBeatChangeBuild) ({ evalProvider().resolvedNode }) else null,
        // A loupe's build drives its lens, not its children: they fade only with its opacity.
        contentAlphaProvider = if (settledNode.kind == NodeKind.Loupe) {
            {
                val opacity = evalProvider().resolvedNode.opacity.toFloat().coerceIn(0f, 1f)
                opacity * if (desc.usesUnmatchedAlpha) ctx.unmatchedAlphaProvider(rawNode.id).coerceIn(0f, 1f) else 1f
            }
        } else {
            null
        },
        onStageProvider = { evalProvider().isOnStage },
        // Children of a loupe keep drawing before its lens enters, so they stay on stage.
        contentOnStageProvider = if (settledNode.kind == NodeKind.Loupe) ({ true }) else null,
        contentExtent = contentExtent,
        recordRefresher = ctx.stageRecordRefresher,
        recordsAnchor = false,
    )
    val pick = rememberStagePickNode(desc, evalProvider, ctx.parentNodeId, contentExtent)
    val anchorMod = rememberStageAnchorModifier(rawNode.id, settledNode.kind, motion, enabled = !isGhost)

    val reviewLabel = settledNode.text?.value?.plainText?.lineSequence()?.firstOrNull()?.take(48)
        ?: settledNode.specimen?.ref
        ?: settledNode.id
    // A mark covers its anchored text, not a frame of its own.
    val markPlace = remember(rawNode.id) { MarkBoxPlace() }
    val markModifier = if (settledNode.kind == NodeKind.Mark) {
        val settledMark = settledNode.mark!!
        val markPayload: () -> MarkPayload = if (desc.hasBeatChangeBuild) ({ evalProvider().resolvedNode.mark ?: settledMark }) else ({ settledMark })
        val lookHolder = remember(rawNode.id) { arrayOfNulls<Pair<MarkPayload, MarkLook>>(1) }
        modifier.markBox(markPayload, markPlace, frameTick = { ctx.clockProvider() }) {
            val p = markPayload()
            lookHolder[0]?.takeIf { it.first == p }?.second ?: MarkLook(p, ctx.colorResolver).also { lookHolder[0] = p to it }
        }
    } else {
        modifier
    }
    var nodeModifier = markModifier
        .testTag(if (isGhost) "doc-ghost-node-${rawNode.id}" else "doc-node-${rawNode.id}")
        .let { m ->
            if (isGhost) {
                m.clearAndSetSemantics {}.drawWithContent { /* ghost: Overlay owns drawing */ }
            } else if (!presentAtBeat) {
                // Absent on this build: no review hit target, so no phantom hover outline.
                m
            } else {
                m.reviewTarget(
                    kind = settledNode.kind?.name ?: "Node",
                    label = reviewLabel,
                    textSnippet = settledNode.text?.value?.plainText.orEmpty(),
                    isContainer = settledNode.kind in setOf(NodeKind.Stack, NodeKind.Row, NodeKind.Column, NodeKind.Loupe),
                    nodeId = rawNode.id,
                    // The node's own graphics layer comes later in this chain, so the review target maps through it.
                    drawnNode = settledNode,
                    contentExtent = contentExtent,
                )
            }
        }

    nodeModifier = if (desc.hasBeatChangeBuild) {
        nodeModifier.layout { measurable, constraints ->
            val resolved = evalProvider().resolvedNode
            val fwPx = resolved.frame?.w?.roundToInt()?.coerceAtLeast(0)
            // A text box's height follows its text, so a stored frame.h is ignored.
            val fhPx = resolved.layoutFrameHeight?.roundToInt()?.coerceAtLeast(0)
            val resolvedConstraints = Constraints(
                minWidth = fwPx ?: constraints.minWidth,
                maxWidth = fwPx ?: constraints.maxWidth,
                minHeight = fhPx ?: constraints.minHeight,
                maxHeight = fhPx ?: constraints.maxHeight,
            )
            val placeable = measurable.measure(resolvedConstraints)
            val outW = constraints.constrainWidth(placeable.width)
            val outH = constraints.constrainHeight(placeable.height)
            layout(outW, outH) {
                placeable.place((outW - placeable.width) / 2, (outH - placeable.height) / 2)
            }
        }
    } else {
        nodeModifier.let { m ->
            val f = settledNode.frame
            val fw = f?.w
            val fh = settledNode.layoutFrameHeight
            var sized = m
            if (fw != null) sized = sized.requiredWidth(fw.toStageDp(density))
            if (fh != null) sized = sized.requiredHeight(fh.toStageDp(density))
            sized
        }
    }

    // Record Lookahead endpoint geometry AFTER requiredWidth/requiredHeight (so unconstrained
    // outer bounds never clamp overflowing children or report wrong local offsets) and BEFORE
    // graphicsLayer (capturing un-transformed layout box relative to parent content box).
    val lookaheadStore = ctx.lookaheadStore
    if (lookaheadStore != null) {
        val parentId = ctx.parentNodeId
        val padL = ctx.parentContentPadLeftPx
        val padT = ctx.parentContentPadTopPx
        val parentCoordsHolder = ctx.parentContentCoordsHolder
        val slideId = ctx.slide.id
        DisposableEffect(lookaheadStore, slideId, rawNode.id) {
            onDispose { lookaheadStore.remove(slideId, rawNode.id) }
        }
        nodeModifier = nodeModifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            val wPx = placeable.width
            val hPx = placeable.height
            val lookingAhead = isLookingAhead
            layout(wPx, hPx) {
                if (lookingAhead) {
                    val liveNode = evalProvider().resolvedNode
                    val coords = coordinates
                    val parentCoords = parentCoordsHolder?.get(0)
                    val localOffset = if (coords != null && parentCoords != null && coords.isAttached && parentCoords.isAttached) {
                        parentCoords.localPositionOf(coords, Offset.Zero)
                    } else {
                        Offset.Zero
                    }
                    val parentAffine = if (parentId != null) {
                        lookaheadStore.get(slideId, parentId)?.stageAffine ?: Affine2D.Identity
                    } else {
                        Affine2D.Identity
                    }
                    val withPad = if (padL != 0.0 || padT != 0.0) {
                        parentAffine * Affine2D.translation(padL, padT)
                    } else {
                        parentAffine
                    }
                    val stageAffine = withPad * CrossSlideGeometry.nodeLocalTransform(
                        node = liveNode,
                        x = localOffset.x.toDouble(),
                        y = localOffset.y.toDouble(),
                        w = wPx.toDouble(),
                        h = hPx.toDouble(),
                    )
                    val decomposed = stageAffine.decompose() ?: DecomposedTransform(
                        tx = stageAffine.tx,
                        ty = stageAffine.ty,
                        rotationDeg = 0.0,
                        scaleX = 1.0,
                        scaleY = 1.0,
                    )
                    lookaheadStore.put(
                        MeasuredEndpointGeometry(
                            slideId = slideId,
                            nodeId = rawNode.id,
                            localX = localOffset.x.toDouble(),
                            localY = localOffset.y.toDouble(),
                            widthPx = wPx,
                            heightPx = hPx,
                            stageAffine = stageAffine,
                            decomposed = decomposed,
                            measuredTextMinWidthPx = textMetricsHolder?.constraintMinWidthPx ?: 0,
                            measuredTextMaxWidthPx = textMetricsHolder?.constraintMaxWidthPx ?: Int.MAX_VALUE,
                            measuredTextLayoutWidthPx = textMetricsHolder?.layoutWidthPx ?: 0,
                            surfaceHorizontalPadPx = textMetricsHolder?.surfaceHorizontalPadPx ?: 0,
                        ),
                    )
                    if (liveNode.kind == NodeKind.Specimen) {
                        slotPool?.recordSize(slideId, rawNode.id, wPx, hPx)
                    }
                }
                placeable.place(0, 0)
            }
        }
    }

    nodeModifier = nodeModifier
        .then(stageHooksMod)
        .then(pick?.placedModifier ?: Modifier)
        // Nearest-sampling loupes redraw bitmaps outside this node's graphics layers, so they need
        // the alpha those layers apply (a loupe's own build drives its lens, not its children).
        .loupeVisibilityAlpha {
            val eval = evalProvider()
            val liveNode = eval.resolvedNode
            val nodeAlpha = liveNode.opacity.toFloat().coerceIn(0f, 1f)
            val layerAlpha = if (liveNode.kind == NodeKind.Loupe) {
                if (desc.usesUnmatchedAlpha) ctx.unmatchedAlphaProvider(rawNode.id) else 1f
            } else if (eval.isEffectivelyHidden) {
                0f
            } else {
                eval.layerState.alpha
            }
            nodeAlpha * layerAlpha.coerceIn(0f, 1f)
        }

    // A node that is or holds a particles system, repeat copies or a glass loupe fades without cutting
    // what it draws outside its frame.
    val fadesUnbounded = remember(settledNode, rawNode) {
        containsParticles(settledNode) || containsRepeater(rawNode) || containsRepeater(settledNode) || containsGlassLoupe(settledNode)
    }
    // What the node draws past its frame (a centred stroke, a line head) stays in the offscreen
    // buffer that a translucent or filtered layer draws into.
    val overflow = remember(settledNode, rawNode) { NodeVisualOverflow.acrossBuilds(rawNode, settledNode) }

    // Apply node-level transform (`offset + motionPath + dragPreview`, `rotation`, `scale`, `opacity`).
    if (desc.settledHasNodeTransform || desc.hasBeatChangeBuild || dragPreview != null) {
        nodeModifier = nodeModifier.graphicsLayer {
            val eval = evalProvider()
            val liveNode = eval.resolvedNode
            val previewDelta: DpOffset = dragPreview?.offsetFor(rawNode.id) ?: DpOffset.Zero
            translationX = (liveNode.offset?.x ?: 0.0).toFloat() + eval.motionPathDelta.x + eval.placeFraction.x + previewDelta.x.toPx()
            translationY = (liveNode.offset?.y ?: 0.0).toFloat() + eval.motionPathDelta.y + eval.placeFraction.y + previewDelta.y.toPx()
            rotationZ = liveNode.rotation.toFloat()
            scaleX = (liveNode.scale?.scaleX ?: 1.0).toFloat()
            scaleY = (liveNode.scale?.scaleY ?: 1.0).toFloat()
            transformOrigin = liveNode.origin?.let { TransformOrigin(it.x.toFloat(), it.y.toFloat()) } ?: TransformOrigin.Center
            // A hidden node keeps alpha 0 here, so the PDF text layer and the slide checks leave out its text.
            alpha = if (fadesUnbounded && liveNode.opacity > 0.0) 1f else liveNode.opacity.toFloat().coerceIn(0f, 1f)
            overflow.applyTo(this)
        }.unboundedFade(fadesUnbounded) { evalProvider().resolvedNode.opacity.toFloat() }
    }

    // Connectors and loupes point at the node inside its own transform, where it is drawn, and
    // outside its build effects, which move its ink.
    nodeModifier = nodeModifier.then(anchorMod)
    if (!isGhost) nodeModifier = nodeModifier.decorateLoupeTarget(ctx.loupeTargets, rawNode.id)

    // A mark maps its text's glyphs into these coordinates. They sit inside the node's own transform,
    // which the mark undoes to stay on its text, and outside its build effects, which move the ink.
    val markFrame = if (settledNode.kind == NodeKind.Mark) remember(rawNode.id) { arrayOfNulls<LayoutCoordinates>(1) } else null
    if (markFrame != null) nodeModifier = nodeModifier.onPlaced { markFrame[0] = it }
    if (pick != null) nodeModifier = nodeModifier.then(pick.transformedModifier)

    // Apply Layer-tier build effect state (`eval.layerState`); for `loupe` containers, builds drive
    // the magnifier lens (`loupeProgress`) rather than hiding the wrapped stage children.
    if (settledNode.kind != NodeKind.Loupe) {
        nodeModifier = if (desc.isAnimatedOnSegment) {
            nodeModifier.applyDocumentLayerState(fadesUnbounded, overflow) { evalProvider().layerState }
        } else {
            val layer = staticLayer
                ?: evalCache?.peekStaticLayer(desc, ctx, density.density)
                ?: Snapshot.withoutReadObservation { evalProvider().layerState }
            if (layer.isIdentity) nodeModifier else nodeModifier.applyDocumentLayerState(layer, fadesUnbounded, overflow)
        }
    } else if (desc.usesUnmatchedAlpha) {
        nodeModifier = nodeModifier.graphicsLayer {
            alpha = ctx.unmatchedAlphaProvider(rawNode.id).coerceIn(0f, 1f)
        }
    }
    if (pick != null) nodeModifier = nodeModifier.then(pick.drawnModifier)

    // Draw the node's `repeat` copies (and repeater preset motion) behind its content. The spec is the
    // one resolved at the settled beat, never the raw node's: a `change` can add a repeat or clear it
    // with `null`, and a cleared repeat draws no copies. During the transition between two beats, in
    // either direction, the settled beat is the earlier one, so the copies show its state.
    if (settledNode.kind != NodeKind.Loupe && (usesRepeater(rawNode) || settledNode.repeat != null)) {
        val staticMotion = if (desc.isAnimatedOnSegment) null else Snapshot.withoutReadObservation { evalProvider().layerState.repeat }
        nodeModifier = nodeModifier.documentRepeat(settledNode.repeat, ctx.colorResolver) {
            if (desc.isAnimatedOnSegment) evalProvider().layerState.repeat else staticMotion
        }
    }

    // Apply Content-tier SkSL shader effect if active.
    // A loupe never gets one here: its builds move only the lens (DocumentLoupeContainer).
    if (desc.canHaveContentEffect) {
        val contentInk = remember { ContentEffectInk() }
        nodeModifier = nodeModifier.applyDocumentContentEffect(
            effectProvider = { evalProvider().contentEffect },
            reducedMotion = ctx.reducedMotion,
            ink = contentInk,
            overflow = overflow,
        )
    }

    // Dispatch payload by NodeKind; ghost subtrees isolate CompositionLocals so nested
    // code/review/anchor/inspection consumers never emit duplicate tags or observations.
    @Composable
    fun DispatchPayload() {
        when (settledNode.kind) {
            NodeKind.Stack -> DocumentStackContainer(
                rawNode = rawNode,
                container = settledNode.stack!!,
                desc = desc,
                evalProvider = evalProvider,
                ctx = nodeCtx,
                parentAlreadyFading = parentAlreadyFading,
                modifier = nodeModifier,
            )
            NodeKind.Row -> DocumentFlowContainer(
                rawNode = rawNode,
                container = settledNode.row!!,
                isRow = true,
                desc = desc,
                evalProvider = evalProvider,
                ctx = nodeCtx,
                parentAlreadyFading = parentAlreadyFading,
                modifier = nodeModifier,
            )
            NodeKind.Column -> DocumentFlowContainer(
                rawNode = rawNode,
                container = settledNode.column!!,
                isRow = false,
                desc = desc,
                evalProvider = evalProvider,
                ctx = nodeCtx,
                parentAlreadyFading = parentAlreadyFading,
                modifier = nodeModifier,
            )
            NodeKind.Loupe -> DocumentLoupeContainer(
                rawNode = rawNode,
                loupe = settledNode.loupe!!,
                desc = desc,
                evalProvider = evalProvider,
                ctx = nodeCtx,
                parentAlreadyFading = parentAlreadyFading,
                modifier = nodeModifier,
            )
            NodeKind.Text -> {
                val settledText = settledNode.text ?: return
                val renderStateLambda = remember(evalProvider, settledText) {
                    { evalProvider().textState ?: DocumentTextRenderState.Rest(settledText) }
                }
                val surfaceProvider: (() -> SurfaceSpec?)? = if (desc.hasBeatChangeBuild) {
                    remember(evalProvider) { { evalProvider().resolvedNode.text?.surface } }
                } else {
                    null
                }
                val maxWidthPxProvider: (() -> Int)? = if (desc.hasBeatChangeBuild) {
                    remember(evalProvider, maxWidthPx) { { evalProvider().resolvedNode.textMaxWidthPx(maxWidthPx) } }
                } else {
                    null
                }
                ProvideTextGlyphSink(rawNode.id, ctx.slide, reportLayoutForEditing = true, anchorIds = ctx.markAnchorIds, motion = motion.readWithEffects) {
                CompositionLocalProvider(LocalLookaheadTextMetricsHolder provides textMetricsHolder) {
                    DocumentTextPayloadView(
                        renderState = renderStateLambda,
                        surface = settledText.surface,
                        document = ctx.document,
                        theme = ctx.theme,
                        colorResolver = ctx.colorResolver,
                        fontResolverHandle = ctx.fontResolverHandle,
                        density = density,
                        reducedMotion = ctx.reducedMotion,
                        deckId = ctx.document.id,
                        assetsRootDir = ctx.config.assetsRootDir,
                        maxWidthPx = settledNode.textMaxWidthPx(maxWidthPx),
                        modifier = nodeModifier,
                        surfaceProvider = surfaceProvider,
                        maxWidthPxProvider = maxWidthPxProvider,
                        // A change build can change the alignment or turn the area into a box, so read it live.
                        verticalAlign = if (desc.hasBeatChangeBuild) {
                            remember(evalProvider) { liveTextVerticalAlignment { evalProvider().resolvedNode.text } }
                        } else {
                            settledText.textAreaVerticalAlignment()
                        },
                        autofitHeight = settledNode.autofitFrameHeight,
                        // A change build can change the frame height, so fit the text to the live frame.
                        autofitHeightProvider = if (desc.hasBeatChangeBuild) {
                            remember(evalProvider) { { evalProvider().resolvedNode.autofitFrameHeight } }
                        } else {
                            null
                        },
                        surfaceAlphaProvider = if (desc.surfaceFollowsPieces) remember(evalProvider) { { evalProvider().surfaceAlpha } } else null,
                    )
                }
                }
            }
            NodeKind.Code -> {
                WarpCodeAdapter(
                    rawNode = rawNode,
                    resolvedNode = settledNode,
                    slide = ctx.slide,
                    frameTransition = ctx.frameTransition,
                    segmentPlan = ctx.segmentPlan,
                    theme = ctx.theme,
                    colorResolver = ctx.colorResolver,
                    reducedMotion = ctx.reducedMotion,
                    modifier = nodeModifier,
                    fontResolverHandle = ctx.fontResolverHandle,
                    resolvedNodeProvider = if (desc.hasBeatChangeBuild) ({ evalProvider().resolvedNode }) else null,
                    contentExtent = contentExtent,
                )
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
                    modifier = nodeModifier,
                    shapeReferenceSize = null,
                    payloadProvider = if (desc.hasBeatChangeBuild) ({ evalProvider().resolvedNode.shape ?: settledShape }) else null,
                    pathTrimProvider = if (desc.canHavePathTrim) ({ evalProvider().pathTrim }) else null,
                    shapeReferenceSizeProvider = { evalProvider().shapeReferenceSize },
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
                    modifier = nodeModifier,
                    playback = documentImagePlayback(nodeCtx, rawNode, img, changes = desc.hasBeatChangeBuild),
                    payloadProvider = if (desc.hasBeatChangeBuild) ({ evalProvider().resolvedNode.image ?: img }) else null,
                    colorResolver = ctx.colorResolver,
                )
            }
            NodeKind.Connector -> {
                val settledConn = ctx.connectorPayload(settledNode.connector!!)
                // Draws read the segment and not the clock, so a line that stays is not drawn again on every frame.
                val segment = remember(ctx.clockProvider) { derivedStateOf { ctx.clockProvider().segment } }
                DocumentConnectorPayloadView(
                    payload = settledConn,
                    colorResolver = ctx.colorResolver,
                    density = density,
                    pathTrim = null,
                    modifier = nodeModifier,
                    pathTrimProvider = if (desc.canHavePathTrim) ({ evalProvider().pathTrim }) else null,
                    payloadProvider = if (desc.hasBeatChangeBuild) {
                        { evalProvider().resolvedNode.connector?.let { ctx.connectorPayload(it) } ?: settledConn }
                    } else {
                        null
                    },
                    elementId = rawNode.id.takeUnless { isGhost },
                    restDirections = {
                        ctx.slideNodes?.let { stepRestDirections(ctx.slide.copy(nodes = it.value), rawNode, segment.value, ctx.lookaheadStore) }
                    },
                )
            }
            NodeKind.Specimen -> {
                val settledSpec = settledNode.specimen!!
                val hasSpecimenParamChange = desc.hasBeatChangeBuild &&
                    rawNode.builds.any { it is Build.Change && it.set.containsKey("specimen") }
                DocumentSpecimenPayloadView(
                    nodeId = rawNode.id,
                    interactive = settledNode.interactive,
                    payload = settledSpec,
                    fromParams = settledSpec.params,
                    toParams = null,
                    paramProgress = 1f,
                    trackProgress = { 0f },
                    ctx = nodeCtx,
                    modifier = nodeModifier,
                    clockProvider = ctx.clockProvider,
                    evalParamProvider = if (hasSpecimenParamChange) {
                        {
                            val eval = evalProvider()
                            Triple(eval.specimenFromParams, eval.specimenToParams, eval.specimenParamProgress)
                        }
                    } else {
                        null
                    },
                    trackProgressProvider = { evalProvider().specimenTrackProgress },
                )
            }
            NodeKind.Particles -> DocumentParticlesPayloadView(
                rawNode = rawNode,
                resolvedNode = settledNode,
                payload = settledNode.particles!!,
                ctx = nodeCtx,
                modifier = nodeModifier,
            )
            NodeKind.Zoom -> DocumentZoomPayloadView(payload = settledNode.zoom!!, ctx = nodeCtx, modifier = nodeModifier)
            NodeKind.Chart -> DocumentChartPayloadView(rawNode = rawNode, payload = settledNode.chart!!, ctx = nodeCtx, modifier = nodeModifier)
            NodeKind.Table -> {
                val settledTable = settledNode.table!!
                DocumentTablePayloadView(
                    rawNode = rawNode,
                    payload = settledTable,
                    ctx = nodeCtx,
                    modifier = nodeModifier,
                    payloadProvider = if (desc.hasBeatChangeBuild) ({ evalProvider().resolvedNode.table ?: settledTable }) else null,
                    resolvedNodeProvider = remember(evalProvider) { { evalProvider().resolvedNode } },
                )
            }
            NodeKind.Mark -> {
                val settledMark = settledNode.mark!!
                DocumentMarkPayloadView(
                    payload = settledMark,
                    colorResolver = ctx.colorResolver,
                    modifier = nodeModifier,
                    pathTrimProvider = if (desc.canHavePathTrim) ({ evalProvider().pathTrim }) else null,
                    payloadProvider = if (desc.hasBeatChangeBuild) ({ evalProvider().resolvedNode.mark ?: settledMark }) else null,
                    frameTick = { ctx.clockProvider() },
                    place = markPlace,
                    frameProvider = markFrame?.let { holder -> { holder[0] } },
                )
            }
            null -> Unit
        }
    }

    if (isGhost) {
        CompositionLocalProvider(
            LocalIsGhostSubtree provides true,
            LocalStageInspectionRegistry provides null,
            LocalStageAnchorRegistry provides null,
            LocalReviewStageBridge provides null,
            LocalWarpSegmentObserver provides null,
            LocalWarpTimingObserver provides null,
        ) {
            DispatchPayload()
        }
    } else {
        DispatchPayload()
    }
}

package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.isWidthlessTextBox
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.EffectTier
import dev.sebastiano.ciacola.effects.v2.LayerState
import kotlin.math.hypot
import kotlin.math.roundToInt

@Immutable
internal data class StructuralNodeDescriptor(
    val rawNode: NodeSpec,
    val settledNode: NodeSpec,
    val isGhostChild: Boolean,
    val childFading: Boolean,
    val usesUnmatchedAlpha: Boolean,
    val hasBeatChangeBuild: Boolean,
    val hasBeatChangeWeight: Boolean = false,
    val isAnimatedOnSegment: Boolean,
    val canHaveContentEffect: Boolean,
    val canHavePathTrim: Boolean,
    val nodeCanDeliverChildren: Boolean,
    val settledMaxWidthPx: Int,
    val settledHasNodeTransform: Boolean,
    /** An enter or exit by pieces plays on this segment, so the node's surface fades with them. */
    val surfaceFollowsPieces: Boolean = false,
    /** The node's own content effect can play together with one from its container (see [documentContentEffects]). */
    val stacksContentEffects: Boolean = false,
)

internal fun isContentTierBuild(build: Build): Boolean {
    val effectId = when (build) {
        is Build.Enter -> build.effect
        is Build.Exit -> build.effect
        is Build.Emphasis -> build.effect
        is Build.Change, is Build.Playback, is Build.Sim -> return false
    }
    return BuildEffects.declarations[effectId]?.tier == EffectTier.Content
}

private fun isPathTierBuild(build: Build): Boolean {
    val effectId = when (build) {
        is Build.Enter -> build.effect
        is Build.Exit -> build.effect
        is Build.Emphasis -> build.effect
        is Build.Change, is Build.Playback, is Build.Sim -> return false
    }
    return BuildEffects.declarations[effectId]?.tier == EffectTier.Path
}

internal fun isChildDeliveryBuild(build: Build): Boolean = when (build) {
    is Build.Enter -> build.by == DeliveryBy.Child
    is Build.Exit -> build.by == DeliveryBy.Child
    is Build.Emphasis -> build.by == DeliveryBy.Child
    is Build.Change, is Build.Playback, is Build.Sim -> false
}

@Composable
internal fun rememberStructuralNodeDescriptors(
    children: List<NodeSpec>,
    ctx: DocumentNodeRenderContext,
    parentAlreadyFading: Boolean,
    parentCanDeliverChildren: Boolean,
): List<StructuralNodeDescriptor> {
    val lastBeat = ctx.slide.beats.lastIndex.coerceAtLeast(0)
    val beatCtx = remember(ctx.slide.id, ctx.structuralClock.segment, lastBeat) {
        resolveSlideBeatsForClock(ctx.slide, ctx.structuralClock, lastBeat)
    }
    val settledBeat = if (beatCtx.isRestingOnSlide) beatCtx.toBeat else beatCtx.fromBeat
    val isPreEntrance = ctx.slide.settledFromBeat == null &&
        ((ctx.structuralClock.segment as? DocSegment.AtStart)?.slideId == ctx.slide.id ||
            (ctx.structuralClock.segment as? DocSegment.Cross)?.toSlideId == ctx.slide.id)
    val stageWidthPx = ctx.stageSize.width.roundToInt()
    // An edit to one child builds a new child list. Siblings whose descriptor did not change keep
    // the same object, so they skip recomposition and keep their evaluation cache.
    val previousById = remember { HashMap<String, StructuralNodeDescriptor>() }

    val fresh = remember(
        children,
        ctx.slide.id,
        settledBeat,
        beatCtx.activeBuildBeat,
        beatCtx.isRestingOnSlide,
        isPreEntrance,
        ctx.isGhostSubtree,
        ctx.suppressedNodeIds,
        ctx.unmatchedFadingNodeIds,
        parentAlreadyFading,
        parentCanDeliverChildren,
        ctx.hasPotentialHeldLoop,
        ctx.reducedMotion,
        stageWidthPx,
        ctx.resolveNodeAtBeat,
    ) {
        val activeBeat = beatCtx.activeBuildBeat
        children.map { rawChild ->
            val rawId = rawChild.id
            val settledNode = ctx.resolveNodeAtBeat(rawChild, settledBeat)
            val isGhostChild = ctx.isGhostSubtree || rawId in ctx.suppressedNodeIds
            val isUnmatchedFading = rawId in ctx.unmatchedFadingNodeIds
            val childFading = parentAlreadyFading || (!isGhostChild && isUnmatchedFading)
            val usesUnmatchedAlpha = !isGhostChild && !parentAlreadyFading && isUnmatchedFading

            val hasBeatChangeBuild = !beatCtx.isRestingOnSlide && activeBeat != null &&
                rawChild.builds.any { it is Build.Change && it.beat == activeBeat }
            val hasBeatChangeWeight = hasBeatChangeBuild &&
                rawChild.builds.any { it is Build.Change && it.beat == activeBeat && "weight" in it.set }
            val hasBeatNonChangeBuild = !beatCtx.isRestingOnSlide && activeBeat != null &&
                rawChild.builds.any {
                    it.beat == activeBeat && (it is Build.Enter || it is Build.Exit || it is Build.Emphasis)
                }
            val hasRestingLoop = beatCtx.isRestingOnSlide && ctx.hasPotentialHeldLoop && !ctx.reducedMotion &&
                rawChild.builds.any { it is Build.Emphasis && it.beat == settledBeat && it.repeat == BuildRepeat.Loop }
            val isSpecimenAnimated = rawChild.kind == NodeKind.Specimen &&
                (!beatCtx.isRestingOnSlide || isPreEntrance)

            val isAnimatedOnSegment = hasBeatChangeBuild ||
                hasBeatNonChangeBuild ||
                parentCanDeliverChildren ||
                usesUnmatchedAlpha ||
                hasRestingLoop ||
                isSpecimenAnimated

            // The builds of a loupe move only its lens, so no effect plays on the node or on its children.
            val isLoupe = rawChild.kind == NodeKind.Loupe
            val hasOwnContentEffect = !isLoupe && ((!beatCtx.isRestingOnSlide && activeBeat != null &&
                rawChild.builds.any { it.beat == activeBeat && isContentTierBuild(it) }) ||
                (hasRestingLoop && rawChild.builds.any { it is Build.Emphasis && it.beat == settledBeat && it.repeat == BuildRepeat.Loop && isContentTierBuild(it) }))
            val canHaveContentEffect = hasOwnContentEffect || (!isLoupe && parentCanDeliverChildren)

            val canDrawPath = rawChild.kind == NodeKind.Shape || rawChild.kind == NodeKind.Connector || rawChild.kind == NodeKind.Mark ||
                settledNode.kind == NodeKind.Shape || settledNode.kind == NodeKind.Connector
            val canHavePathTrim = canDrawPath && (
                (isPreEntrance && rawChild.builds.any { it is Build.Enter && it.beat == 0 && (it.effect == BuildEffects.LINE_DRAW || it.effect == BuildEffects.DRAW) }) ||
                    (!beatCtx.isRestingOnSlide && activeBeat != null && rawChild.builds.any { it.beat == activeBeat && isPathTierBuild(it) })
                )

            val nodeCanDeliverChildren = !isLoupe && rawChild.children.isNotEmpty() && (
                (!beatCtx.isRestingOnSlide && activeBeat != null && rawChild.builds.any { it.beat == activeBeat && isChildDeliveryBuild(it) }) ||
                    (hasRestingLoop && rawChild.builds.any { it is Build.Emphasis && it.beat == settledBeat && it.repeat == BuildRepeat.Loop && isChildDeliveryBuild(it) })
                )

            val surfaceFollowsPieces = !beatCtx.isRestingOnSlide && activeBeat != null &&
                rawChild.builds.any { it.beat == activeBeat && playsSurfaceByPieces(rawChild, it) }

            val settledHasNodeTransform = (settledNode.offset?.x ?: 0.0) != 0.0 ||
                (settledNode.offset?.y ?: 0.0) != 0.0 ||
                settledNode.rotation != 0.0 ||
                (settledNode.scale?.scaleX ?: 1.0) != 1.0 ||
                (settledNode.scale?.scaleY ?: 1.0) != 1.0 ||
                settledNode.opacity < 0.9999

            StructuralNodeDescriptor(
                rawNode = rawChild,
                settledNode = settledNode,
                isGhostChild = isGhostChild,
                childFading = childFading,
                usesUnmatchedAlpha = usesUnmatchedAlpha,
                hasBeatChangeBuild = hasBeatChangeBuild,
                hasBeatChangeWeight = hasBeatChangeWeight,
                isAnimatedOnSegment = isAnimatedOnSegment,
                canHaveContentEffect = canHaveContentEffect,
                canHavePathTrim = canHavePathTrim,
                nodeCanDeliverChildren = nodeCanDeliverChildren,
                settledMaxWidthPx = resolveStackChildMaxWidthPx(settledNode, stageWidthPx),
                settledHasNodeTransform = settledHasNodeTransform,
                surfaceFollowsPieces = surfaceFollowsPieces,
                stacksContentEffects = hasOwnContentEffect && parentCanDeliverChildren,
            )
        }
    }
    return remember(fresh) {
        val reused = fresh.map { desc -> previousById[desc.rawNode.id]?.takeIf { it == desc } ?: desc }
        previousById.clear()
        for (desc in reused) previousById[desc.rawNode.id] = desc
        reused
    }
}

/**
 * Per-node lazy evaluation cache ensuring [DocumentMotionEvaluator.evaluateNode] executes strictly
 * inside layout/draw/`graphicsLayer` scopes and at most once per `(clock, heldLoop, inheritedDelivery)`.
 */
internal class NodeEvalCache(
    private var desc: StructuralNodeDescriptor,
    private var ctx: DocumentNodeRenderContext,
    private var densityValue: Float,
    private var inheritedDeliveriesProvider: (() -> Map<String, ChildDeliveryOverride>)?,
    val placedByFrame: Boolean = true,
) {
    private var settledEval: EvaluatedNodeFrame? = null
    private var lastClock: DeckClock? = null
    private var lastHeldLoop: HeldLoop? = null
    private var lastInherited: ChildDeliveryOverride? = null
    private var lastUnmatchedAlpha: Float = 1f
    private var lastPlace: ContainerPlace? = null
    private var lastEval: EvaluatedNodeFrame? = null

    /** The stack that places the node, once a build takes the node from or to an alignment. */
    var stackPlaces: StackPlaces? by mutableStateOf(null)

    /** The last [evaluateNear] before and after now. */
    private val nearEvals = arrayOfNulls<NearEval>(2)
    private val updateVersion = mutableIntStateOf(0)

    /** Commits updated structural inputs strictly after composition succeeds (speculation-safe). */
    fun commit(
        desc: StructuralNodeDescriptor,
        ctx: DocumentNodeRenderContext,
        densityValue: Float,
        inheritedDeliveriesProvider: (() -> Map<String, ChildDeliveryOverride>)?,
    ) {
        val same = this.desc === desc &&
            this.ctx == ctx &&
            this.densityValue == densityValue &&
            this.inheritedDeliveriesProvider === inheritedDeliveriesProvider
        if (!same) {
            this.desc = desc
            this.ctx = ctx
            this.densityValue = densityValue
            this.inheritedDeliveriesProvider = inheritedDeliveriesProvider
            settledEval = null
            lastClock = null
            lastEval = null
            nearEvals.fill(null)
            updateVersion.intValue += 1
        }
    }

    /** Pure composition-time lookup for non-animated nodes that never subscribes to [updateVersion]. */
    fun peekStaticLayer(
        targetDesc: StructuralNodeDescriptor,
        targetCtx: DocumentNodeRenderContext,
        targetDensity: Float,
    ): LayerState {
        val cached = settledEval
        if (cached != null && desc === targetDesc && ctx == targetCtx && densityValue == targetDensity) {
            return cached.layerState
        }
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = targetDesc.rawNode,
            slide = targetCtx.slide,
            clock = targetCtx.structuralClock,
            segmentPlan = targetCtx.segmentPlan,
            stageSize = targetCtx.stageSize,
            densityValue = targetDensity,
            colorResolver = targetCtx.colorResolver,
            reducedMotion = targetCtx.reducedMotion,
            specimenDecl = targetDesc.settledNode.specimen?.ref?.let { targetCtx.config.specimens.find(it) },
            inheritedDelivery = null,
            magicMoveUnmatchedAlpha = 1f,
            incomingTransition = targetCtx.incomingTransition,
            resolveNodeAtBeat = targetCtx.resolveNodeAtBeat,
            resolveNodeAfterBuild = targetCtx.resolveNodeAfterBuild,
            heldLoop = null,
        ).layerState
    }

    val evaluate: () -> EvaluatedNodeFrame = {
        @Suppress("UNUSED_VARIABLE")
        val ver = updateVersion.intValue
        val d = desc
        if (!d.isAnimatedOnSegment) {
            settledEval ?: evaluateNow(ctx.structuralClock, null, null, 1f, null).also {
                settledEval = it
            }
        } else {
            val clk = ctx.clockProvider()
            val held = if (ctx.hasPotentialHeldLoop) ctx.heldLoopProvider() else null
            val inherited = inheritedDeliveriesProvider?.invoke()?.get(d.rawNode.id)
            val ua = if (d.usesUnmatchedAlpha) ctx.unmatchedAlphaProvider(d.rawNode.id) else 1f
            val place = containerPlace()
            val cached = lastEval
            if (cached != null &&
                lastClock == clk &&
                lastHeldLoop == held &&
                lastInherited == inherited &&
                lastUnmatchedAlpha == ua &&
                lastPlace == place
            ) {
                cached
            } else {
                evaluateNow(clk, held, inherited, ua, place).also {
                    lastClock = clk
                    lastHeldLoop = held
                    lastInherited = inherited
                    lastUnmatchedAlpha = ua
                    lastPlace = place
                    lastEval = it
                }
            }
        }
    }

    /**
     * The node [offsetMs] before or after now, inside the same segment (see [DeckClock.near]). Only its
     * place is right: it leaves out the fade of an element without a partner in a Magic Move. The containers
     * stay as they are now, as in [lengthOnStage].
     */
    fun evaluateNear(offsetMs: Float): EvaluatedNodeFrame {
        val now = evaluate()
        val d = desc
        if (!d.isAnimatedOnSegment) return now
        val clk = ctx.clockProvider().near(offsetMs)
        val held = if (ctx.hasPotentialHeldLoop) ctx.heldLoopProvider()?.near(offsetMs) else null
        val inherited = inheritedDeliveriesProvider?.let { current ->
            val near = ctx.containerMotion?.evalCache?.evaluateNear(offsetMs)?.childDeliveries ?: current()
            near[d.rawNode.id]
        }
        val place = containerPlace()
        val slot = if (offsetMs < 0f) 0 else 1
        nearEvals[slot]?.takeIf { it.clock == clk && it.heldLoop == held && it.inherited == inherited && it.place == place }?.let { return it.eval }
        return evaluateNow(clk, held, inherited, 1f, place).also { nearEvals[slot] = NearEval(clk, held, inherited, place, it) }
    }

    /** Where the container is, read only for a node that goes over the edge of the slide. */
    private fun containerPlace(): ContainerPlace? {
        val container = ctx.containerMotion ?: return null
        return if (desc.rawNode.builds.any { it.crossesStageEdge() }) container.contentPlace() else null
    }

    /** How long a way in the node's parent is on the slide, with all containers as they are now. */
    fun lengthOnStage(x: Double, y: Double): Double {
        val way = ctx.containerMotion?.wayOnStage(x, y) ?: return hypot(x, y)
        return hypot(way.x, way.y)
    }

    private class NearEval(
        val clock: DeckClock,
        val heldLoop: HeldLoop?,
        val inherited: ChildDeliveryOverride?,
        val place: ContainerPlace?,
        val eval: EvaluatedNodeFrame,
    )

    private fun evaluateNow(
        clock: DeckClock,
        heldLoop: HeldLoop?,
        inherited: ChildDeliveryOverride?,
        unmatchedAlpha: Float,
        containerPlace: ContainerPlace?,
    ): EvaluatedNodeFrame = DocumentMotionEvaluator.evaluateNode(
        rawNode = desc.rawNode,
        slide = ctx.slide,
        clock = clock,
        segmentPlan = ctx.segmentPlan,
        stageSize = ctx.stageSize,
        densityValue = densityValue,
        colorResolver = ctx.colorResolver,
        reducedMotion = ctx.reducedMotion,
        specimenDecl = desc.settledNode.specimen?.ref?.let { ctx.config.specimens.find(it) },
        inheritedDelivery = inherited,
        magicMoveUnmatchedAlpha = unmatchedAlpha,
        incomingTransition = ctx.incomingTransition,
        resolveNodeAtBeat = ctx.resolveNodeAtBeat,
        resolveNodeAfterBuild = ctx.resolveNodeAfterBuild,
        heldLoop = heldLoop,
        placedByFrame = placedByFrame,
        containerPlace = containerPlace,
    )
}



internal fun resolveStackChildMaxWidthPx(node: NodeSpec, parentWidthPx: Int): Int {
    val f = node.frame
    val fw = f?.w
    val fx = f?.x
    if (fw != null) return fw.roundToInt().coerceAtLeast(1)
    // A text box without a width is one line as wide as its text, so the parent does not wrap it.
    if (node.isWidthlessTextBox) return Int.MAX_VALUE
    if (fx != null) return (parentWidthPx - fx.roundToInt()).coerceAtLeast(1)
    return parentWidthPx
}

/**
 * The width a text node wraps at: its `frame.w`, else unbounded for a text box without a width,
 * else [fallbackPx] from the parent.
 */
internal fun NodeSpec.textMaxWidthPx(fallbackPx: Int): Int =
    frame?.w?.roundToInt() ?: if (isWidthlessTextBox) Int.MAX_VALUE else fallbackPx

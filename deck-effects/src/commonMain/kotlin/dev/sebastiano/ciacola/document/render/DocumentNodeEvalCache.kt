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
@Immutable
internal data class StructuralNodeDescriptor(
    val rawNode: NodeSpec,
    val settledNode: NodeSpec,
    val isGhostChild: Boolean,
    val childFading: Boolean,
    val usesUnmatchedAlpha: Boolean,
    val hasBeatChangeBuild: Boolean,
    val isAnimatedOnSegment: Boolean,
    val canHaveContentEffect: Boolean,
    val canHavePathTrim: Boolean,
    val nodeCanDeliverChildren: Boolean,
    val settledMaxWidthPx: Int,
    val settledHasNodeTransform: Boolean,
)

private fun isContentTierBuild(build: Build): Boolean {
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

private fun isChildDeliveryBuild(build: Build): Boolean = when (build) {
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
        DocumentMotionEvaluator.resolveSlideBeatsForClock(ctx.slide, ctx.structuralClock, lastBeat)
    }
    val settledBeat = if (beatCtx.isRestingOnSlide) beatCtx.toBeat else beatCtx.fromBeat
    val isPreEntrance = ctx.slide.settledFromBeat == null &&
        ((ctx.structuralClock.segment as? DocSegment.AtStart)?.slideId == ctx.slide.id ||
            (ctx.structuralClock.segment as? DocSegment.Cross)?.toSlideId == ctx.slide.id)
    val stageWidthPx = ctx.stageSize.width.roundToInt()

    return remember(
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

            val canHaveContentEffect = (!beatCtx.isRestingOnSlide && activeBeat != null &&
                rawChild.builds.any { it.beat == activeBeat && isContentTierBuild(it) }) ||
                (hasRestingLoop && rawChild.builds.any { it is Build.Emphasis && it.beat == settledBeat && it.repeat == BuildRepeat.Loop && isContentTierBuild(it) }) ||
                parentCanDeliverChildren

            val canDrawPath = rawChild.kind == NodeKind.Shape || rawChild.kind == NodeKind.Connector ||
                settledNode.kind == NodeKind.Shape || settledNode.kind == NodeKind.Connector
            val canHavePathTrim = canDrawPath && (
                (isPreEntrance && rawChild.builds.any { it is Build.Enter && it.beat == 0 && it.effect == BuildEffects.LINE_DRAW }) ||
                    (!beatCtx.isRestingOnSlide && activeBeat != null && rawChild.builds.any { it.beat == activeBeat && isPathTierBuild(it) })
                )

            val nodeCanDeliverChildren = rawChild.children.isNotEmpty() && (
                (!beatCtx.isRestingOnSlide && activeBeat != null && rawChild.builds.any { it.beat == activeBeat && isChildDeliveryBuild(it) }) ||
                    (hasRestingLoop && rawChild.builds.any { it is Build.Emphasis && it.beat == settledBeat && it.repeat == BuildRepeat.Loop && isChildDeliveryBuild(it) })
                )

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
                isAnimatedOnSegment = isAnimatedOnSegment,
                canHaveContentEffect = canHaveContentEffect,
                canHavePathTrim = canHavePathTrim,
                nodeCanDeliverChildren = nodeCanDeliverChildren,
                settledMaxWidthPx = resolveStackChildMaxWidthPx(settledNode, stageWidthPx),
                settledHasNodeTransform = settledHasNodeTransform,
            )
        }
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
) {
    private var settledEval: EvaluatedNodeFrame? = null
    private var lastClock: DeckClock? = null
    private var lastHeldLoop: HeldLoop? = null
    private var lastInherited: ChildDeliveryOverride? = null
    private var lastUnmatchedAlpha: Float = 1f
    private var lastEval: EvaluatedNodeFrame? = null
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
            specimenDecl = targetDesc.rawNode.specimen?.ref?.let { targetCtx.config.specimens.find(it) },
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
            settledEval ?: evaluateNow(ctx.structuralClock, null, null, 1f).also {
                settledEval = it
            }
        } else {
            val clk = ctx.clockProvider()
            val held = if (ctx.hasPotentialHeldLoop) ctx.heldLoopProvider() else null
            val inherited = inheritedDeliveriesProvider?.invoke()?.get(d.rawNode.id)
            val ua = if (d.usesUnmatchedAlpha) ctx.unmatchedAlphaProvider(d.rawNode.id) else 1f
            val cached = lastEval
            if (cached != null &&
                lastClock == clk &&
                lastHeldLoop == held &&
                lastInherited == inherited &&
                lastUnmatchedAlpha == ua
            ) {
                cached
            } else {
                evaluateNow(clk, held, inherited, ua).also {
                    lastClock = clk
                    lastHeldLoop = held
                    lastInherited = inherited
                    lastUnmatchedAlpha = ua
                    lastEval = it
                }
            }
        }
    }

    private fun evaluateNow(
        clock: DeckClock,
        heldLoop: HeldLoop?,
        inherited: ChildDeliveryOverride?,
        unmatchedAlpha: Float,
    ): EvaluatedNodeFrame = DocumentMotionEvaluator.evaluateNode(
        rawNode = desc.rawNode,
        slide = ctx.slide,
        clock = clock,
        segmentPlan = ctx.segmentPlan,
        stageSize = ctx.stageSize,
        densityValue = densityValue,
        colorResolver = ctx.colorResolver,
        reducedMotion = ctx.reducedMotion,
        specimenDecl = desc.rawNode.specimen?.ref?.let { ctx.config.specimens.find(it) },
        inheritedDelivery = inherited,
        magicMoveUnmatchedAlpha = unmatchedAlpha,
        incomingTransition = ctx.incomingTransition,
        resolveNodeAtBeat = ctx.resolveNodeAtBeat,
        resolveNodeAfterBuild = ctx.resolveNodeAfterBuild,
        heldLoop = heldLoop,
    )
}



internal fun resolveStackChildMaxWidthPx(node: NodeSpec, parentWidthPx: Int): Int {
    val f = node.frame
    val fw = f?.w
    val fx = f?.x
    if (fw != null) return fw.roundToInt().coerceAtLeast(1)
    if (fx != null) return (parentWidthPx - fx.roundToInt()).coerceAtLeast(1)
    return parentWidthPx
}

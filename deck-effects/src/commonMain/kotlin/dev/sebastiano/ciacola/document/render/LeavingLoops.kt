package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SlideSpec

/**
 * In a Magic Move overlay: reads the loops of the slide it leaves, which go on from the hold before
 * the move. `null` when nothing loops.
 */
internal val LocalLeavingLoop = compositionLocalOf<(() -> HeldLoop?)?> { null }

/** In a Magic Move overlay: what the `by: child` loop of the leaving container around these nodes gives each of them. */
internal val LocalLeavingChildDeliveries = compositionLocalOf<(() -> Map<String, ChildDeliveryOverride>)?> { null }

/**
 * Whether [rawNode] plays a loop while its slide leaves in a Magic Move: its own one, or its
 * container's. [leavingLoopEffects] then draws its `repeat` copies, so the caller must not.
 */
@Composable
internal fun leavesWithLoop(rawNode: NodeSpec, restingBeat: Int, isFromSide: Boolean): Boolean {
    if (!isFromSide) return false
    if (!loopsAtBeat(rawNode, restingBeat) && LocalLeavingChildDeliveries.current == null) return false
    return LocalLeavingLoop.current != null
}

/**
 * Whether [node] must fade in a layer without bounds (see [unboundedFade]) while its slide leaves in a
 * Magic Move, because it or a node inside it plays a loop. A loop can draw past the frame, and a
 * translucent layer would cut it there. A node that is translucent on its slide is cut there too, so it
 * stays as it is.
 */
@Composable
internal fun leavingLoopFadesUnbounded(node: NodeSpec, rawNode: NodeSpec, restingBeat: Int, isFromSide: Boolean): Boolean {
    if (!isFromSide || LocalLeavingLoop.current == null || node.opacity < 0.9999) return false
    return remember(rawNode, restingBeat) { containsLoopAtBeat(rawNode, restingBeat) }
}

/** Evaluates the loop that [rawNode] leaves with, at most once per frame; `null` without one (see [leavesWithLoop]). */
@Composable
internal fun rememberLeavingLoop(
    rawNode: NodeSpec,
    slide: SlideSpec,
    restingBeat: Int,
    isFromSide: Boolean,
    ctx: DocumentNodeRenderContext,
): (() -> EvaluatedNodeFrame)? {
    if (!leavesWithLoop(rawNode, restingBeat, isFromSide)) return null
    val heldLoop = LocalLeavingLoop.current ?: return null
    val deliveries = LocalLeavingChildDeliveries.current
    val density = LocalDensity.current.density
    return remember(rawNode, slide, ctx, heldLoop, deliveries, density) {
        var lastHeld: HeldLoop? = null
        var lastInherited: ChildDeliveryOverride? = null
        var last: EvaluatedNodeFrame? = null
        val evaluate: () -> EvaluatedNodeFrame = {
            val held = heldLoop()
            val inherited = deliveries?.invoke()?.get(rawNode.id)
            val cached = last
            if (cached != null && lastHeld == held && lastInherited == inherited) {
                cached
            } else {
                DocumentMotionEvaluator.evaluateNode(
                    rawNode = rawNode,
                    slide = slide,
                    clock = ctx.structuralClock,
                    segmentPlan = SegmentPlan.Empty,
                    stageSize = ctx.stageSize,
                    densityValue = density,
                    colorResolver = ctx.colorResolver,
                    reducedMotion = ctx.reducedMotion,
                    inheritedDelivery = inherited,
                    resolveNodeAtBeat = ctx.resolveNodeAtBeat,
                    resolveNodeAfterBuild = ctx.resolveNodeAfterBuild,
                    heldLoop = held,
                ).also {
                    lastHeld = held
                    lastInherited = inherited
                    last = it
                }
            }
        }
        evaluate
    }
}

/** Draws [node] with its [loop], in the order its slide uses: the build layer, the `repeat` copies, the content effect. */
@Composable
internal fun Modifier.leavingLoopEffects(
    node: NodeSpec,
    rawNode: NodeSpec,
    restingBeat: Int,
    loop: () -> EvaluatedNodeFrame,
    ctx: DocumentNodeRenderContext,
): Modifier {
    // The builds of a loupe move only its lens.
    if (node.kind == NodeKind.Loupe) return this
    val fadesUnbounded = remember(node, rawNode) {
        containsParticles(node) || containsRepeater(rawNode) || containsRepeater(node) || containsGlassLoupe(node)
    }
    val overflow = ctx.textReach.let { text -> remember(node, rawNode, text) { NodeVisualOverflow.acrossBuilds(rawNode, node, text) } }
    var modifier = applyDocumentLayerState(fadesUnbounded, overflow) { loop().layerState }
    if (usesRepeater(rawNode) || node.repeat != null) {
        modifier = modifier.documentRepeat(node.repeat, ctx.colorResolver) { loop().layerState.repeat }
    }
    val inContainerLoop = LocalLeavingChildDeliveries.current != null
    val hasOwnContentEffect = rawNode.builds.any { it.beat == restingBeat && isContentTierBuild(it) }
    if (inContainerLoop || hasOwnContentEffect) {
        modifier = modifier.documentContentEffects(
            evalProvider = loop,
            stacksEffects = inContainerLoop && hasOwnContentEffect,
            reducedMotion = ctx.reducedMotion,
            ink = remember { ContentEffectInk() },
            overflow = overflow,
        )
    }
    return modifier
}

/** What the `by: child` loop of [rawNode] gives its children, or `null` when it has none. */
@Composable
internal fun leavingChildDeliveries(
    rawNode: NodeSpec,
    restingBeat: Int,
    loop: (() -> EvaluatedNodeFrame)?,
): (() -> Map<String, ChildDeliveryOverride>)? {
    if (loop == null || rawNode.kind == NodeKind.Loupe || rawNode.children.isEmpty()) return null
    if (rawNode.builds.none { it.beat == restingBeat && isChildDeliveryBuild(it) }) return null
    return remember(loop) { { loop().childDeliveries } }
}

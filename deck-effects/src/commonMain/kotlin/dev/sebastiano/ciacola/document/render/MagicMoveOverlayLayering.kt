package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec

/** The role of one entry in the Magic Move Root Transition Overlay. */
internal enum class OverlayLayerRole { Matched, Exiting, Entering }

/**
 * Stage bounds of a root node from its authored frame, or `null` when the frame is incomplete or
 * the node is rotated or scaled (the bounds are then unknown).
 */
internal fun overlayRootStageBounds(node: NodeSpec): Rect? {
    val f = node.frame ?: return null
    val x = f.x ?: return null
    val y = f.y ?: return null
    val w = f.w ?: return null
    val h = f.h ?: return null
    if (node.rotation != 0.0 || node.scale != null) return null
    val ox = node.offset?.x ?: 0.0
    val oy = node.offset?.y ?: 0.0
    return Rect((x + ox).toFloat(), (y + oy).toFloat(), (x + ox + w).toFloat(), (y + oy + h).toFloat())
}

/** The smallest box holding both [a] and [b]. */
internal fun overlayBoundsUnion(a: Rect, b: Rect): Rect =
    Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom))

/** Strict overlap of two bounds; unknown bounds (`null`) count as overlapping. */
internal fun overlayBoundsOverlap(a: Rect?, b: Rect?): Boolean {
    if (a == null || b == null) return true
    return a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
}

/**
 * Lowers each outgoing-only (exiting) entry below the lowest incoming-only (entering) entry that
 * overlaps it, so a fading outgoing node never draws on top of an incoming node it covers.
 *
 * The rule never moves an exiting entry below a matched entry that overlaps it at its source
 * position, because that would change the first frame of the transition. Matched and entering
 * entries keep the destination slide's order, so a moving node the destination draws last stays on
 * top.
 */
internal fun <E> lowerExitsBelowOverlappingEntrances(
    entries: List<E>,
    roleOf: (E) -> OverlayLayerRole,
    boundsOf: (E) -> Rect?,
): List<E> {
    val out = entries.toMutableList()
    for (exit in entries) {
        if (roleOf(exit) != OverlayLayerRole.Exiting) continue
        val idx = out.indexOf(exit)
        val exitBounds = boundsOf(exit)
        var target = -1
        for (i in 0 until idx) {
            val other = out[i]
            if (roleOf(other) == OverlayLayerRole.Entering && overlayBoundsOverlap(exitBounds, boundsOf(other))) {
                target = i
                break
            }
        }
        if (target < 0) continue
        for (i in target until idx) {
            val other = out[i]
            // Matched nodes and other exiting nodes it overlaps keep their source stacking.
            val isBarrier = roleOf(other) == OverlayLayerRole.Matched || roleOf(other) == OverlayLayerRole.Exiting
            if (isBarrier && overlayBoundsOverlap(exitBounds, boundsOf(other))) {
                target = i + 1
            }
        }
        if (target >= idx) continue
        out.removeAt(idx)
        out.add(target, exit)
    }
    return out
}

/**
 * How the two copies of an unmatched node that exists on both slides (same id, for example a
 * code panel) blend during a Magic Move.
 */
internal enum class CollidingCrossfade {
    /** Outgoing fades out (`1 - t`) while incoming fades in (`t`). */
    Dissolve,

    /**
     * Outgoing stays at full opacity under the incoming copy, which fades in on top. The incoming
     * copy has an opaque surface that covers the outgoing one, so the result is a true dissolve
     * between the two and the background never shows through.
     */
    HoldOutgoing,

    /** Both copies look the same: only the incoming copy draws, at full opacity. */
    Unchanged,
}

/**
 * Picks the [CollidingCrossfade] for an outgoing/incoming pair of the same unmatched node.
 * [isOpaqueFill] tells whether a surface fill paints fully opaque pixels.
 * [outgoingBelowIncoming] must be true for [CollidingCrossfade.HoldOutgoing].
 * [sameColorContext] tells whether both slides resolve colours the same way (same palette and
 * effective background); identical specs only look the same when it is true.
 * [sameStacking] tells whether the incoming copy sits on the same side of every overlapping
 * overlay entry as the outgoing copy (see [overlappingEntryBetween]); hiding the outgoing copy
 * would otherwise flip the visible stacking at once.
 */
internal fun collidingCrossfadeMode(
    exitNode: NodeSpec,
    enterNode: NodeSpec,
    outgoingBelowIncoming: Boolean,
    isOpaqueFill: (Fill) -> Boolean,
    sameColorContext: Boolean = true,
    sameStacking: Boolean = true,
): CollidingCrossfade {
    val identical = exitNode.copy(builds = emptyList()) == enterNode.copy(builds = emptyList())
    if (identical && sameColorContext && sameStacking) return CollidingCrossfade.Unchanged
    if (!outgoingBelowIncoming || enterNode.opacity < 1.0) return CollidingCrossfade.Dissolve
    val exitBounds = overlayRootStageBounds(exitNode) ?: return CollidingCrossfade.Dissolve
    val enterBounds = overlayRootStageBounds(enterNode) ?: return CollidingCrossfade.Dissolve
    // A larger incoming corner radius leaves the outgoing corners exposed, so the incoming
    // surface must reach past them by the radius difference.
    val exitRadius = surfaceCornerRadius(exitNode)
    val enterRadius = surfaceCornerRadius(enterNode)
    val inset = when {
        exitRadius == enterRadius -> 0f
        exitRadius == null || enterRadius == null -> return CollidingCrossfade.Dissolve
        else -> (enterRadius - exitRadius).coerceAtLeast(0.0).toFloat()
    }
    val covers = enterBounds.left + inset <= exitBounds.left && enterBounds.top + inset <= exitBounds.top &&
        enterBounds.right - inset >= exitBounds.right && enterBounds.bottom - inset >= exitBounds.bottom
    if (!covers || !hasOpaqueSurface(enterNode, isOpaqueFill)) return CollidingCrossfade.Dissolve
    return CollidingCrossfade.HoldOutgoing
}

/**
 * True when an entry strictly between [indexA] and [indexB] in [entries] overlaps the node
 * ([overlapsNode]): the two copies of the node would then sit on opposite sides of it.
 */
internal fun <E> overlappingEntryBetween(entries: List<E>, indexA: Int, indexB: Int, overlapsNode: (E) -> Boolean): Boolean {
    val lo = minOf(indexA, indexB)
    val hi = maxOf(indexA, indexB)
    for (i in lo + 1 until hi) {
        if (overlapsNode(entries[i])) return true
    }
    return false
}

/**
 * The surface of a container node. Only containers qualify for [CollidingCrossfade.HoldOutgoing]:
 * they paint their surface over their whole fixed frame. A code card or a text surface can measure
 * smaller than its authored frame, so the frame does not prove that the incoming copy covers the
 * outgoing one.
 */
private fun containerSurface(node: NodeSpec): SurfaceSpec? = when (node.kind) {
    NodeKind.Stack -> node.stack?.surface
    NodeKind.Row -> node.row?.surface
    NodeKind.Column -> node.column?.surface
    else -> null
}

/** Authored container surface corner radius; `null` when the node has no container surface. */
private fun surfaceCornerRadius(node: NodeSpec): Double? = containerSurface(node)?.let { it.cornerRadius ?: 0.0 }

private fun hasOpaqueSurface(node: NodeSpec, isOpaqueFill: (Fill) -> Boolean): Boolean =
    containerSurface(node)?.fill?.let(isOpaqueFill) == true

/**
 * Track alphas `(outgoing, incoming)` for a colliding pair, from the plain fades
 * [exitFade] (`1 -> 0`) and [enterFade] (`0 -> 1`).
 */
internal fun collidingLayerAlphas(mode: CollidingCrossfade, exitFade: Float, enterFade: Float): Pair<Float, Float> =
    when (mode) {
        CollidingCrossfade.Dissolve -> exitFade to enterFade
        CollidingCrossfade.HoldOutgoing -> 1f to enterFade
        CollidingCrossfade.Unchanged -> 0f to 1f
    }

/** Coverage of two stacked layers drawn source-over, [below] first. */
internal fun sourceOverCoverage(below: Float, above: Float): Float = above + below * (1f - above)

package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.explicitPosition

/**
 * Where a node sits while a `change` build runs, when the numbers in its frame cannot say so: one side
 * is placed by its alignment, or stores only one of `x` and `y`. The stack that holds the node knows both
 * places, and puts the node [progress] of the way from the place of [from] to the place of [to].
 */
data class PlacementBlend(val from: NodeSpec, val to: NodeSpec, val progress: Float) {
    /** The value between what [valueOf] gives for both sides. */
    inline fun lerp(valueOf: (NodeSpec) -> Double): Double {
        val start = valueOf(from)
        return start + (valueOf(to) - start) * progress
    }

    companion object {
        /** The blend between [from] and [to], or `null` when the numbers in their frames are enough. */
        fun between(from: NodeSpec, to: NodeSpec, progress: Float): PlacementBlend? {
            val a = from.frame.explicitPosition
            val b = to.frame.explicitPosition
            val needed = when {
                a == null && b == null -> from.align != to.align
                a == null || b == null -> true
                else -> (from.frame?.x == null) != (to.frame?.x == null) || (from.frame?.y == null) != (to.frame?.y == null)
            }
            return if (needed) PlacementBlend(from, to, progress) else null
        }
    }
}

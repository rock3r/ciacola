package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot

/** Which nodes a marquee on the stage selects, by their explicit [StageNodeSnapshot.parentElementId] relationships. */
object StageSelectionModel {

    fun effectiveParentId(
        elementId: String,
        byId: Map<String, StageNodeSnapshot>,
    ): String? {
        val raw = byId[elementId]?.parentElementId ?: return null
        if (raw == elementId || raw !in byId) return null
        // Guard against accidental cycles.
        val seen = HashSet<String>(4).apply { add(elementId) }
        var cursor: String? = raw
        while (cursor != null) {
            if (!seen.add(cursor)) return null
            val next = byId[cursor]?.parentElementId
            cursor = next?.takeIf { it != cursor && it in byId }
        }
        return raw
    }

    /** Top-level editable nodes (no editable parent), used by marquee selection. */
    fun topLevelEditable(nodes: List<StageNodeSnapshot>): List<StageNodeSnapshot> {
        val byId = nodes.associateBy { it.elementId }
        return nodes.filter { it.isEditable && effectiveParentId(it.elementId, byId) == null }
    }

    /**
     * Rubber-band marquee: returns IDs of top-level editable nodes whose bounds intersect
     * [marquee] (in stage coordinates) with a positive area, ordered top-to-bottom, left-to-right.
     */
    fun resolveMarquee(
        marquee: Rect,
        nodes: List<StageNodeSnapshot>,
    ): List<String> {
        val normalized = Rect(
            left = minOf(marquee.left, marquee.right),
            top = minOf(marquee.top, marquee.bottom),
            right = maxOf(marquee.left, marquee.right),
            bottom = maxOf(marquee.top, marquee.bottom),
        )
        if (normalized.width <= 0f || normalized.height <= 0f) return emptyList()
        return topLevelEditable(nodes)
            .filter { node ->
                val b = node.stageBounds
                // A flat line has one side without a length. A box without both was not laid out.
                (b.width > 0f || b.height > 0f) && normalized.overlaps(b)
            }
            .sortedWith(compareBy({ it.stageBounds.top }, { it.stageBounds.left }, { it.elementId }))
            .map { it.elementId }
    }
}

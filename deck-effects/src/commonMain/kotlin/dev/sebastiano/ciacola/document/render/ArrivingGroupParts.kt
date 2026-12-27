package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DocumentTransformResult
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MatchedPair
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec

/**
 * One copy of a group that arrives in a Magic Move. An element that travels into the group draws between
 * two copies: the first has the surface and what the group draws below that element, the next one only the
 * content that covers it. Together the copies draw each element one time.
 */
internal class ArrivingGroupPart(
    /** The group, without fills and strokes in a copy that only holds covering content. */
    val node: NodeSpec,
    /** The elements that another copy draws. They keep their place in this one. */
    val hiddenIds: Set<String>,
)

/**
 * The copies of the arriving [group] on slide [target]: the first one, and one for each of the [travelling]
 * pairs in it, to draw right after that pair; `null` when nothing covers the pair where it arrives.
 * [travelling] is in drawing order.
 */
internal fun arrivingGroupParts(
    group: NodeSpec,
    travelling: List<MatchedPair>,
    target: SlideSpec,
): Pair<ArrivingGroupPart, List<ArrivingGroupPart?>> {
    val travellingIds = travelling.mapTo(HashSet()) { it.nodeId }
    val coveringIds = LinkedHashSet<String>()
    for (pair in travelling) {
        val open = ArrayDeque(listOf(pair.nodeId to contentStageBounds(pair.toNode, pair.toAffine).takeIf { pair.isDocumentDetermined }))
        while (open.isNotEmpty()) {
            val (belowId, below) = open.removeFirst()
            val drawnAfter = contentDrawnAfter(
                root = group,
                nodeId = belowId,
                travels = { it.id in travellingIds },
                isPresent = JsonMergePatch::isNodePresentAtStart,
            )
            for (other in drawnAfter) {
                val bounds = contentStageBoundsOn(target, other, beat = 0)
                // Content over a covering element moves up with it.
                if (overlayBoundsOverlap(below, bounds)) {
                    val unit = group.loupeAround(other.id) ?: other
                    if (coveringIds.add(unit.id)) open += unit.id to bounds.takeIf { unit === other }
                }
            }
        }
    }

    val drawingOrder = HashMap<String, Int>()
    fun number(node: NodeSpec) {
        drawingOrder[node.id] = drawingOrder.size
        node.children.forEach(::number)
    }
    number(group)
    val idsAfterPair = coveringIds.groupByTo(HashMap()) { id ->
        travelling.indexOfLast { drawingOrder.getValue(it.nodeId) < drawingOrder.getValue(id) }
    }
    return ArrivingGroupPart(group, coveringIds) to travelling.indices.map { index ->
        val shown = idsAfterPair[index]?.toSet() ?: return@map null
        ArrivingGroupPart(group.withoutChromeAround(shown), group.idsHiddenAround(shown, coveringIds))
    }
}

/** Where the content of [node] lies on the [slide] at [beat], or `null` when the document does not tell. */
internal fun contentStageBoundsOn(slide: SlideSpec, node: NodeSpec, beat: Int) =
    (CrossSlideGeometry.computeDocumentTransform(slide, node.id, beat) as? DocumentTransformResult.Determined)
        ?.let { contentStageBounds(JsonMergePatch.resolveNodeAtBeat(node, beat), it.affine) }

private fun NodeSpec.holdsAny(ids: Set<String>): Boolean = id in ids || children.any { it.holdsAny(ids) }

/** The outermost loupe in this group that holds [nodeId]: a lens and what it magnifies stay together. */
private fun NodeSpec.loupeAround(nodeId: String): NodeSpec? {
    if (!holdsAny(setOf(nodeId))) return null
    return if (kind == NodeKind.Loupe) this else children.firstNotNullOfOrNull { it.loupeAround(nodeId) }
}

/** This group with only the clip and the padding of the containers around the [shown] elements. */
private fun NodeSpec.withoutChromeAround(shown: Set<String>): NodeSpec {
    if (id in shown || !holdsAny(shown)) return this
    fun ContainerPayload.bare() = copy(
        surface = surface?.copy(fill = null, stroke = null),
        children = children.map { it.withoutChromeAround(shown) },
    )
    return copy(stack = stack?.bare(), row = row?.bare(), column = column?.bare())
}

/**
 * The elements that a copy with only the [shown] ones hides: those outside them, without the containers of
 * a shown element, and the [coveringIds] inside them, which another copy draws.
 */
private fun NodeSpec.idsHiddenAround(shown: Set<String>, coveringIds: Set<String>, inShown: Boolean = false): Set<String> = when {
    id !in shown && (if (inShown) id in coveringIds else !holdsAny(shown)) -> setOf(id)
    else -> children.flatMapTo(HashSet()) { it.idsHiddenAround(shown, coveringIds, inShown || id in shown) }
}

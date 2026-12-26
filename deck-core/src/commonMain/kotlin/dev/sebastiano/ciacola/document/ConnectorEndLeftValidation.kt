package dev.sebastiano.ciacola.document

/**
 * Lint for connectors that point at an empty place, because the element there has left the slide.
 *
 * `CONNECTOR_END_LEFT` (warning): on a beat that shows the connector, the element at its `from` or `to`
 * is no longer on the slide, or a container around it is not. The line keeps its place and does not
 * leave with the element. Each end gets one warning, for the first such beat.
 *
 * An element that has yet to enter is fine: a line can be drawn first and its target revealed next.
 */
internal object ConnectorEndLeftValidation {

    const val CODE: String = "CONNECTOR_END_LEFT"

    fun validate(slide: SlideSpec, issues: MutableList<DocumentIssue>) {
        // A skipped slide does not play, and a return slide shows its hub, which has its own warnings.
        if (slide.skipped || slide.reprise != null) return
        val entries = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes)
        for (entry in entries) {
            val node = entry.node
            if (node.connector == null) continue
            for ((verb, end) in listOf("starts at" to ConnectorPayload::from, "ends at" to ConnectorPayload::to)) {
                val (beat, target) = slide.beats.indices.firstNotNullOfOrNull { beat ->
                    val targetId = resolved(node, beat)?.connector?.let(end)
                    entries.firstOrNull { it.node.id == targetId }
                        ?.takeIf { hasLeftBy(it, beat) && shows(entry, beat) }
                        ?.let { beat to it.node }
                } ?: continue
                issues += DocumentIssue(
                    severity = IssueSeverity.LintWarning,
                    code = CODE,
                    address = "${slide.id}/${node.id}",
                    message = "Connector '${node.id}' $verb '${target.id}', which is no longer on the slide on beat $beat.",
                    nodeId = node.id,
                    beat = beat,
                )
            }
        }
    }

    private fun shows(connector: SegmentStaggerOrdering.FlatNodeEntry, beat: Int): Boolean = isPresentWithContainers(connector) {
        JsonMergePatch.isNodePresentAtBeat(it, beat) && (resolved(it, beat)?.opacity ?: 0.0) > 0.0
    }

    /** Null when a change does not decode, which has its own error (`SET_INVALID_PATCH`). */
    private fun resolved(node: NodeSpec, beat: Int): NodeSpec? =
        runCatching { JsonMergePatch.resolveNodeAtBeat(node, beat) }.getOrNull()

    /** Whether [target] is off the slide after [beat] and was on it before, also when it leaves on [beat] itself. */
    private fun hasLeftBy(target: SegmentStaggerOrdering.FlatNodeEntry, beat: Int): Boolean =
        !isPresentWithContainers(target) { JsonMergePatch.isNodePresentAtBeat(it, beat) } &&
            (0..beat).any { earlier -> isPresentWithContainers(target) { !it.isAbsentThroughout(earlier) } }
}

package dev.sebastiano.ciacola.document

/**
 * Lint for connectors with both ends on one element, for example after a later step moved one end there.
 *
 * `CONNECTOR_JOINS_ITSELF` (warning): on a beat that shows the connector, `from` and `to` are the same
 * element and both sides are automatic. Such a line goes from one side of the element straight through it
 * to the other. A connector gets one warning, for the first such beat.
 *
 * With a side that the author chose, the line can be a loop on purpose, so that gives no warning.
 */
internal object ConnectorSelfValidation {

    const val CODE: String = "CONNECTOR_JOINS_ITSELF"

    fun validate(slide: SlideSpec, issues: MutableList<DocumentIssue>) {
        // A skipped slide does not play, and a return slide shows its hub, which has its own warnings.
        if (slide.skipped || slide.reprise != null) return
        val entries = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes)
        for (entry in entries) {
            val node = entry.node
            if (node.connector == null) continue
            for (beat in slide.beats.indices) {
                val connector = resolvedAtBeatOrNull(node, beat)?.connector ?: continue
                if (!connector.crossesItsElement() || !isVisibleAtBeat(entry, beat)) continue
                // An end at an element that does not exist has its own error.
                if (entries.none { it.node.id == connector.to }) continue
                issues += DocumentIssue(
                    severity = IssueSeverity.LintWarning,
                    code = CODE,
                    address = "${slide.id}/${node.id}",
                    message = "Connector '${node.id}' joins '${connector.to}' to itself on beat $beat, so its line crosses that element.",
                    nodeId = node.id,
                    beat = beat,
                )
                break
            }
        }
    }

    private fun ConnectorPayload.crossesItsElement(): Boolean = from == to && isAutomatic(fromAnchor) && isAutomatic(toAnchor)

    private fun isAutomatic(side: String?): Boolean = side == null || side.equals("auto", ignoreCase = true)
}

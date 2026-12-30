package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonObject

/**
 * Checks each patch in a reprise's `overrides` against the hub node that it changes:
 *
 * - `REPRISE_OVERRIDE_INVALID`: the result is not a valid node, so the reprise shows the node without
 *   the override.
 * - the [NodeValueChecks] of the values that the override sets.
 */
internal object RepriseOverrideChecks {

    fun validate(slide: SlideSpec, hub: SlideSpec, issues: MutableList<DocumentIssue>) {
        if (slide.overrides.isEmpty()) return
        val lastBeat = hub.beats.lastIndex.coerceAtLeast(0)
        fun walk(nodes: List<NodeSpec>, parent: NodeSpec?) {
            for (node in nodes) {
                slide.overrides[node.id]?.let { check(node, parent, lastBeat, it, "${slide.id}/overrides/${node.id}", issues) }
                walk(node.children, parent = node)
            }
        }
        walk(hub.nodes, parent = null)
    }

    private fun check(
        node: NodeSpec,
        parent: NodeSpec?,
        beat: Int,
        patch: JsonObject,
        address: String,
        issues: MutableList<DocumentIssue>,
    ) {
        // A hub node whose own patch does not decode is reported as `SET_INVALID_PATCH`.
        val shown = runCatching { JsonMergePatch.resolveNodeAtBeat(node, beat) }.getOrDefault(node)
        val json = JsonMergePatch.strictJson.encodeToJsonElement(NodeSpec.serializer(), shown)
        val patched = runCatching {
            JsonMergePatch.strictJson.decodeFromJsonElement(NodeSpec.serializer(), JsonMergePatch.apply(json, patch))
        }.getOrElse { error ->
            issues += DocumentIssue(
                IssueSeverity.LintError,
                "REPRISE_OVERRIDE_INVALID",
                address,
                "The override gives an invalid node, so it is ignored: ${error.message}",
            )
            return
        }
        NodeValueChecks.validatePatched(shown, patched, parent, address, issues)
    }
}

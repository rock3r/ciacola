package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.effects.connectorAnchorOf
import dev.sebastiano.ciacola.effects.connectorStyleOf
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.element.connectorSideNames
import dev.sebastiano.ciacola.inspector.element.connectorStyleNames

/**
 * Connector names Studio does not know (#321). An unknown `fromAnchor` / `toAnchor` draws as
 * Auto and an unknown `style` as Arrow without a word, so `CONNECTOR_UNKNOWN_NAME` says which value
 * it is and what it is drawn as. DECK-SCHEMA's older names (`topCenter`, `elbow`, ...) are known.
 */
internal object DocumentConnectorLint {
    const val CODE: String = "CONNECTOR_UNKNOWN_NAME"

    fun collect(slide: SlideSpec, slideIndex: Int, out: MutableMap<String, DocumentLintIssue>) {
        for (node in DocumentThemeResolver.flattenNodes(slide.nodes)) {
            val stored = node.connector ?: continue
            // A name that several steps have is reported once, on the first of them.
            val unknown = (listOf(null to stored) + changedConnectors(node))
                .flatMap { (beat, connector) -> unknownNames(connector).map { beat to it } }
                .distinctBy { (_, name) -> name }
            for ((beat, name) in unknown) {
                val (field, value, drawnAs) = name
                val step = if (beat == null) "" else ":step$beat"
                val issue = DocumentLintIssue(
                    id = "connector:unknown_name:${slide.id}:${node.id}:$field$step",
                    code = CODE,
                    severity = LintSeverity.Warning,
                    source = DocumentLintSource.StaticValidation,
                    slideIndex = slideIndex,
                    slideId = slide.id,
                    beatIndex = beat ?: 0,
                    nodeId = node.id,
                    title = "Unknown connector ${if (field == "style") "style" else "side"}",
                    detail = unknownNameDetail(node.id, field, value, drawnAs),
                )
                out.putIfAbsent(issue.id, issue)
            }
        }
    }

    /** The connector of [node] on each step with a `change` build, because a change can set another side or style. */
    private fun changedConnectors(node: NodeSpec): List<Pair<Int, ConnectorPayload>> =
        node.builds.filterIsInstance<Build.Change>().map { it.beat }.distinct().sorted().mapNotNull { beat ->
            // A patch that does not decode is reported as SET_INVALID_PATCH by the build checks.
            runCatching { JsonMergePatch.resolveNodeAtBeat(node, beat) }.getOrNull()?.connector?.let { beat to it }
        }

    /** The field, the value and what Studio draws instead, for each name in [connector] that Studio does not know. */
    private fun unknownNames(connector: ConnectorPayload): List<Triple<String, String, String>> = buildList {
        for ((field, value) in listOf("fromAnchor" to connector.fromAnchor, "toAnchor" to connector.toAnchor)) {
            if (value != null && connectorAnchorOf(value) == null) add(Triple(field, value, "Auto"))
        }
        connector.style?.let { if (connectorStyleOf(it) == null) add(Triple("style", it, "Arrow")) }
    }

    /** What is wrong, what Studio draws instead, and the choices under the names that the inspector shows. */
    private fun unknownNameDetail(nodeId: String, field: String, value: String, drawnAs: String): String {
        val what = when (field) {
            "style" -> "the style"
            "fromAnchor" -> "the From side"
            else -> "the To side"
        }
        val choices = if (field == "style") connectorStyleNames else connectorSideNames
        return "Connector '$nodeId' has $what \"$value\", which Studio does not know, so Studio draws it as $drawnAs. " +
            "Choose ${choices.dropLast(1).joinToString(", ")} or ${choices.last()}."
    }
}

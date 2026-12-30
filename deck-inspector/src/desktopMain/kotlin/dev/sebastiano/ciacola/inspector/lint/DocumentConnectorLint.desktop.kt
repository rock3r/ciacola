package dev.sebastiano.ciacola.inspector.lint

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
            val connector = node.connector ?: continue
            val unknown = buildList {
                for ((field, value) in listOf("fromAnchor" to connector.fromAnchor, "toAnchor" to connector.toAnchor)) {
                    if (value != null && connectorAnchorOf(value) == null) add(Triple(field, value, "Auto"))
                }
                connector.style?.let { if (connectorStyleOf(it) == null) add(Triple("style", it, "Arrow")) }
            }
            for ((field, value, drawnAs) in unknown) {
                val issue = DocumentLintIssue(
                    id = "connector:unknown_name:${slide.id}:${node.id}:$field",
                    code = CODE,
                    severity = LintSeverity.Warning,
                    source = DocumentLintSource.StaticValidation,
                    slideIndex = slideIndex,
                    slideId = slide.id,
                    nodeId = node.id,
                    title = "Unknown connector ${if (field == "style") "style" else "side"}",
                    detail = unknownNameDetail(node.id, field, value, drawnAs),
                )
                out.putIfAbsent(issue.id, issue)
            }
        }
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

package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.effects.connectorAnchorOf
import dev.sebastiano.ciacola.effects.connectorStyleOf
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver

/**
 * Connector names the renderer does not know (#321). An unknown `fromAnchor` / `toAnchor` draws as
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
                    detail = "Connector '${node.id}' has $field \"$value\", which the renderer does not know, so it is " +
                        "drawn as $drawnAs. " + if (field == "style") {
                            "Styles: arrow, line, curvedArrow, orthogonal, treeEdge."
                        } else {
                            "Sides: auto, top, bottom, left, right, center."
                        },
                )
                out.putIfAbsent(issue.id, issue)
            }
        }
    }
}

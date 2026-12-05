package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.MatchNeighbour
import dev.sebastiano.ciacola.document.MatchSuggestion
import dev.sebastiano.ciacola.document.NodeKeyEdits
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField

/** Test tags of the Magic Move section. */
object MagicMoveSectionTags {
    const val SECTION = "ciacola-doc-inspector-magic-move-section"
    const val ID_FIELD = "ciacola-doc-node-id"
    const val ID_ERROR = "ciacola-doc-node-id-error"
    const val MATCH_FIELD = "ciacola-doc-node-match"
    const val PAIR_PICKER = "ciacola-doc-node-pair-picker"
}

/**
 * Renames [nodeId] on the active slide to [newId] with every reference to it, in one undo step, and
 * keeps it selected under its new id. Returns `false` when the id is not valid (see
 * [NodeKeyEdits.nodeIdProblem]) or the store refuses the edit.
 */
fun DocumentElementInspectorController.renameNodeId(nodeId: String, newId: String): Boolean {
    val slideId = activeSlide()?.id ?: return false
    val trimmed = newId.trim()
    if (trimmed == nodeId) return true
    if (NodeKeyEdits.nodeIdProblem(store.document, slideId, nodeId, trimmed) != null) return false
    val selection = selectedNodeIds
    val primary = selectedNodeId
    val ok = applyMutation("Rename element id", useActiveGesture = false) { doc ->
        NodeKeyEdits.renameNode(doc, slideId, nodeId, trimmed)
    }
    // Only an accepted rename moves the selection; a refused one leaves the old id in place.
    if (ok) {
        selectNodes(
            nodeIds = selection.mapTo(LinkedHashSet()) { if (it == nodeId) trimmed else it },
            primaryId = if (primary == nodeId) trimmed else primary,
        )
    }
    return ok
}

/** Sets (or, when blank, removes) the Magic Move `match` key of [nodeId] on the active slide. */
fun DocumentElementInspectorController.setNodeMatchKey(nodeId: String, key: String?): Boolean {
    val slideId = activeSlide()?.id ?: return false
    return applyMutation("Edit Magic Move match key", useActiveGesture = false) { doc ->
        NodeKeyEdits.setMatchKey(doc, slideId, nodeId, key)
    }
}

/** Pairs [nodeId] with a neighbour element in one undo step (see [NodeKeyEdits.pairWith]). */
fun DocumentElementInspectorController.pairNodeWith(nodeId: String, suggestion: MatchSuggestion): Boolean {
    val slideId = activeSlide()?.id ?: return false
    return applyMutation("Pair for Magic Move", useActiveGesture = false) { doc ->
        NodeKeyEdits.pairWith(doc, slideId, nodeId, suggestion)
    }
}

/** Neighbour pairing keys for [nodeId] on the active slide. */
fun DocumentElementInspectorController.matchSuggestionsFor(nodeId: String): List<MatchSuggestion> {
    val slideId = activeSlide()?.id ?: return emptyList()
    return NodeKeyEdits.matchSuggestions(store.document, slideId, nodeId)
}

/** One line for a suggestion in the picker: its key and where it is. */
internal fun matchSuggestionCaption(suggestion: MatchSuggestion): String {
    val where = if (suggestion.neighbour == MatchNeighbour.Previous) "previous" else "next"
    val via = if (suggestion.magicMove) ", Magic Move" else ""
    val kind = if (suggestion.keyed) "match key" else "id"
    return "Slide ${suggestion.slideIndex + 1} ($where$via) · $kind"
}

/**
 * The **Magic Move** section for one selected element: its **Id**, renamed with every reference
 * to it, its **Match** key, and **Pair with**, which pairs it with an element on a neighbouring
 * slide in one click. Several selected elements show nothing, because ids and keys are per element.
 */
@Composable
internal fun DocumentMagicMoveSection(controller: DocumentElementInspectorController, node: NodeSpec) {
    if (controller.selectedNodeIds.size > 1) return
    val base = controller.selectedBaseNode() ?: return
    if (base.id != node.id) return
    InspectorSection(title = "Magic Move", testTag = MagicMoveSectionTags.SECTION, initiallyExpanded = false) {
        // Keyed by id: renaming disposes the field, and another element gets its own field.
        key(base.id) {
            NodeIdField(controller, base.id)
            NodeMatchField(controller, base)
        }
        PairPicker(controller, base)
        Text(
            "Elements pair across a Magic Move by id, or by the same match key on both slides.",
            style = inspectorCaptionStyle(),
            color = JewelTheme.globalColors.text.info,
        )
    }
}

@Composable
private fun NodeIdField(controller: DocumentElementInspectorController, nodeId: String) {
    val edit = rememberElementTextEdit(nodeId) { text -> controller.renameNodeId(nodeId, text) }
    val slideId = controller.activeSlide()?.id
    val typed = edit.state.text.toString().trim()
    val problem = slideId?.let { NodeKeyEdits.nodeIdProblem(controller.store.document, it, nodeId, typed) }
    InspectorLabeledRow("Id") {
        TextField(
            state = edit.state,
            enabled = LocalInspectorEnabled.current,
            outline = if (problem != null || edit.invalid) Outline.Error else Outline.None,
            textStyle = inspectorBodyStyle(),
            modifier = Modifier
                .weight(1f)
                .height(InspectorTokens.RowHeight)
                .elementTextEdit(edit, controller)
                .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter))) { edit.commit() }
                .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.NumPadEnter))) { edit.commit() }
                .shortcut(StudioActions.Cancel) { edit.revert() }
                .semantics { contentDescription = "Element id" }
                .testTag(MagicMoveSectionTags.ID_FIELD),
        )
    }
    if (problem != null) {
        Text(
            problem.message,
            style = inspectorCaptionStyle(),
            color = JewelTheme.globalColors.text.error,
            modifier = Modifier.testTag(MagicMoveSectionTags.ID_ERROR),
        )
    }
}

@Composable
private fun NodeMatchField(controller: DocumentElementInspectorController, node: NodeSpec) {
    val nodeId = node.id
    val edit = rememberElementTextEdit(node.match.orEmpty()) { text ->
        val wanted = text.trim().takeIf { it.isNotEmpty() }
        wanted == node.match || controller.setNodeMatchKey(nodeId, wanted)
    }
    InspectorLabeledRow("Match") {
        TextField(
            state = edit.state,
            enabled = LocalInspectorEnabled.current,
            outline = if (edit.invalid) Outline.Error else Outline.None,
            placeholder = { Text("Pairs by id", style = inspectorBodyStyle(), color = JewelTheme.globalColors.text.info) },
            textStyle = inspectorBodyStyle(),
            modifier = Modifier
                .weight(1f)
                .height(InspectorTokens.RowHeight)
                .elementTextEdit(edit, controller)
                .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter))) { edit.commit() }
                .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.NumPadEnter))) { edit.commit() }
                .shortcut(StudioActions.Cancel) { edit.revert() }
                .semantics { contentDescription = "Magic Move match key" }
                .testTag(MagicMoveSectionTags.MATCH_FIELD),
        )
    }
}

@Composable
private fun PairPicker(controller: DocumentElementInspectorController, node: NodeSpec) {
    val suggestions = controller.matchSuggestionsFor(node.id)
    InspectorLabeledRow("Pair with") {
        InspectorMenuComboBox(
            labelContent = {
                Text(
                    if (suggestions.isEmpty()) "Nothing on the neighbouring slides" else "Choose an element…",
                    style = inspectorBodyStyle(),
                    color = JewelTheme.globalColors.text.info,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            enabled = LocalInspectorEnabled.current && suggestions.isNotEmpty(),
            modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag(MagicMoveSectionTags.PAIR_PICKER),
            content = {
                for (suggestion in suggestions) {
                    selectableItem(
                        selected = false,
                        onClick = { controller.pairNodeWith(node.id, suggestion) },
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(suggestion.key, style = inspectorBodyStyle())
                            Text(
                                matchSuggestionCaption(suggestion),
                                style = inspectorCaptionStyle(),
                                color = JewelTheme.globalColors.text.info,
                            )
                        }
                    }
                }
            },
        )
    }
}

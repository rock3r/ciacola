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
    const val MATCH_ERROR = "ciacola-doc-node-match-error"
    const val PAIR_PICKER = "ciacola-doc-node-pair-picker"
}

/**
 * Renames [nodeId] on [slideId] to [newId] with every reference to it, in one undo step. When
 * [slideId] is still on the stage, the element stays selected under its new id. Returns `false` when
 * the id is not valid (see [NodeKeyEdits.nodeIdProblem]) or the store refuses the edit.
 *
 * [slideId] is the slide where the typing began, not the one on the stage when the edit saves: a
 * field saves when it is disposed, which can be after the stage has moved on.
 */
fun DocumentElementInspectorController.renameNodeId(slideId: String, nodeId: String, newId: String): Boolean {
    val trimmed = newId.trim()
    if (trimmed == nodeId) return true
    if (NodeKeyEdits.nodeIdProblem(store.document, slideId, nodeId, trimmed) != null) return false
    val selection = selectedNodeIds
    val primary = selectedNodeId
    val ok = applyMutation("Rename element id", useActiveGesture = false) { doc ->
        NodeKeyEdits.renameNode(doc, slideId, nodeId, trimmed)
    }
    // Only an accepted rename on the slide still on the stage moves the selection.
    if (ok && activeSlide()?.id == slideId) {
        selectNodes(
            nodeIds = selection.mapTo(LinkedHashSet()) { if (it == nodeId) trimmed else it },
            primaryId = if (primary == nodeId) trimmed else primary,
        )
        // Until the stage draws the element again, it knows its bounds under the old id only. The stage
        // then sets its own provider again.
        stageBoundsProvider?.let { bounds ->
            stageBoundsProvider = { id -> bounds(id) ?: if (id == trimmed) bounds(nodeId) else null }
        }
    }
    return ok
}

/**
 * Sets (or, when blank, removes) the Magic Move `match` key of [nodeId] on [slideId] from typed text,
 * trimmed first (see [NodeKeyEdits.typedMatchKey]). Returns `false` and changes nothing when another
 * element on the slide already has the key.
 */
fun DocumentElementInspectorController.setNodeMatchKey(slideId: String, nodeId: String, key: String?): Boolean {
    val wanted = NodeKeyEdits.typedMatchKey(key)
    if (wanted != null && NodeKeyEdits.isMatchKeyTaken(store.document, slideId, nodeId, wanted)) return false
    return applyMutation("Edit Magic Move match key", useActiveGesture = false) { doc ->
        NodeKeyEdits.setMatchKey(doc, slideId, nodeId, wanted)
    }
}

/** Pairs [nodeId] on [slideId] with a neighbour element in one undo step (see [NodeKeyEdits.pairWith]). */
fun DocumentElementInspectorController.pairNodeWith(slideId: String, nodeId: String, suggestion: MatchSuggestion): Boolean {
    if (NodeKeyEdits.pairWith(store.document, slideId, nodeId, suggestion) === store.document) return false
    return applyMutation("Pair for Magic Move", useActiveGesture = false) { doc ->
        NodeKeyEdits.pairWith(doc, slideId, nodeId, suggestion)
    }
}

/** Neighbour pairing keys for [nodeId] on the active slide. */
fun DocumentElementInspectorController.matchSuggestionsFor(nodeId: String): List<MatchSuggestion> {
    val slideId = activeSlide()?.id ?: return emptyList()
    return NodeKeyEdits.matchSuggestions(store.document, slideId, nodeId, stageThemeName())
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
    val slideId = controller.activeSlide()?.id ?: return
    InspectorSection(title = "Magic Move", testTag = MagicMoveSectionTags.SECTION, initiallyExpanded = false) {
        // Keyed by slide and id: moving the stage or renaming disposes the field, which saves what was
        // typed to the slide and element where the typing began.
        key(slideId, base.id) {
            NodeIdField(controller, slideId, base.id)
            NodeMatchField(controller, slideId, base)
        }
        PairPicker(controller, slideId, base)
        Text(
            "Elements pair across a Magic Move by id, or by the same match key on both slides.",
            style = inspectorCaptionStyle(),
            color = JewelTheme.globalColors.text.info,
        )
    }
}

@Composable
private fun NodeIdField(controller: DocumentElementInspectorController, slideId: String, nodeId: String) {
    val edit = rememberElementTextEdit(nodeId) { text -> controller.renameNodeId(slideId, nodeId, text) }
    val typed = edit.state.text.toString().trim()
    val problem = NodeKeyEdits.nodeIdProblem(controller.store.document, slideId, nodeId, typed)
    InspectorLabeledRow("Id") {
        TextField(
            state = edit.state,
            readOnly = edit.readOnly,
            enabled = LocalInspectorEnabled.current,
            outline = if (problem != null || edit.invalid) Outline.Error else Outline.None,
            textStyle = inspectorBodyStyle(),
            modifier = Modifier
                .weight(1f)
                .height(InspectorTokens.RowHeight)
                .elementTextEdit(edit, controller)
                .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter))) { edit.commit() }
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
private fun NodeMatchField(controller: DocumentElementInspectorController, slideId: String, node: NodeSpec) {
    val nodeId = node.id
    // A key copied by Pair with may keep spaces; text left as it is must not trim it and break the pair.
    val edit = rememberElementTextEdit(node.match.orEmpty()) { text ->
        val wanted = NodeKeyEdits.typedMatchKey(text)
        text == node.match.orEmpty() || wanted == node.match || controller.setNodeMatchKey(slideId, nodeId, wanted)
    }
    val text = edit.state.text.toString()
    val typed = NodeKeyEdits.typedMatchKey(text)
    val taken = typed != null && text != node.match && typed != node.match &&
        NodeKeyEdits.isMatchKeyTaken(controller.store.document, slideId, nodeId, typed)
    InspectorLabeledRow("Match") {
        TextField(
            state = edit.state,
            readOnly = edit.readOnly,
            enabled = LocalInspectorEnabled.current,
            outline = if (taken || edit.invalid) Outline.Error else Outline.None,
            placeholder = { Text("Pairs by id", style = inspectorBodyStyle(), color = JewelTheme.globalColors.text.info) },
            textStyle = inspectorBodyStyle(),
            modifier = Modifier
                .weight(1f)
                .height(InspectorTokens.RowHeight)
                .elementTextEdit(edit, controller)
                .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter))) { edit.commit() }
                .shortcut(StudioActions.Cancel) { edit.revert() }
                .semantics { contentDescription = "Magic Move match key" }
                .testTag(MagicMoveSectionTags.MATCH_FIELD),
        )
    }
    if (taken) {
        Text(
            "Another element on this slide already uses this match key.",
            style = inspectorCaptionStyle(),
            color = JewelTheme.globalColors.text.error,
            modifier = Modifier.testTag(MagicMoveSectionTags.MATCH_ERROR),
        )
    }
}

@Composable
private fun PairPicker(controller: DocumentElementInspectorController, slideId: String, node: NodeSpec) {
    val suggestions = NodeKeyEdits.matchSuggestions(controller.store.document, slideId, node.id, controller.stageThemeName())
    InspectorLabeledRow("Pair with") {
        InspectorMenuComboBox(
            labelContent = {
                Text(
                    if (suggestions.isEmpty()) "Nothing on the next or previous slide" else "Choose an element…",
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
                        onClick = { controller.pairNodeWith(slideId, node.id, suggestion) },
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

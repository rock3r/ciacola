package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.text.input.selectAll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField

/**
 * Gives [nodeId] on [slideId] the author's [name] in one undo step (see [DeckStructureEdits.setNodeName]).
 * A blank name removes it, so the layer is named from its content again. Returns `false` when the
 * store refuses the edit.
 */
fun DocumentElementInspectorController.renameLayer(slideId: String, nodeId: String, name: String): Boolean {
    if (DeckStructureEdits.setNodeName(store.document, slideId, nodeId, name) === store.document) return true
    return applyMutation("Rename layer", useActiveGesture = false) { doc ->
        DeckStructureEdits.setNodeName(doc, slideId, nodeId, name)
    }
}

/** The layer whose name the Layers tree edits in place, if any (#167). */
@Stable
internal class LayersRename(private val escapeLatch: EscapeHoldLatch = EscapeHoldLatch()) {
    var nodeId: String? by mutableStateOf(null)
        private set

    /** The slide where the rename began: the field saves there even if the stage moves on. */
    var slideId: String? = null
        private set

    val isActive: Boolean get() = nodeId != null

    fun start(slideId: String, nodeId: String) {
        this.slideId = slideId
        this.nodeId = nodeId
    }

    fun end() {
        nodeId = null
        slideId = null
    }

    /**
     * Ends the rename for an `Esc` press. The field closes on the key-down, so the tree's latch holds
     * the press: its auto-repeats and key-up stop at the tree and never reach the Studio Esc chain.
     */
    fun cancelByEscape() {
        escapeLatch.latch()
        end()
    }
}

/**
 * The Layers tree's selection anchor: the layer a plain or toggling click (or `Enter`) last picked.
 * `Shift+Click` and `Shift+↑` / `Shift+↓` select every row from it to the target row, as in an
 * IntelliJ tree. When the anchor has left the selection (a stage click), the primary selection is the anchor.
 */
internal class LayersSelectionAnchor {
    var nodeId: String? = null

    fun index(rows: List<LayerRow>, controller: DocumentElementInspectorController): Int {
        val id = nodeId?.takeIf { it in controller.selectedNodeIds } ?: controller.selectedNodeId
        return rows.indexOfFirst { it.node.id == id }
    }

    /** Selects the rows from the anchor to [target], with [target] primary. */
    fun selectRange(rows: List<LayerRow>, target: Int, controller: DocumentElementInspectorController) {
        val row = rows.getOrNull(target) ?: return
        val anchor = index(rows, controller)
        if (anchor < 0) {
            select(row.node.id, controller)
            return
        }
        nodeId = rows[anchor].node.id
        controller.selectNodes(layersRangeIds(rows, anchor, target), primaryId = row.node.id)
    }

    /** Selects only [id] and makes it the anchor. */
    fun select(id: String, controller: DocumentElementInspectorController) {
        nodeId = id
        controller.selectNode(id)
    }

    /** Adds [id] to the selection, or removes it, and makes it the anchor. */
    fun toggle(id: String, controller: DocumentElementInspectorController) {
        nodeId = id
        controller.selectNode(id, additive = true)
    }
}

/** The IDs of [rows] from [from] to [to], both included, in row order. */
internal fun layersRangeIds(rows: List<LayerRow>, from: Int, to: Int): LinkedHashSet<String> {
    val range = if (from <= to) from..to else to..from
    return range.mapNotNullTo(LinkedHashSet()) { rows.getOrNull(it)?.node?.id }
}

/**
 * The text field that renames a Layers row in place. It starts with [name] selected. `Enter` saves
 * and gives the keyboard back to the tree, `Esc` puts the name back and does the same, and leaving
 * the field saves. An empty name names the layer from its content again ([contentName], the placeholder).
 */
@Composable
internal fun LayerRenameField(
    controller: DocumentElementInspectorController,
    slideId: String,
    nodeId: String,
    name: String,
    contentName: String,
    onDone: (backToTree: Boolean) -> Unit,
    onEscape: () -> Unit,
    modifier: Modifier = Modifier,
) {
    key(slideId, nodeId) {
        val edit = rememberElementTextEdit(name) { text -> controller.renameLayer(slideId, nodeId, text) }
        val requester = remember { FocusRequester() }
        var hadFocus by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            edit.state.edit { selectAll() }
            requester.requestFocus()
        }
        TextField(
            state = edit.state,
            readOnly = edit.readOnly,
            outline = if (edit.invalid) Outline.Error else Outline.None,
            placeholder = { Text(contentName, style = inspectorBodyStyle(), color = JewelTheme.globalColors.text.info) },
            textStyle = inspectorBodyStyle(),
            modifier = modifier
                .fillMaxWidth()
                .height(LAYER_RENAME_FIELD_HEIGHT_DP.dp)
                .focusRequester(requester)
                .elementTextEdit(edit, controller)
                .onFocusChanged { state ->
                    // Leaving the field (a click elsewhere) saves through elementTextEdit and ends the rename.
                    if (hadFocus && !state.hasFocus) onDone(false)
                    hadFocus = hadFocus || state.hasFocus
                }
                .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter))) {
                    edit.commit()
                    onDone(true)
                }
                // A held Esc is one press (#513). The field closes on the key-down, so onEscape
                // latches the press at the tree: its repeats never reach the Studio Esc chain.
                .shortcut(StudioActions.Cancel, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                    edit.revert()
                    onEscape()
                    onDone(true)
                }
                .semantics { contentDescription = "Layer name" }
                .testTag("ciacola-doc-layer-rename-field"),
        )
    }
}

private const val LAYER_RENAME_FIELD_HEIGHT_DP = 22

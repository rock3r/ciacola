package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertTrue

/** On a read-only deck the element inspector shows its values but offers no edit (#179). */
@OptIn(ExperimentalTestApi::class)
class ReadOnlyElementInspectorTest {

    @Test
    fun `a text node's controls are all disabled on a read-only deck`() = assertNoEnabledEdits("a")

    @Test
    fun `a shape node's controls are all disabled on a read-only deck`() = assertNoEnabledEdits("b")

    private fun assertNoEnabledEdits(nodeId: String) = runComposeUiTest {
        val store = DeckDocumentStore(
            arrangeTestDocument(),
            initialLoad = DeckLoadState.Loaded,
            initialSync = SyncState.ReadOnly("Read-only fixture"),
        )
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode(nodeId)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        val enabled = editViolations(onRoot(useUnmergedTree = true).fetchSemanticsNode())
        assertTrue(enabled.isEmpty(), "Enabled edit controls on a read-only deck: $enabled")
    }
}

/** Nodes under [root] that would edit the deck and are not disabled; navigation and copy stay usable. */
private fun editViolations(root: SemanticsNode): List<String> {
    val out = mutableListOf<String>()
    fun walk(node: SemanticsNode) {
        val c = node.config
        val acts = c.getOrNull(SemanticsActions.OnClick) != null ||
            c.getOrNull(SemanticsActions.SetText) != null ||
            c.getOrNull(SemanticsActions.SetProgress) != null
        val tag = c.getOrNull(SemanticsProperties.TestTag).orEmpty()
        val navigation = c.getOrNull(SemanticsProperties.Role) == Role.Tab ||
            // Opening and closing a section (its header or chevron) only changes the view.
            listOf("section-header", "section-chevron", "node-picker-header", "node-picker-chevron", "node-item-", "raw-id-row", "copy").any { it in tag }
        if (acts && c.getOrNull(SemanticsProperties.Disabled) == null && !navigation) {
            out += tag.ifEmpty {
                c.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
                    ?: c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
                    ?: "node#${node.id}"
            }
        }
        node.children.forEach(::walk)
    }
    walk(root)
    return out
}

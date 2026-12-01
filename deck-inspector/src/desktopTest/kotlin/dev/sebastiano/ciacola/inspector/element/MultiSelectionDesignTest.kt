package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Multi-selection in Design: absent nodes are noted, not a reason to hide the rest; Origin can be mixed (#177). */
@OptIn(ExperimentalTestApi::class)
class MultiSelectionDesignTest {

    private fun ComposeUiTest.show(c: DocumentElementInspectorController) {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 1000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    @Test
    fun `an absent node in the selection gets a notice while the present ones stay editable`() = runComposeUiTest {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("a")
        c.selectNode("late", additive = true) // `late` enters on Build 1 and is the primary
        show(c)

        onNodeWithTag("ciacola-doc-node-not-present", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-doc-absent-banner", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-doc-inspector-frame-section", useUnmergedTree = true).assertIsDisplayed()

        runOnIdle { c.applyPatchAtCurrentBeat("Edit opacity", buildJsonObject { put("opacity", 0.5) }) }
        val nodes = store.document.slides.single().nodes
        assertEquals(0.5, nodes.first { it.id == "a" }.opacity, "the present node takes the edit")
        assertEquals(1.0, nodes.first { it.id == "late" }.opacity, "the absent node is left alone")
    }

    @Test
    fun `origin shows a mixed state when the selected nodes disagree`() = runComposeUiTest {
        val doc = arrangeTestDocument().let { d ->
            d.copy(slides = d.slides.map { s -> s.copy(nodes = s.nodes.map { n -> if (n.id == "a") n.copy(origin = Vec2(0.0, 0.0)) else n }) })
        }
        val c = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        c.selectLocation("s1", 0)
        c.selectNodes(setOf("a", "b"), primaryId = "a")
        show(c)
        val originDot = SemanticsMatcher("an origin dot") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("ciacola-doc-origin-grid-") == true
        }
        val selectedDots = onAllNodes(originDot, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .count { it.config.getOrNull(SemanticsProperties.StateDescription) == "Selected" }
        assertEquals(0, selectedDots, "no single origin is shown as the selection's")
        onNodeWithTag("ciacola-doc-origin-mixed", useUnmergedTree = true).assertIsDisplayed()
    }
}

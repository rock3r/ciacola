package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every number field in the Design inspector has an accessible name a screen reader can say (#504).
 * The Layout grid shows short labels and icons (`X`, `W`, and icons for Rotation and Scale); its fields
 * are named in words.
 *
 * With `CIACOLA_A11Y_RECORD` set to a file path, the test writes the Layout section's semantics there.
 */
@OptIn(ExperimentalTestApi::class)
class DesignInspectorNumberNamesTest {

    private fun ComposeUiTest.showInspectorFor(nodeId: String): DocumentElementInspectorController {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode(nodeId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 1400.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.numberInputs(): List<SemanticsNode> =
        onAllNodes(
            SemanticsMatcher("is a number field") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("ciacola-scrub-input-") == true },
            useUnmergedTree = true,
        ).fetchSemanticsNodes()

    private fun SemanticsNode.name(): String? = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()

    private fun SemanticsNode.tag(): String = config.getOrNull(SemanticsProperties.TestTag).orEmpty()

    @Test
    fun theLayoutFieldsAreNamedInWordsNotByTheirShortLabels() = runComposeUiTest {
        showInspectorFor("b")
        val section = onNodeWithTag("ciacola-doc-inspector-frame-section", useUnmergedTree = true)
        System.getenv("CIACOLA_A11Y_RECORD")?.let { path ->
            val inputs = numberInputs().joinToString("\n") { node ->
                val text = node.config.getOrNull(SemanticsProperties.EditableText)?.text
                "${node.tag().removePrefix("ciacola-scrub-input-")}: name=${node.name()} value=$text"
            }
            File(path).apply { parentFile?.mkdirs() }.writeText(
                "Design inspector, rectangle selected. Number fields (tag: accessible name, value):\n$inputs\n\n" +
                    "Layout section, unmerged semantics tree:\n${section.printToString(maxDepth = Int.MAX_VALUE)}\n",
            )
        }
        val names = numberInputs().associate { it.tag().removePrefix("ciacola-scrub-input-") to it.name() }
        assertEquals("X position", names["ciacola-doc-frame-x"])
        assertEquals("Y position", names["ciacola-doc-frame-y"])
        assertEquals("Width", names["ciacola-doc-frame-w"])
        assertEquals("Height", names["ciacola-doc-frame-h"])
        assertEquals("Rotation", names["ciacola-doc-rotation"])
        assertEquals("Scale", names["ciacola-doc-scale"])
    }

    @Test
    fun everyNumberFieldForTextAndShapesHasAWordForAName() = runComposeUiTest {
        val controller = showInspectorFor("a")
        for (nodeId in listOf("a", "b", "c")) {
            runOnIdle { controller.selectNode(nodeId) }
            waitForIdle()
            val inputs = numberInputs()
            assertTrue(inputs.isNotEmpty(), "the inspector for $nodeId shows number fields")
            for (node in inputs) {
                val name = node.name().orEmpty()
                assertTrue(
                    name.count { it.isLetter() } >= 3,
                    "${node.tag()} for $nodeId has a name a screen reader can say, was `$name`",
                )
            }
        }
    }
}

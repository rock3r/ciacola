package dev.sebastiano.ciacola.inspector

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test

/** Morph by moved to the Animate pane's Morph section (#596): the Design pane no longer shows it. */
@OptIn(ExperimentalTestApi::class)
class DesignHasNoMorphByTest {

    private fun document() = DeckDocument(
        id = "design-morph",
        title = "Design morph",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(
                    NodeSpec(
                        id = "headline",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 900.0, h = 100.0),
                        text = TextPayload(RichTextValue.Plain("A headline"), morph = TextMorphSpec(by = MorphBy.Word)),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun `the Design pane's Text section has no Morph by control`() = runComposeUiTest {
        val controller = DocumentElementInspectorController(DeckDocumentStore(document(), initialLoad = DeckLoadState.Loaded))
        controller.selectLocation("s1", 0)
        controller.selectNode("headline")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(388.dp, 4000.dp)) { DocumentElementInspectorUi(controller = controller) }
            }
        }
        waitForIdle()

        // The Text section is there.
        onNodeWithTag("ciacola-doc-text-italic", useUnmergedTree = true).assertExists()
        onNodeWithText("Morph by", useUnmergedTree = true).assertDoesNotExist()
        for (option in listOf("whole", "paragraph", "word", "character")) {
            onNodeWithTag("ciacola-doc-text-morph-$option", useUnmergedTree = true).assertDoesNotExist()
        }
    }
}

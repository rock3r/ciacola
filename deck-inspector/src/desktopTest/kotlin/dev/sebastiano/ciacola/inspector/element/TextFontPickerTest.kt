package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Design → Text → Font (#34): the menu lists Theme default, the deck's own families and the
 * built-in families the deck lacks. Picking a built-in family declares it and sets the font in one
 * undo step.
 */
@OptIn(ExperimentalTestApi::class)
class TextFontPickerTest {

    private val doc = DeckDocument(
        id = "text-fonts",
        title = "Text fonts",
        defaultTheme = "dark",
        fonts = BundledFontCatalog.Inter,
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(
                    NodeSpec(
                        id = "t",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 200.0),
                        text = TextPayload(value = RichTextValue.Plain("Hello"), style = "body"),
                    ),
                ),
            ),
        ),
    )

    private fun ComposeUiTest.openFontMenu(vararg runs: TextRun): DeckDocumentStore {
        val slide = doc.slides.single()
        val text = slide.nodes.single().text!!.let { if (runs.isEmpty()) it else it.copy(value = RichTextValue.Runs(runs.toList())) }
        val shown = doc.copy(slides = listOf(slide.copy(nodes = listOf(slide.nodes.single().copy(text = text)))))
        val store = DeckDocumentStore(shown, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode("t")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-text-font-dropdown", useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        return store
    }

    private fun ComposeUiTest.item(tag: String) = onNode(hasClickAction() and hasAnyDescendant(hasTestTag(tag)), useUnmergedTree = true)

    private fun ComposeUiTest.has(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `the menu groups the deck's fonts and the built-in ones`() = runComposeUiTest {
        openFontMenu()
        assertTrue(has("ciacola-doc-text-font-item-default"))
        assertTrue(has("ciacola-doc-text-font-item-deck-Inter"))
        assertFalse(has("ciacola-doc-text-font-item-builtin-Inter"), "a declared family is not offered again")
        assertTrue(has("ciacola-doc-text-font-item-builtin-Fredoka"))
        assertTrue(has("ciacola-doc-text-font-item-builtin-JetBrains Mono"))
        assertFalse(has("ciacola-doc-text-font-item-builtin-Noto Emoji"), "the emoji fallback is not a text face")
        for (header in listOf("In this deck", "Built-in")) {
            assertTrue(onAllNodesWithText(header, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(), "missing $header")
        }
    }

    @Test
    fun `picking a built-in family declares it and sets the font in one undo step`() = runComposeUiTest {
        val store = openFontMenu()
        item("ciacola-doc-text-font-item-builtin-Fredoka").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals("Fredoka", store.document.slides.single().nodes.single().text?.font)
        assertTrue(BundledFontCatalog.Fredoka in store.document.fonts)
        assertEquals(BundledFontCatalog.Inter, store.document.fonts.take(BundledFontCatalog.Inter.size), "existing fonts keep their order")

        store.undo()
        waitForIdle()
        assertNull(store.document.slides.single().nodes.single().text?.font)
        assertEquals(BundledFontCatalog.Inter, store.document.fonts)
        assertFalse(store.canUndo, "the font and its declaration were one step")

        store.redo()
        waitForIdle()
        assertEquals("Fredoka", store.document.slides.single().nodes.single().text?.font)
        assertTrue(BundledFontCatalog.Fredoka in store.document.fonts)
    }

    @Test
    fun `the row shows the fonts that the words have`() {
        val fredoka = TextRun("Hello ", font = "Fredoka")
        for ((runs, shown) in listOf(
            listOf(fredoka, TextRun("world")) to "Mixed",
            listOf(fredoka, TextRun("world", font = "Fredoka")) to "Fredoka",
            listOf(TextRun("Hello ", italic = true), TextRun("world")) to "Theme default",
        )) runComposeUiTest {
            openFontMenu(*runs.toTypedArray())
            onNode(hasText(shown) and hasAnyAncestor(hasTestTag("ciacola-doc-text-font-dropdown")), useUnmergedTree = true).assertExists()
        }
    }

    @Test
    fun `picking a deck family only sets the font`() = runComposeUiTest {
        val store = openFontMenu()
        item("ciacola-doc-text-font-item-deck-Inter").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals("Inter", store.document.slides.single().nodes.single().text?.font)
        assertEquals(BundledFontCatalog.Inter, store.document.fonts)
    }
}

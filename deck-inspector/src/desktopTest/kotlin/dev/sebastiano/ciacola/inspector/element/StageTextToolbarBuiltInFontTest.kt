package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.DrawnFontWeights
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The built-in fonts in the Font list of the floating text toolbar, in a deck that does not declare them. */
@OptIn(ExperimentalTestApi::class)
class StageTextToolbarBuiltInFontTest {

    private fun deck(text: TextPayload = TextPayload(RichTextValue.Plain("Initial")), fonts: List<DeckFontDeclaration> = emptyList()) = DeckDocument(
        id = "toolbar-fonts",
        title = "Toolbar fonts",
        fonts = fonts,
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(NodeSpec(id = "t", frame = FrameSpec(x = 120.0, y = 300.0, w = 420.0, h = 80.0), text = text)),
            ),
        ),
    )

    private fun controller(doc: DeckDocument, beat: Int = 0) =
        DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", beat) }

    private val DeckDocument.text: TextPayload get() = slides.single().nodes.single().text!!

    private fun ComposeUiTest.showStage(controller: DocumentElementInspectorController) {
        val stageFocus = FocusRequester()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(
                        controller = controller,
                        stageScale = 0.5f,
                        onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } },
                    ) {
                        Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag("test-stage"))
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { controller.selectNode("t") }
        waitForIdle()
    }

    private fun ComposeUiTest.pickBuiltIn(family: String) {
        onNodeWithTag("ciacola-text-toolbar-font").performClick()
        waitForIdle()
        onNode(hasClickAction() and hasAnyDescendant(hasTestTag("ciacola-text-toolbar-font-choice-builtin-$family")), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }

    @Test
    fun `a built-in font for a selected text joins the deck in the same undo step`() = runComposeUiTest {
        val controller = controller(deck())
        showStage(controller)
        pickBuiltIn("Fredoka")
        assertEquals("Fredoka", controller.store.document.text.font)
        assertEquals(DeckFontFamilyChoices.builtInDeclarations("Fredoka"), controller.store.document.fonts)

        runOnIdle { controller.performUndo() }
        assertEquals(deck(), controller.store.document)
        assertTrue(!controller.store.canUndo, "the font and its declaration are one step")
    }

    @Test
    fun `a built-in font for selected words joins the deck, and Undo while editing removes it`() = runComposeUiTest {
        val controller = controller(deck())
        showStage(controller)
        onNodeWithTag("test-stage").requestFocus()
        onNodeWithTag("test-stage").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("t", controller.inlineEditingNodeId)
        val field = onNodeWithTag("ciacola-doc-inline-text-field")
        field.performKeyInput { withKeyDown(Key.ShiftLeft) { repeat(3) { pressKey(Key.DirectionLeft) } } }
        waitForIdle()

        pickBuiltIn("Fredoka")
        val formatted = RichTextValue.Runs(listOf(TextRun("Init"), TextRun("ial", font = "Fredoka")))
        assertEquals(formatted, controller.store.document.text.value)
        assertEquals(DeckFontFamilyChoices.builtInDeclarations("Fredoka"), controller.store.document.fonts)

        field.performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) } }
        waitForIdle()
        assertEquals(deck(), controller.store.document)

        pickBuiltIn("Fredoka")
        field.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertNull(controller.inlineEditingNodeId)
        assertEquals(formatted, controller.store.document.text.value)
        assertEquals(DeckFontFamilyChoices.builtInDeclarations("Fredoka"), controller.store.document.fonts)
        runOnIdle { controller.performUndo() }
        assertEquals(deck(), controller.store.document)
    }

    /** The weight of a text can come from an axis that the new font does not have. */
    private val weighted = TextPayload(RichTextValue.Plain("Initial"), font = "Roboto", axes = mapOf("wght" to 650.0, "wdth" to 80.0))

    private val builtIn = DeckFontFamilyChoices.builtInFamilies(listOf("Roboto"))

    @Test
    fun `a new built-in font changes a selected text as one that the deck has`() {
        for (family in builtIn) {
            val faces = DeckFontFamilyChoices.builtInDeclarations(family)
            for (beat in 0..1) {
                for (allBuilds in listOf(true, false)) {
                    fun after(fonts: List<DeckFontDeclaration>): DeckDocument {
                        val controller = controller(deck(weighted, fonts), beat).apply {
                            selectNode("t")
                            editAllBuilds = allBuilds
                        }
                        StageTextFormatOps.applyToBlock(controller, TextFormat.Font(family))
                        return controller.store.document
                    }
                    assertEquals(after(listOf(BundledFontCatalog.Roboto) + faces), after(listOf(BundledFontCatalog.Roboto)), "$family, build $beat, all $allBuilds")
                }
            }
        }
    }

    @Test
    fun `a new built-in font changes edited words as one that the deck has`() {
        for (family in builtIn) {
            val faces = DeckFontFamilyChoices.builtInDeclarations(family)
            for (range in listOf(0..7, 0..3)) {
                for (allBuilds in listOf(true, false)) {
                    fun after(fonts: List<DeckFontDeclaration>): DeckDocument {
                        val words = RichTextValue.Runs(listOf(TextRun("Ini", axes = mapOf("wght" to 800.0)), TextRun("tial")))
                        val doc = deck(weighted.copy(value = words), fonts)
                        val role = documentTextRoles(doc, null, DrawnFontWeights.AsRequested)(doc.text)
                        val step = InlineFormatStep(0, "Initial", range.first, range.last, TextFormat.Font(family), role)
                        return applyInlineSessionToDocument(doc, "s1", "t", 1, "Initial", "Initial", emptyList(), listOf(step), allBuilds).first
                    }
                    assertEquals(after(listOf(BundledFontCatalog.Roboto) + faces), after(listOf(BundledFontCatalog.Roboto)), "$family, $range, all $allBuilds")
                }
            }
        }
    }
}

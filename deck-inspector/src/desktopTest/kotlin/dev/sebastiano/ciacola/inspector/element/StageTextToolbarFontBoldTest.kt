package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.center
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DrawnFontWeights
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.document.TextFormatToggle
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Bold in the stage's text toolbar and on its key, in a font that has no bold (Nanum Pen Script) and one that has (Fredoka). */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class StageTextToolbarFontBoldTest {

    private val fontsDir = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
        .map { it.resolve("deck/src/desktopMain/resources") }
        .first { Files.isDirectory(it) }

    private var keysPassedOn = 0

    private fun controller(text: TextPayload, beats: Int = 1): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "font-bold",
            themes = mapOf("dark" to DeckThemeSpec()),
            defaultTheme = "dark",
            fonts = listOf(BundledFontCatalog.Fredoka, BundledFontCatalog.NanumPenScript),
            slides = listOf(
                SlideSpec(id = "s1", beats = List(beats) { BeatSpec() }, nodes = listOf(NodeSpec(id = "t", frame = FrameSpec(x = 120.0, y = 300.0, w = 420.0, h = 80.0), text = text))),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply {
            drawnFontWeights = documentDrawnFontWeights({ store.document }, { fontsDir })
            selectLocation("s1", beats - 1)
        }
    }

    private val DocumentElementInspectorController.text: TextPayload get() = store.document.slides.single().nodes.single().text!!

    private fun ComposeUiTest.show(controller: DocumentElementInspectorController) {
        val stageFocus = FocusRequester()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp).onKeyEvent { if (it.key == Key.B) keysPassedOn++; false }) {
                    DocumentStageDirectEditOverlay(
                        controller = controller,
                        stageScale = 0.5f,
                        onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } },
                    ) {
                        Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag(STAGE))
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { controller.selectNode("t") }
        waitForIdle()
        onNodeWithTag(STAGE).requestFocus()
    }

    private fun ComposeUiTest.pressBold(tag: String) {
        keysPassedOn = 0
        onNodeWithTag(tag).performKeyInput { withKeyDown(PrimaryModifierKey) { keyDown(Key.B) } }
        waitForIdle()
        assertEquals(0, keysPassedOn, "the bold key goes no further")
        onNodeWithTag(tag).performKeyInput { keyUp(Key.B) }
        waitForIdle()
    }

    private fun ComposeUiTest.boldState(): String? = onNodeWithTag(BOLD).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    @Test
    fun `bold is off and says why for a selected text whose font has no bold`() = runComposeUiTest {
        val text = TextPayload(value = RichTextValue.Plain("Hello"), font = "Nanum Pen Script", weight = 700)
        val controller = controller(text)
        show(controller)
        assertEquals("Off, Nanum Pen Script has no bold", boldState())
        onNodeWithTag(BOLD).assertIsNotEnabled()
        pressBold(STAGE)
        assertEquals(text, controller.text)
        assertFalse(controller.store.canUndo, "nothing to undo")
        onNodeWithTag(BOLD).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(3_000)
        waitForIdle()
        onNodeWithText("Nanum Pen Script has no bold").assertExists("the tooltip shows on the disabled button")
    }

    @Test
    fun `while editing bold changes only the words whose font has a bold`() = runComposeUiTest {
        val fixed = TextRun(text = "Hello ", font = "Nanum Pen Script")
        val controller = controller(TextPayload(value = RichTextValue.Runs(listOf(fixed, TextRun(text = "world"))), font = "Fredoka"))
        show(controller)
        onNodeWithTag(STAGE).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag(FIELD).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.A) } }
        waitForIdle()
        onNodeWithTag(BOLD).assertIsEnabled()
        pressBold(FIELD)
        assertEquals(RichTextValue.Runs(listOf(fixed, TextRun(text = "world", weight = 700))), controller.text.value)
        assertEquals("On", boldState())
    }

    @Test
    fun `with all builds bold leaves the words without a bold alone on every step`() = runComposeUiTest {
        val fixed = TextRun(text = "Hello ", font = "Nanum Pen Script")
        val controller = controller(TextPayload(value = RichTextValue.Runs(listOf(fixed, TextRun(text = "world"))), font = "Fredoka"), beats = 2)
        controller.editAllBuilds = true
        show(controller)
        onNodeWithTag(STAGE).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag(FIELD).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.A) } }
        waitForIdle()
        pressBold(FIELD)
        onNodeWithTag(FIELD).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals(RichTextValue.Runs(listOf(fixed, TextRun(text = "world", weight = 700))), controller.text.value)
    }

    @Test
    fun `with all builds the font on the active step decides whether the bold key does anything`() = runComposeUiTest {
        val controller = controller(TextPayload(value = RichTextValue.Plain("Hello"), font = "Fredoka"), beats = 3)
        show(controller)
        fun goTo(beat: Int) {
            runOnIdle {
                controller.selectLocation("s1", beat)
                controller.selectNode("t")
            }
            waitForIdle()
            onNodeWithTag(STAGE).requestFocus()
        }
        fun setFontOnThisBuild(beat: Int, font: String) {
            goTo(beat)
            runOnIdle {
                controller.editAllBuilds = false
                StageTextFormatOps.applyToBlock(controller, TextFormat.Font(font))
            }
        }
        setFontOnThisBuild(1, "Nanum Pen Script")
        setFontOnThisBuild(2, "Fredoka")
        val before = controller.store.document

        goTo(1)
        assertTrue(controller.editAllBuilds, "a new step starts with All builds")
        onNodeWithTag(BOLD).assertIsNotEnabled()
        pressBold(STAGE)
        assertEquals(before, controller.store.document, "no step changes from the one whose font has no bold")

        goTo(2)
        pressBold(STAGE)
        val node = controller.store.document.slides.single().nodes.single()
        assertEquals(listOf<Int?>(700, 700), listOf(0, 2).map { JsonMergePatch.resolveNodeAtBeat(node, it).text?.weight }, "the steps whose font has a bold")
    }

    @Test
    fun `at the caret bold follows the font chosen for the text typed next`() = runComposeUiTest {
        val controller = controller(TextPayload(value = RichTextValue.Plain("Hi"), font = "Nanum Pen Script"))
        show(controller)
        onNodeWithTag(STAGE).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag(BOLD).assertIsNotEnabled()
        pressBold(FIELD)
        assertEquals("Off, Nanum Pen Script has no bold", boldState())

        runOnIdle { StageTextToolbars.of(controller)!!.apply(TextFormat.Font("Fredoka")) }
        waitForIdle()
        onNodeWithTag(BOLD).assertIsEnabled()
        pressBold(FIELD)
        assertEquals("On", boldState())
        onNodeWithTag(FIELD).performTextInput("!")
        waitForIdle()
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Hi"), TextRun(text = "!", font = "Fredoka", weight = 700))), controller.text.value)
    }

    /** `Brush` has a regular and a bold upright, and only a regular italic. `Pen` has one weight. */
    private val brushAndPen = DrawnFontWeights { font, weight, _, italic -> if (font == "Pen" || italic) 400 else weight.coerceIn(400, 700) }

    private fun ComposeUiTest.editAtTheEnd(text: TextPayload): DocumentElementInspectorController {
        val controller = controller(text).apply { drawnFontWeights = brushAndPen }
        show(controller)
        onNodeWithTag(STAGE).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.fromToolbar(controller: DocumentElementInspectorController, action: StageTextToolbarState.() -> Unit) {
        runOnIdle { StageTextToolbars.of(controller)!!.action() }
        waitForIdle()
    }

    @Test
    fun `at the caret bold follows italic turned on or off for the text typed next`() = runComposeUiTest {
        val controller = editAtTheEnd(TextPayload(value = RichTextValue.Plain("Hi"), font = "Brush", italic = true))
        assertEquals("Off, Brush has no bold italic", boldState())
        fromToolbar(controller) { toggle(TextFormatToggle.Italic) }
        onNodeWithTag(BOLD).assertIsEnabled()
        assertEquals("Off", boldState())
        pressBold(FIELD)
        assertEquals("On", boldState())
        onNodeWithTag(FIELD).performTextInput("!")
        waitForIdle()
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Hi"), TextRun(text = "!", italic = false, weight = 700))), controller.text.value)
        assertEquals("On", boldState())

        fromToolbar(controller) { toggle(TextFormatToggle.Italic) }
        onNodeWithTag(BOLD).assertIsNotEnabled()
        assertEquals("Off, Brush has no bold italic", boldState())
    }

    @Test
    fun `at the caret bold follows a font and italic chosen together`() = runComposeUiTest {
        val controller = editAtTheEnd(TextPayload(value = RichTextValue.Plain("Hi"), font = "Pen", italic = true))
        fromToolbar(controller) { apply(TextFormat.Font("Brush")) }
        assertEquals("Off, Brush has no bold italic", boldState())
        fromToolbar(controller) { toggle(TextFormatToggle.Italic) }
        onNodeWithTag(BOLD).assertIsEnabled()
        pressBold(FIELD)
        onNodeWithTag(FIELD).performTextInput("!")
        waitForIdle()
        val typed = TextRun(text = "!", font = "Brush", italic = false, weight = 700)
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Hi"), typed)), controller.text.value)
    }

    @Test
    fun `at the caret bold waits while italic without a bold is on`() = runComposeUiTest {
        val controller = editAtTheEnd(TextPayload(value = RichTextValue.Plain("Hi"), font = "Brush"))
        pressBold(FIELD)
        fromToolbar(controller) { toggle(TextFormatToggle.Italic) }
        assertEquals("Off, Brush has no bold italic", boldState())
        fromToolbar(controller) { toggle(TextFormatToggle.Italic) }
        assertEquals("On", boldState(), "bold comes back with the upright")
        fromToolbar(controller) { toggle(TextFormatToggle.Italic) }
        onNodeWithTag(FIELD).performTextInput("!")
        waitForIdle()
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Hi"), TextRun(text = "!", italic = true))), controller.text.value)
    }

    @Test
    fun `while editing a bold key that can change nothing leaves no undo step`() = runComposeUiTest {
        val controller = controller(TextPayload(value = RichTextValue.Plain("Hi"), font = "Nanum Pen Script"))
        show(controller)
        onNodeWithTag(STAGE).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag(FIELD).performTextInput("!")
        onNodeWithTag(FIELD).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.A) } }
        waitForIdle()
        pressBold(FIELD)
        onNodeWithTag(FIELD).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) } }
        waitForIdle()
        assertEquals("Hi", controller.text.value.plainText, "one undo takes back the typing")
    }

    private companion object {
        const val STAGE = "stage"
        const val FIELD = "ciacola-doc-inline-text-field"
        const val BOLD = "ciacola-text-toolbar-bold"
    }
}

package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.KeyInjectionScope
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DrawnFontWeights
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextFormatEdits
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * "Theme default", "Style size" and the colour's "Clear" on some words of a text that has its own font,
 * size and colour: the words get the values of the text style, and the menus show them as such.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class StyleValuesOnSelectedWordsTest {

    private val theme = DeckThemeSpec(
        typography = mapOf(
            "title" to TextStyleOverride(font = "Nanum Pen Script", size = 90.0, color = "accent"),
            "caption" to TextStyleOverride(font = "Fredoka", size = 20.0, color = "danger"),
        ),
    )

    private val own = TextPayload(value = RichTextValue.Plain("Hello world"), style = "title", font = "Fredoka", size = 48.0, color = "positive")

    private fun document(
        text: TextPayload,
        beats: List<BeatSpec> = listOf(BeatSpec()),
        fonts: List<DeckFontDeclaration> = listOf(BundledFontCatalog.Fredoka, BundledFontCatalog.NanumPenScript),
        builds: List<Build> = emptyList(),
    ) = DeckDocument(
        id = "style-values",
        themes = mapOf("dark" to theme),
        defaultTheme = "dark",
        fonts = fonts,
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = beats,
                nodes = listOf(NodeSpec(id = "t", frame = FrameSpec(x = 120.0, y = 300.0, w = 600.0, h = 120.0), text = text, builds = builds)),
            ),
        ),
    )

    private fun DeckDocument.text(beat: Int = 0): TextPayload = JsonMergePatch.resolveNodeAtBeat(slides.single().nodes.single(), beat).text!!

    /** [text] after [format] on `[start, end)`, as the stage editor applies it. */
    private fun apply(text: TextPayload, start: Int, end: Int, format: TextFormat, doc: DeckDocument = document(text)): TextPayload {
        val role = documentTextRoles(doc, null, DrawnFontWeights.AsRequested)(text)
        return RichTextFormatEdits.applyToRange(text, start, end, format, role)
    }

    private fun runs(vararg runs: TextRun) = RichTextValue.Runs(runs.toList())

    @Test
    fun `selected words get the values of the style`() {
        assertEquals(runs(TextRun(text = "Hello", font = "Nanum Pen Script"), TextRun(text = " world")), apply(own, 0, 5, TextFormat.Font(null)).value)
        assertEquals(runs(TextRun(text = "Hello", size = 90.0), TextRun(text = " world")), apply(own, 0, 5, TextFormat.Size(null)).value)
        assertEquals(runs(TextRun(text = "Hello", color = "accent"), TextRun(text = " world")), apply(own, 0, 5, TextFormat.Color(null)).value)
    }

    @Test
    fun `the block keeps its own values`() {
        val changed = apply(own, 0, 5, TextFormat.Font(null))
        assertEquals(own, changed.copy(value = own.value))
    }

    @Test
    fun `nothing is written when the text sets no value of its own`() {
        val plain = TextPayload(value = RichTextValue.Plain("Hello world"), style = "title")
        val formatted = plain.copy(value = runs(TextRun(text = "Hello", font = "Fredoka", size = 48.0, color = "positive"), TextRun(text = " world")))
        val cleared = listOf<TextFormat>(TextFormat.Font(null), TextFormat.Size(null), TextFormat.Color(null)).fold(formatted) { text, format -> apply(text, 0, 5, format) }
        assertEquals(plain, cleared)
    }

    @Test
    fun `the whole text drops its own values`() {
        val mixed = own.copy(value = runs(TextRun(text = "Hello", size = 90.0), TextRun(text = " world")))
        assertEquals(own.copy(size = null), apply(mixed, 0, 11, TextFormat.Size(null)))
        assertEquals(own.copy(font = null), apply(own, 0, 11, TextFormat.Font(null)))
        assertEquals(own.copy(color = null), apply(own, 0, 11, TextFormat.Color(null)))
    }

    @Test
    fun `a selection over several paragraphs gets them on every word`() {
        val text = own.copy(value = runs(TextRun(text = "One\nTw", size = 30.0), TextRun(text = "o\nThree")))
        assertEquals(
            runs(TextRun(text = "On", size = 30.0), TextRun(text = "e\nTwo\nTh", size = 90.0), TextRun(text = "ree")),
            apply(text, 2, 10, TextFormat.Size(null)).value,
        )
    }

    @Test
    fun `a text without a style gets the values of the basic look`() {
        val text = own.copy(style = null)
        val doc = document(text, fonts = listOf(BundledFontCatalog.Fredoka) + BundledFontCatalog.Inter)
        val size = DocumentThemeResolver.resolveTextStyle(null, theme).size
        assertEquals(runs(TextRun(text = "Hello", size = size), TextRun(text = " world")), apply(text, 0, 5, TextFormat.Size(null), doc).value)
        assertEquals(runs(TextRun(text = "Hello", font = "Inter"), TextRun(text = " world")), apply(text, 0, 5, TextFormat.Font(null), doc).value)
        // The stage draws text without a colour in the "ink" token.
        assertEquals(runs(TextRun(text = "Hello", color = "ink"), TextRun(text = " world")), apply(text, 0, 5, TextFormat.Color(null), doc).value)
    }

    @Test
    fun `a deck without fonts gets no font name`() {
        val text = own.copy(style = null)
        val doc = document(text, fonts = emptyList())
        assertEquals(doc, themeDefault(doc))
    }

    /** [doc] after "Theme default" on "Hello". */
    private fun themeDefault(doc: DeckDocument): DeckDocument {
        val role = documentTextRoles(doc, null, DrawnFontWeights.AsRequested)(doc.text())
        return RichTextFormatEdits.formatTextNode(doc, "s1", "t", beat = 0, start = 0, end = 5, format = TextFormat.Font(null), role = role)
    }

    @Test
    fun `a default font that the deck does not declare joins its fonts`() {
        for ((style, faces) in listOf(null to BundledFontCatalog.Inter, "code" to BundledFontCatalog.JetBrainsMono)) {
            val doc = document(own.copy(style = style))
            val changed = themeDefault(doc)
            val family = faces.first().family
            assertEquals(runs(TextRun(text = "Hello", font = family), TextRun(text = " world")), changed.text().value)
            assertEquals(doc.fonts + faces, changed.fonts)
            assertEquals(emptyList(), DeckDocumentCodec.validate(changed).filter { it.code == "UNKNOWN_FONT" || it.code.startsWith("FONT_") })
            assertEquals(listOf<String?>(null), toolbarValuesFor(changed, changed.text(), 0, 5).ownFonts)
            assertEquals(changed, themeDefault(changed), "a second time adds nothing")
        }
    }

    @Test
    fun `a deck's own font with the name of a default font stays as it is`() {
        val ownMono = DeckFontDeclaration(family = "JetBrainsMono", src = "fonts/mine/Mono.ttf", weight = 400)
        val doc = document(own.copy(style = "code"), fonts = listOf(BundledFontCatalog.Fredoka, ownMono))
        val changed = themeDefault(doc)
        assertEquals(runs(TextRun(text = "Hello", font = "JetBrainsMono"), TextRun(text = " world")), changed.text().value)
        assertEquals(doc.fonts, changed.fonts)
    }

    @Test
    fun `the font joins only when a word names it`() {
        // The text has no font of its own, so its words follow the style without a name.
        val follows = document(own.copy(style = null, font = null, value = runs(TextRun(text = "Hello", font = "Fredoka"), TextRun(text = " world"))))
        val changed = themeDefault(follows)
        assertEquals(RichTextValue.Plain("Hello world"), changed.text().value)
        assertEquals(follows.fonts, changed.fonts)
        val named = document(own)
        assertEquals(named.fonts, themeDefault(named).fonts, "the theme names the font of this style")
    }

    @Test
    fun `with All builds the font joins once`() {
        val code = Build.Change(beat = 1, set = JsonObject(mapOf("text" to JsonObject(mapOf("style" to JsonPrimitive("code"))))))
        val doc = document(own.copy(style = null), beats = List(3) { BeatSpec() }, builds = listOf(code))
        val roles = documentTextRoles(doc, null, DrawnFontWeights.AsRequested)
        val changed = RichTextFormatEdits.formatTextNodeOnAllBeats(doc, "s1", "t", "Hello world", 0, 5, TextFormat.Font(null), roles)
        assertEquals(runs(TextRun(text = "Hello", font = "Inter"), TextRun(text = " world")), changed.text(0).value)
        assertEquals(runs(TextRun(text = "Hello", font = "JetBrains Mono"), TextRun(text = " world")), changed.text(2).value)
        assertEquals(doc.fonts + BundledFontCatalog.Inter + BundledFontCatalog.JetBrainsMono, changed.fonts)
    }

    @Test
    fun `each build step gets the values of its own style`() {
        val caption = Build.Change(beat = 1, set = JsonObject(mapOf("text" to JsonObject(mapOf("style" to JsonPrimitive("caption"))))))
        val doc = document(own, beats = List(2) { BeatSpec() }, builds = listOf(caption))
        val roles = documentTextRoles(doc, null, DrawnFontWeights.AsRequested)
        val changed = RichTextFormatEdits.formatTextNodeOnAllBeats(doc, "s1", "t", "Hello world", 0, 5, TextFormat.Size(null), roles)
        assertEquals(runs(TextRun(text = "Hello", size = 90.0), TextRun(text = " world")), changed.text(0).value)
        assertEquals(runs(TextRun(text = "Hello", size = 20.0), TextRun(text = " world")), changed.text(1).value)
    }

    @Test
    fun `the menus show the words as following the style`() {
        val formats = listOf<TextFormat>(TextFormat.Font(null), TextFormat.Size(null), TextFormat.Color(null))
        val text = formats.fold(own) { text, format -> apply(text, 0, 5, format) }
        val words = toolbarValuesFor(document(text), text, 0, 5)
        assertEquals(listOf<String?>(null), words.ownFonts)
        assertEquals(listOf<Double?>(null), words.ownSizes)
        assertEquals(listOf<String?>("Nanum Pen Script"), words.fonts)
        assertEquals(listOf(90.0), words.sizes)
        assertEquals(listOf<String?>("accent"), words.colors)
        val rest = toolbarValuesFor(document(text), text, 6, 11)
        assertEquals(listOf<String?>("Fredoka"), rest.ownFonts)
        assertEquals(listOf<Double?>(48.0), rest.ownSizes)
        assertEquals(listOf<String?>("positive"), rest.colors)
    }

    @Test
    fun `the menus show the values of the style for the text typed next`() {
        val pending = mapOf<Class<out TextFormat>, TextFormat>(
            TextFormat.Font::class.java to TextFormat.Font(null),
            TextFormat.Size::class.java to TextFormat.Size(null),
            TextFormat.Color::class.java to TextFormat.Color(null),
        )
        val caret = toolbarValuesFor(document(own), own, 3, 3, pendingValue = { pending[it] })
        assertEquals(listOf<String?>(null), caret.ownFonts)
        assertEquals(listOf<Double?>(null), caret.ownSizes)
        assertEquals(listOf<String?>("Nanum Pen Script"), caret.fonts)
        assertEquals(listOf(90.0), caret.sizes)
        assertEquals(listOf<String?>("accent"), caret.colors)
    }

    // --- In the editor ------------------------------------------------------------------------------

    private fun controller(text: TextPayload) =
        DocumentElementInspectorController(DeckDocumentStore(document(text), initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", 0) }

    private fun ComposeUiTest.openEditor(controller: DocumentElementInspectorController) {
        val stageFocus = FocusRequester()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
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
        onNodeWithTag(STAGE).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("t", controller.inlineEditingNodeId)
    }

    private fun ComposeUiTest.keys(block: KeyInjectionScope.() -> Unit) {
        onNodeWithTag(FIELD).performKeyInput(block)
        waitForIdle()
    }

    private fun ComposeUiTest.pick(menu: String) {
        onNodeWithTag("$TOOLBAR-$menu").performClick()
        waitForIdle()
        onNodeWithTag("$TOOLBAR-$menu-choice-default", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    /** The rows that the [menu] of the toolbar shows as selected. */
    private fun ComposeUiTest.selectedIn(controller: DocumentElementInspectorController, menu: String): List<String> {
        onNodeWithTag("$TOOLBAR-$menu").performClick()
        waitForIdle()
        val rows = onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true) and hasAnyAncestor(hasTestTag("$TOOLBAR-$menu-popup")))
            .fetchSemanticsNodes()
            .map { row -> row.config[SemanticsProperties.Text].joinToString("") { it.text } }
        runOnIdle { StageTextToolbars.of(controller)!!.openPicker = null }
        waitForIdle()
        return rows
    }

    @Test
    fun `the menu entries change the selected words and are then selected`() = runComposeUiTest {
        val controller = controller(own)
        openEditor(controller)
        keys { withKeyDown(Key.ShiftLeft) { repeat(5) { pressKey(Key.DirectionLeft) } } }
        pick("font")
        pick("size")
        assertEquals(listOf("Theme default"), selectedIn(controller, "font"))
        assertEquals(listOf("Style size"), selectedIn(controller, "size"))
        keys { pressKey(Key.Escape) }
        assertEquals(
            own.copy(value = runs(TextRun(text = "Hello "), TextRun(text = "world", font = "Nanum Pen Script", size = 90.0))),
            controller.store.document.text(),
        )
    }

    @Test
    fun `the text typed next gets the values of the style`() = runComposeUiTest {
        val controller = controller(own)
        openEditor(controller)
        runOnIdle {
            for (format in listOf<TextFormat>(TextFormat.Font(null), TextFormat.Size(null), TextFormat.Color(null))) StageTextToolbars.of(controller)!!.apply(format)
        }
        waitForIdle()
        onNodeWithTag(FIELD).performTextInput("!")
        waitForIdle()
        assertEquals(listOf("Theme default"), selectedIn(controller, "font"))
        assertEquals(listOf("Style size"), selectedIn(controller, "size"))
        keys { pressKey(Key.Escape) }
        assertEquals(
            own.copy(value = runs(TextRun(text = "Hello world"), TextRun(text = "!", font = "Nanum Pen Script", size = 90.0, color = "accent"))),
            controller.store.document.text(),
        )
    }

    @Test
    fun `the whole text keeps its weight in the static font of the style`() = runComposeUiTest {
        val controller = controller(own.copy(axes = mapOf("wght" to 650.0)))
        val before = controller.store.document
        openEditor(controller)
        keys { withKeyDown(PrimaryModifierKey) { pressKey(Key.A) } }
        pick("font")
        keys { pressKey(Key.Escape) }
        assertEquals(own.copy(font = null, weight = 650), controller.store.document.text())
        runOnIdle { controller.performUndo() }
        waitForIdle()
        assertEquals(before, controller.store.document)
    }

    @Test
    fun `the words and the default font come and go in one undo step`() = runComposeUiTest {
        val controller = controller(own.copy(style = null))
        val before = controller.store.document
        openEditor(controller)
        keys { withKeyDown(Key.ShiftLeft) { repeat(5) { pressKey(Key.DirectionLeft) } } }
        pick("font")
        assertEquals(listOf("Theme default"), selectedIn(controller, "font"))
        keys { pressKey(Key.Escape) }
        val after = controller.store.document
        assertEquals(runs(TextRun(text = "Hello "), TextRun(text = "world", font = "Inter")), after.text().value)
        assertEquals(before.fonts + BundledFontCatalog.Inter, after.fonts)
        runOnIdle { controller.performUndo() }
        waitForIdle()
        assertEquals(before, controller.store.document)
    }

    private companion object {
        const val STAGE = "test-stage"
        const val FIELD = "ciacola-doc-inline-text-field"
        const val TOOLBAR = "ciacola-text-toolbar"
    }
}

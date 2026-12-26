package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.skiko.hostOs
import org.junit.Rule

/**
 * The floating text toolbar in a real Studio window, in dark and light (#162, phase 3). A real
 * double-click edits the headline, real keys select its last word, and real clicks on the toolbar
 * set the word's colour, size and font and the text style. `Esc` leaves editing and keeps all of
 * it, and `⌘Z` (`Ctrl+Z`) then takes the changes back one at a time.
 *
 * Crops of the window around the text and the toolbar (and its open list) are saved as evidence;
 * their paths are printed as `TEXT_TOOLBAR_EVIDENCE`. Set `CIACOLA_TEXT_TOOLBAR_EVIDENCE_DIR` to
 * save them somewhere else.
 */
class InPlaceTextToolbarSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun toolbarFormatsTheSelectionInDarkTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        drive(DeckThemePreset.StageDark)
    }

    @Test
    fun toolbarFormatsTheSelectionInLightTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        drive(DeckThemePreset.KeynoteLight)
    }

    @Test
    fun narrowStageMovesThePickersIntoMoreInDarkTheme(): Unit = runSpectreTest(timeout = 150.seconds) {
        driveNarrow(DeckThemePreset.StageDark)
    }

    @Test
    fun narrowStageMovesThePickersIntoMoreInLightTheme(): Unit = runSpectreTest(timeout = 150.seconds) {
        driveNarrow(DeckThemePreset.KeynoteLight)
    }

    /**
     * A small portrait deck (720 × 1280) has a narrow stage. The toolbar of the selected headline moves its
     * pickers into More and keeps Bold, Italic, Underline, Strikethrough and Color. A real click on
     * More, then on Text style, sets the Title style on the whole text.
     */
    private suspend fun driveNarrow(preset: DeckThemePreset) {
        val themeName = if (preset == DeckThemePreset.KeynoteLight) "light" else "dark"
        val studio = qa.launchStudio(
            preset = preset,
            worker = "text-toolbar-narrow-$themeName",
            useDeckDefaultTheme = true,
            documentFactory = { portrait(themeName) to deckSpecimens { } },
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi { elementController.selectNode("headline") }
            settle()
            automator.waitForNode(tag = TOOLBAR, timeout = 5.seconds)
            automator.waitForNode(tag = "$TOOLBAR-more", timeout = 5.seconds)
            val bar = checkNotNull(automator.findOneByTestTag(TOOLBAR)?.boundsOnScreen)
            println("TEXT_TOOLBAR_NARROW toolbar=$bar")
            for (tag in listOf("bold", "italic", "underline", "strike", "color")) {
                assertTrue(automator.findOneByTestTag("$TOOLBAR-$tag") != null, "$tag stays on the toolbar")
            }
            val headlineBounds = checkNotNull(stageText(HEADLINE, exact = true).boundsOnScreen)
            saveCrop(themeName, "8-narrow", headlineBounds)

            openMenu("more")
            saveCrop(themeName, "9-narrow-more-open", headlineBounds, "$TOOLBAR-more-popup")
            automator.click(menuItem("more", "Text style: None"))
            settle()
            automator.waitForNode(tag = "$TOOLBAR-style-popup", timeout = 5.seconds)
            automator.click(menuItem("style", "Title"))
            automator.waitUntil(description = "the block uses the Title style", timeout = 5.seconds) { headline()?.style == "title" }
            primary(KeyEvent.VK_Z)
            automator.waitUntil(description = "one undo takes the style back", timeout = 5.seconds) { headline()?.style == null }
        }
    }

    /** The same headline on a portrait stage, which leaves the toolbar too little width for its pickers. */
    private fun portrait(themeName: String): DeckDocument = fixture(themeName).let { doc ->
        doc.copy(
            stage = StageSize(width = 720, height = 1280),
            slides = doc.slides.map { slide ->
                slide.copy(nodes = slide.nodes.map { it.copy(frame = FrameSpec(x = 60.0, y = 560.0, w = 600.0, h = 200.0), text = it.text?.copy(size = 64.0)) })
            },
        )
    }

    private fun fixture(themeName: String): DeckDocument = DeckDocument(
        id = "text-toolbar-fixture",
        title = "Text Toolbar Fixture",
        defaultTheme = themeName,
        themes = mapOf(themeName to DeckThemeSpec(preset = if (themeName == "light") "keynoteLight" else "stageDark")),
        fonts = listOf(DeckFontDeclaration(family = "JetBrains Mono", src = "fonts/JetBrainsMono-Regular.ttf", weight = 400)),
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Text toolbar",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "headline",
                        frame = FrameSpec(x = 260.0, y = 460.0, w = 1400.0, h = 240.0),
                        text = TextPayload(value = RichTextValue.Plain(HEADLINE), size = 96.0),
                    ),
                ),
            ),
        ),
    )

    private suspend fun drive(preset: DeckThemePreset) {
        val themeName = if (preset == DeckThemePreset.KeynoteLight) "light" else "dark"
        val studio = qa.launchStudio(
            preset = preset,
            worker = "text-toolbar-$themeName",
            useDeckDefaultTheme = true,
            documentFactory = { fixture(themeName) to deckSpecimens { } },
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            automator.click(checkNotNull(automator.findOneByTestTag("ciacola-studio-tab-element")))
            settle()
            assertEquals(StudioInspectorTab.Element, studioWorkspace.activeTab)
            val headlineBounds = checkNotNull(stageText(HEADLINE, exact = true).boundsOnScreen)
            saveCrop(themeName, "1-before", headlineBounds)

            for (attempt in 1..3) {
                val headline = stageText(HEADLINE, exact = true).centerOnScreen
                awtClick(headline, buttonMask = InputEvent.BUTTON1_DOWN_MASK)
                delay(60)
                awtClick(headline, buttonMask = InputEvent.BUTTON1_DOWN_MASK)
                val opened = runCatching { automator.waitForNode(tag = "ciacola-doc-inline-text-editor", timeout = 3.seconds) }.isSuccess
                if (opened) break
                check(attempt < 3) { "a double-click on the headline opens the in-place editor" }
                delay(500)
            }
            automator.waitUntil(description = "in-place editor focused", timeout = 5.seconds) {
                automator.findOneByTestTag(FIELD)?.isFocused == true
            }
            delay(120)

            // Select the last word, "stage", with real Shift+Left presses from the end.
            tap(KeyEvent.VK_END)
            withHeldKey(KeyEvent.VK_SHIFT) { repeat(5) { tap(KeyEvent.VK_LEFT) } }
            automator.waitForNode(tag = TOOLBAR, timeout = 5.seconds)
            settle()
            val toolbar = checkNotNull(automator.findOneByTestTag(TOOLBAR)?.boundsOnScreen)
            assertTrue(toolbar.y + toolbar.height <= headlineBounds.y + 2, "the toolbar sits above the text: $toolbar, $headlineBounds")
            saveCrop(themeName, "2-toolbar-editing", headlineBounds)

            // Colour: a theme colour from the popover.
            openPicker("color", "ciacola-text-toolbar-color-token-accent")
            saveCrop(themeName, "3-color-open", headlineBounds, "ciacola-text-toolbar-color-popover")
            automator.click(checkNotNull(automator.findOneByTestTag("ciacola-text-toolbar-color-token-accent")))
            automator.waitUntil(description = "the word turns the accent colour", timeout = 5.seconds) { lastRun()?.color == "accent" }
            closePopoverIfOpen("ciacola-text-toolbar-color-popover")
            assertEquals("headline", elementController.inlineEditingNodeId, "the colour keeps the edit open")
            val afterColor = store.document

            // Size from the Size list.
            openMenu("size")
            saveCrop(themeName, "4-size-open", headlineBounds, "$TOOLBAR-size-popup")
            automator.click(menuItem("size", "120"))
            automator.waitUntil(description = "the word is 120 tall", timeout = 5.seconds) { lastRun()?.size == 120.0 }
            val afterSize = store.document

            // Font from the Font list (the deck's declared families).
            openMenu("font")
            saveCrop(themeName, "5-font-open", headlineBounds, "$TOOLBAR-font-popup")
            automator.click(menuItem("font", "JetBrains Mono"))
            automator.waitUntil(description = "the word uses the mono font", timeout = 5.seconds) { lastRun()?.font == "JetBrains Mono" }
            val afterFont = store.document

            // A predefined text style for the whole block.
            openMenu("style")
            saveCrop(themeName, "6-style-open", headlineBounds, "$TOOLBAR-style-popup")
            automator.click(menuItem("style", "Title"))
            automator.waitUntil(description = "the block uses the Title style", timeout = 5.seconds) { headline()?.style == "title" }
            automator.waitUntil(description = "the text has the keyboard again", timeout = 5.seconds) {
                automator.findOneByTestTag(FIELD)?.isFocused == true
            }
            assertEquals("headline", elementController.inlineEditingNodeId)

            // ⌥F10 moves the keyboard to the toolbar. There ⌘Z and ⇧⌘Z step the edit's own history.
            withHeldKey(KeyEvent.VK_ALT) { tap(KeyEvent.VK_F10) }
            automator.waitUntil(description = "the toolbar has the keyboard", timeout = 5.seconds) {
                automator.findOneByTestTag(TOOLBAR)?.isFocused == true
            }
            primary(KeyEvent.VK_Z)
            automator.waitUntil(description = "undo in the toolbar takes back the style", timeout = 5.seconds) { headline()?.style == null }
            withHeldKey(KeyEvent.VK_SHIFT) { primary(KeyEvent.VK_Z) }
            automator.waitUntil(description = "redo in the toolbar brings the style back", timeout = 5.seconds) { headline()?.style == "title" }

            // A real click back into the edited text gives it the keyboard and keeps the edit open.
            val text = checkNotNull(stageText(HEADLINE, exact = true).boundsOnScreen)
            awtClick(Point(text.x + text.width / 4, text.y + text.height / 2), buttonMask = InputEvent.BUTTON1_DOWN_MASK)
            automator.waitUntil(description = "the text has the keyboard after the click", timeout = 5.seconds) {
                automator.findOneByTestTag(FIELD)?.isFocused == true
            }
            delay(300)
            assertEquals("headline", elementController.inlineEditingNodeId, "a click back into the text keeps the edit open")
            val done = headline()

            // Esc leaves editing and keeps every change.
            tap(KeyEvent.VK_ESCAPE)
            automator.waitUntil(description = "in-place editor closed by Esc", timeout = 5.seconds) {
                automator.findOneByTestTag("ciacola-doc-inline-text-editor") == null
            }
            settle()
            assertNull(elementController.inlineEditingNodeId)
            assertEquals(done, headline(), "Esc keeps the toolbar changes")
            saveCrop(themeName, "7-after", checkNotNull(stageText(HEADLINE, exact = true).boundsOnScreen))

            // ⌘Z takes back one toolbar action at a time: style, font, size, colour.
            for ((expected, what) in listOf(afterFont to "the style", afterSize to "the font", afterColor to "the size")) {
                primary(KeyEvent.VK_Z)
                automator.waitUntil(description = "undo takes back $what", timeout = 5.seconds) { headline() == expected.headlineIn() }
            }
            primary(KeyEvent.VK_Z)
            automator.waitUntil(description = "undo takes back the colour", timeout = 5.seconds) {
                headline()?.value == RichTextValue.Plain(HEADLINE) && headline()?.style == null
            }
        }
    }

    private fun DeckDocument.headlineIn(): TextPayload? = slides.first().nodes.first { it.id == "headline" }.text

    private fun QaStudio.headline(): TextPayload? = store.document.headlineIn()

    private fun QaStudio.lastRun(): TextRun? = (headline()?.value as? RichTextValue.Runs)?.runs?.lastOrNull()

    /** Opens the toolbar's [name] picker and waits for [itemTag]; a click while a popup closes can open nothing, so it retries. */
    private suspend fun QaStudio.openPicker(name: String, itemTag: String) {
        for (attempt in 1..3) {
            automator.click(checkNotNull(automator.findOneByTestTag("$TOOLBAR-$name")) { "the toolbar has $name" })
            settle()
            if (runCatching { automator.waitForNode(tag = itemTag, timeout = 2.seconds) }.isSuccess) return
            check(attempt < 3) { "the $name picker opens" }
            delay(300)
        }
    }

    private suspend fun QaStudio.openMenu(name: String) = openPicker(name, "$TOOLBAR-$name-popup")

    /** The item labelled [label] in the open list of the toolbar's [name] picker. */
    private suspend fun QaStudio.menuItem(name: String, label: String): AutomatorNode {
        var found: AutomatorNode? = null
        automator.waitUntil(description = "the $name list offers $label", timeout = 5.seconds) {
            val popup = automator.findOneByTestTag("$TOOLBAR-$name-popup")?.boundsOnScreen
            found = automator.findByText(label, true).firstOrNull { popup != null && popup.contains(it.centerOnScreen) }
            found != null
        }
        return checkNotNull(found)
    }

    private suspend fun QaStudio.closePopoverIfOpen(tag: String) {
        settle()
        if (automator.findOneByTestTag(tag) != null) {
            tap(KeyEvent.VK_ESCAPE)
            automator.waitUntil(description = "the popover closes", timeout = 5.seconds) { automator.findOneByTestTag(tag) == null }
        }
        settle()
    }

    /**
     * Saves a crop of the window surface around [text], the toolbar and the popup tagged [popupTag],
     * read at this moment.
     */
    private suspend fun QaStudio.saveCrop(themeName: String, phase: String, text: Rectangle, popupTag: String? = null) {
        val area = Rectangle(text)
        automator.findOneByTestTag(TOOLBAR)?.boundsOnScreen?.let(area::add)
        popupTag?.let { automator.findOneByTestTag(it)?.boundsOnScreen }?.let(area::add)
        val image = screenshot()
        val origin = window.contentPane.locationOnScreen
        val scale = image.width.toDouble() / window.contentPane.width
        fun px(v: Double) = (v * scale).roundToInt()
        val left = px(area.x - origin.x - 40.0).coerceIn(0, image.width - 1)
        val top = px(area.y - origin.y - 40.0).coerceIn(0, image.height - 1)
        val right = px(area.x + area.width - origin.x + 40.0).coerceIn(left + 1, image.width)
        val bottom = px(area.y + area.height - origin.y + 40.0).coerceIn(top + 1, image.height)
        val dir = System.getenv("CIACOLA_TEXT_TOOLBAR_EVIDENCE_DIR")?.let(::File) ?: evidenceDir
        val file = File(dir, "text-toolbar-$themeName-$phase.png").also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("TEXT_TOOLBAR_EVIDENCE ${file.absolutePath}")
    }

    private suspend fun QaStudio.primary(keyCode: Int) =
        withHeldKey(if (hostOs.isMacOS) KeyEvent.VK_META else KeyEvent.VK_CONTROL) { tap(keyCode) }

    private suspend fun QaStudio.tap(keyCode: Int) {
        awtKey(pressed = true, keyCode = keyCode)
        delay(24)
        awtKey(pressed = false, keyCode = keyCode)
        delay(40)
    }

    private companion object {
        const val HEADLINE = "Format edits on the stage"
        const val FIELD = "ciacola-doc-inline-text-field"
        const val TOOLBAR = "ciacola-text-toolbar"
    }
}

package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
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
 * Format edits while editing text on the stage, in a real Studio window, in dark and light (#162,
 * phase 2). Real AWT keys select the last word, `⌘B` and `⌘U` (`Ctrl+B`, `Ctrl+U`) format it, the
 * stage redraws it, `⌘Z` steps back through the format edits, `⇧⌘Z` puts them back, and Esc keeps
 * them as one document undo step.
 *
 * Crops of the stage before and after the format edit are saved as evidence; their paths are printed
 * as `IN_PLACE_FORMAT_EVIDENCE`.
 */
class InPlaceTextFormatSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun formatEditsOnTheStageInDarkTheme(): Unit = runSpectreTest(timeout = 150.seconds) {
        drive(DeckThemePreset.StageDark)
    }

    @Test
    fun formatEditsOnTheStageInLightTheme(): Unit = runSpectreTest(timeout = 150.seconds) {
        drive(DeckThemePreset.KeynoteLight)
    }

    private fun fixture(themeName: String): DeckDocument = DeckDocument(
        id = "in-place-format-fixture",
        title = "In-place Format Fixture",
        defaultTheme = themeName,
        themes = mapOf(themeName to DeckThemeSpec(preset = if (themeName == "light") "keynoteLight" else "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Format edits",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "headline",
                        frame = FrameSpec(x = 260.0, y = 400.0, w = 1400.0, h = 200.0),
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
            worker = "in-place-format-$themeName",
            useDeckDefaultTheme = true,
            documentFactory = { fixture(themeName) to deckSpecimens { } },
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            automator.click(checkNotNull(automator.findOneByTestTag("ciacola-studio-tab-element")))
            settle()
            assertEquals(StudioInspectorTab.Element, studioWorkspace.activeTab)

            // A real double-click on the headline opens the editor. The first window of a test run can
            // still be taking focus, so a double-click that lands too early is tried again.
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
                automator.findOneByTestTag("ciacola-doc-inline-text-field")?.isFocused == true
            }
            delay(120)

            // Select the last word, "stage", with real Shift+Left presses from the end.
            tap(KeyEvent.VK_END)
            withHeldKey(KeyEvent.VK_SHIFT) { repeat(5) { tap(KeyEvent.VK_LEFT) } }
            settle()
            saveCrop(themeName, "before")

            primary(KeyEvent.VK_B)
            primary(KeyEvent.VK_U)
            val formatted = RichTextValue.Runs(
                listOf(TextRun(text = "Format edits on the "), TextRun(text = "stage", weight = 700, underline = true)),
            )
            automator.waitUntil(description = "the stage shows the bold, underlined word", timeout = 5.seconds) { headlineValue() == formatted }
            settle()
            val after = saveCrop(themeName, "after")
            assertTrue(after.second > 0, "the stage redraws the formatted word")

            // ⌘Z steps back through the session: the underline, then the bold. ⇧⌘Z puts them back.
            primary(KeyEvent.VK_Z)
            automator.waitUntil(description = "undo takes back the underline", timeout = 5.seconds) {
                headlineValue() == RichTextValue.Runs(listOf(TextRun(text = "Format edits on the "), TextRun(text = "stage", weight = 700)))
            }
            primary(KeyEvent.VK_Z)
            automator.waitUntil(description = "undo takes back the bold", timeout = 5.seconds) { headlineValue() == RichTextValue.Plain(HEADLINE) }
            assertEquals("headline", elementController.inlineEditingNodeId, "undo inside the session keeps editing")
            primary(KeyEvent.VK_Z, shift = true)
            primary(KeyEvent.VK_Z, shift = true)
            automator.waitUntil(description = "redo puts both formats back", timeout = 5.seconds) { headlineValue() == formatted }

            // Esc keeps the formatted text. After it, ⌘Z still takes back one action at a time.
            tap(KeyEvent.VK_ESCAPE)
            automator.waitUntil(description = "in-place editor closed by Esc", timeout = 5.seconds) {
                automator.findOneByTestTag("ciacola-doc-inline-text-editor") == null
            }
            settle()
            assertEquals(formatted, headlineValue(), "Esc keeps the format edits")
            assertNull(elementController.inlineEditingNodeId)
            primary(KeyEvent.VK_Z)
            automator.waitUntil(description = "after leaving, undo takes back the underline only", timeout = 5.seconds) {
                headlineValue() == RichTextValue.Runs(listOf(TextRun(text = "Format edits on the "), TextRun(text = "stage", weight = 700)))
            }
            primary(KeyEvent.VK_Z)
            automator.waitUntil(description = "the next undo takes back the bold", timeout = 5.seconds) { headlineValue() == RichTextValue.Plain(HEADLINE) }
            primary(KeyEvent.VK_Z, shift = true)
            primary(KeyEvent.VK_Z, shift = true)
            automator.waitUntil(description = "redo after leaving puts both formats back", timeout = 5.seconds) { headlineValue() == formatted }
        }
    }

    private fun QaStudio.headlineValue(): RichTextValue? = store.document.slides.first().nodes.first { it.id == "headline" }.text?.value

    /**
     * Saves a crop of the window around the headline, read at this moment, and returns it with the
     * number of pixels that differ from the "before" crop of the same theme (0 for the "before" crop).
     */
    private suspend fun QaStudio.saveCrop(themeName: String, phase: String): Pair<File, Int> {
        val node: Rectangle = checkNotNull(stageText(HEADLINE, exact = true).boundsOnScreen)
        val image = screenshot()
        val origin = window.contentPane.locationOnScreen
        val scale = image.width.toDouble() / window.contentPane.width
        fun px(v: Double) = (v * scale).roundToInt()
        val left = px(node.x - origin.x - 40.0).coerceAtLeast(0)
        val top = px(node.y - origin.y - 40.0).coerceAtLeast(0)
        val right = px(node.x + node.width - origin.x + 40.0).coerceAtMost(image.width)
        val bottom = px(node.y + node.height - origin.y + 40.0).coerceAtMost(image.height)
        val crop = image.getSubimage(left, top, right - left, bottom - top)
        val file = File(evidenceDir, "in-place-format-$themeName-$phase.png").also { it.parentFile.mkdirs() }
        ImageIO.write(crop, "png", file)
        println("IN_PLACE_FORMAT_EVIDENCE ${file.absolutePath}")
        val before = File(evidenceDir, "in-place-format-$themeName-before.png")
        val differing = if (phase == "before") 0 else differingPixels(ImageIO.read(before), crop)
        return file to differing
    }

    private fun differingPixels(a: BufferedImage, b: BufferedImage): Int {
        var count = 0
        for (y in 0 until minOf(a.height, b.height)) {
            for (x in 0 until minOf(a.width, b.width)) if (a.getRGB(x, y) != b.getRGB(x, y)) count++
        }
        return count
    }

    private suspend fun QaStudio.primary(keyCode: Int, shift: Boolean = false) =
        withHeldKey(if (hostOs.isMacOS) KeyEvent.VK_META else KeyEvent.VK_CONTROL) {
            if (shift) withHeldKey(KeyEvent.VK_SHIFT) { tap(keyCode) } else tap(keyCode)
        }

    private suspend fun QaStudio.tap(keyCode: Int) {
        awtKey(pressed = true, keyCode = keyCode)
        delay(24)
        awtKey(pressed = false, keyCode = keyCode)
        delay(40)
    }

    private companion object {
        const val HEADLINE = "Format edits on the stage"
    }
}

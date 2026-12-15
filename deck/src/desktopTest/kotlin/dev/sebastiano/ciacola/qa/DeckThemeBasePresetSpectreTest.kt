package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeDialog
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.decks.loadClasspathDeckDocument
import dev.sebastiano.ciacola.studio.DECK_THEME_DIALOG_TITLE
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.lang.ref.Reference
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.skiko.toBufferedImage
import org.junit.Rule

/**
 * The Deck Theme dialog's `Base` preset row in a real Studio window (#152), on the foundation sample
 * deck with only its dark theme, so the dialog shows the row. In the dark and the light theme:
 * - Shift+Tab reaches the control as one stop, and focus changes no selection.
 * - `→` picks `Light` and `←` picks `Dark` again, from the keyboard.
 *
 * Crops of the row at rest and with keyboard focus go to `CIACOLA_SPECTRE_CAPTURE_DIR`, when set.
 * Each path is printed as `BASE_PRESET_EVIDENCE`.
 */
class DeckThemeBasePresetSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun theBasePresetIsAKeyboardSegmentedControlInTheDarkTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        drive(DeckThemePreset.StageDark, "dark")
    }

    @Test
    fun theBasePresetIsAKeyboardSegmentedControlInTheLightTheme(): Unit = runSpectreTest(timeout = 120.seconds) {
        drive(DeckThemePreset.KeynoteLight, "light")
    }

    private suspend fun drive(preset: DeckThemePreset, theme: String) {
        val entry = DeckCatalog.byId("foundation")
        val studio = qa.launchStudio(
            preset = preset,
            deckId = "foundation",
            worker = "base-preset-$theme",
            documentFactory = {
                val deck = loadClasspathDeckDocument(entry)
                val dark = deck.themes.getValue("dark")
                deck.copy(defaultTheme = "dark", themes = mapOf("dark" to dark)) to entry.specimens
            },
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi { studioWorkspace.themeSheetOpen = true }
            settle()
            var shown: ComposeDialog? = null
            automator.waitUntil(description = "the Deck Theme dialog is shown", timeout = 10.seconds) {
                shown = java.awt.Window.getWindows().filterIsInstance<ComposeDialog>()
                    .firstOrNull { it.title == DECK_THEME_DIALOG_TITLE && it.isShowing }
                shown != null
            }
            val dialog = checkNotNull(shown)
            settle()
            fun basePreset(): String = store.document.themes.getValue("dark").preset

            automator.waitForNode(tag = DARK, timeout = 10.seconds)
            assertEquals("stageDark", onUi { basePreset() })
            saveCrop(dialog, "$theme-base-preset-rest.png")

            // Shift+Tab reaches the control, above the sections the dialog focuses first, as one
            // stop. Focus changes no selection.
            val keys = SyntheticInput(dialog)
            repeat(MAX_TABS) {
                if (baseControlHasFocus()) return@repeat
                keys.keyPress(KeyEvent.VK_SHIFT)
                keys.tap(KeyEvent.VK_TAB)
                keys.keyRelease(KeyEvent.VK_SHIFT)
                settle()
            }
            assertTrue(baseControlHasFocus(), "Shift+Tab reaches the Base control")
            assertEquals("stageDark", onUi { basePreset() }, "focus changes nothing")
            saveCrop(dialog, "$theme-base-preset-focused.png")

            keys.tap(KeyEvent.VK_RIGHT)
            settle()
            assertEquals("keynoteLight", onUi { basePreset() }, "→ picks Light")
            keys.tap(KeyEvent.VK_LEFT)
            settle()
            assertEquals("stageDark", onUi { basePreset() }, "← picks Dark again")
        }
    }

    /**
     * Saves the Base row's two segments, with room around them for the focus outline, from the
     * dialog's own surface (never a capture of the screen).
     */
    private suspend fun QaStudio.saveCrop(dialog: ComposeDialog, name: String) {
        val dir = defaultSpectreCaptureDir() ?: return
        // Rest the pointer over the dialog's footer, away from the row, so no hover or tooltip shows
        // in the crop. The modal dialog blocks input to the Studio window.
        SyntheticInput(dialog).mouseMove(dialog.x + 40, dialog.y + dialog.height - 40)
        delay(400)
        settle()
        val first = checkNotNull(automator.findOneByTestTag(DARK)?.boundsOnScreen)
        val last = checkNotNull(automator.findOneByTestTag(LIGHT)?.boundsOnScreen)
        val row = first.union(last)
        val scale = pixelScale(dialog)
        val image = checkNotNull(runOnEdt { captureDialogOnEdt(dialog) }) { "the dialog has a surface to capture" }
        val origin = runOnEdt { dialog.contentPane.locationOnScreen }
        val x = ((row.x - origin.x - 90) * scale).roundToInt().coerceAtLeast(0)
        val y = ((row.y - origin.y - 14) * scale).roundToInt().coerceAtLeast(0)
        val w = ((row.width + 114) * scale).roundToInt().coerceAtMost(image.width - x)
        val h = ((row.height + 28) * scale).roundToInt().coerceAtMost(image.height - y)
        val file = File(dir, name)
        ImageIO.write(image.getSubimage(x, y, w, h), "png", file)
        println("BASE_PRESET_EVIDENCE ${file.absolutePath}")
    }

    /** Whether the focused element is the Base control, the one that holds both segments. */
    private fun QaStudio.baseControlHasFocus(): Boolean {
        val focused = automator.allNodes().filter { it.isFocused }.mapNotNull { it.boundsOnScreen }
        val dark = automator.findOneByTestTag(DARK)?.boundsOnScreen ?: return false
        val light = automator.findOneByTestTag(LIGHT)?.boundsOnScreen ?: return false
        return focused.any { it.contains(dark.centerX.toInt(), dark.centerY.toInt()) && it.contains(light.centerX.toInt(), light.centerY.toInt()) }
    }

    private fun captureDialogOnEdt(dialog: ComposeDialog): BufferedImage? {
        val bitmap = findSkiaLayer(dialog)?.screenshot() ?: return null
        return try {
            val raw = bitmap.toBufferedImage()
            BufferedImage(raw.width, raw.height, BufferedImage.TYPE_INT_ARGB).also { argb ->
                val g = argb.createGraphics()
                try {
                    g.drawImage(raw, 0, 0, null)
                } finally {
                    g.dispose()
                }
            }
        } finally {
            Reference.reachabilityFence(bitmap)
            bitmap.close()
        }
    }

    private companion object {
        const val DARK = "ciacola-doc-theme-preset-stageDark"
        const val LIGHT = "ciacola-doc-theme-preset-keynoteLight"
        const val MAX_TABS = 24
    }
}

@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.qa.findSkiaLayer
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Window
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.lang.ref.Reference
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.jetbrains.skiko.toBufferedImage
import org.junit.Rule

/**
 * The Deck Theme dialog's sections are Jewel's stock tab strip (#152), in a real Studio window on the
 * foundation sample deck, in the dark and the light theme.
 *
 * Real Tab presses reach the strip, and it is one stop: one Tab leaves it and Shift+Tab comes back.
 * Real `→` and `←` presses move between the four sections and keep the keyboard on the strip, and
 * the section content follows. Each section is a tab named by its label. Esc with the strip focused
 * closes the dialog.
 *
 * The section row is cropped from the dialog's own surface, at rest and focused, to the capture
 * directory (`CIACOLA_SPECTRE_CAPTURE_DIR`, else the QA evidence directory). Each path is printed as
 * `THEME_SECTION_TABS_EVIDENCE`.
 */
class ThemeSectionTabsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val sections = listOf("colors" to "Colors", "typography" to "Type", "motion" to "Motion defaults", "palettes" to "Palettes")

    @Test
    fun theSectionsAreOneTabStopInTheDarkTheme(): Unit = runSpectreTest(timeout = 150.seconds) {
        drive(DeckThemePreset.StageDark, "dark")
    }

    @Test
    fun theSectionsAreOneTabStopInTheLightTheme(): Unit = runSpectreTest(timeout = 150.seconds) {
        drive(DeckThemePreset.KeynoteLight, "light")
    }

    private suspend fun drive(preset: DeckThemePreset, theme: String) {
        val studio = qa.launchStudio(preset = preset, windowSize = DpSize(1360.dp, 860.dp), deckId = "foundation", worker = "theme-section-tabs-$theme")
        try {
            with(studio) {
                restOnBeat(sceneIndex = 0, frameIndex = 0)
                onUi { review.stageFocusRequester.requestFocus() }
                automator.waitUntil(description = "the stage holds the keyboard", timeout = 5.seconds) { review.stageHasFocus }
                settle()

                inputFor(window).tap(KeyEvent.VK_F7)
                var shown: ComposeDialog? = null
                automator.waitUntil(description = "the Deck Theme dialog is shown", timeout = 10.seconds) {
                    shown = themeDialog()
                    shown != null
                }
                val dialog = checkNotNull(shown)
                settle()
                saveCrop(dialog, "$theme-theme-sections.png")

                // Each section is a tab, named by its label only.
                val tabs = onEdt { mergedNodes(dialog).filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab } }
                assertEquals(
                    sections.map { it.second },
                    tabs.map { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString { it.text } },
                    "the four sections are Jewel tabs, in order",
                )

                // Real Tab presses reach the strip. It is one stop, so it never takes more presses than the header holds.
                val keys = inputFor(dialog)
                var presses = 0
                while (!stripFocused(dialog) && presses < 15) {
                    keys.tap(KeyEvent.VK_TAB)
                    settle()
                    presses++
                }
                assertTrue(stripFocused(dialog), "Tab reaches the section strip in $presses presses")
                // One stop: Tab leaves the strip at once, and Shift+Tab comes back to it.
                keys.tap(KeyEvent.VK_TAB)
                settle()
                assertTrue(!stripFocused(dialog), "one Tab press leaves the strip")
                keys.keyPress(KeyEvent.VK_SHIFT)
                keys.tap(KeyEvent.VK_TAB)
                keys.keyRelease(KeyEvent.VK_SHIFT)
                settle()
                assertTrue(stripFocused(dialog), "Shift+Tab comes back to the strip")
                saveCrop(dialog, "$theme-theme-sections-focused.png")
                assertEquals("colors", selectedSection(dialog), "the dialog opens on Colors")

                // → walks every section, the focus stays on the strip, and the content follows.
                for (index in 1 until sections.size) {
                    keys.tap(KeyEvent.VK_RIGHT)
                    settle()
                    assertEquals(sections[index].first, selectedSection(dialog), "→ selects ${sections[index].second}")
                    assertTrue(stripFocused(dialog), "the strip keeps the keyboard after →")
                    if (sections[index].first == "typography") {
                        automator.waitForNode(tag = "ciacola-doc-theme-type-roles", timeout = 5.seconds)
                    }
                }
                keys.tap(KeyEvent.VK_LEFT)
                settle()
                assertEquals("motion", selectedSection(dialog), "← goes back one section")
                automator.waitForNode(tag = "ciacola-doc-theme-motion-curve", timeout = 5.seconds)
                saveCrop(dialog, "$theme-theme-sections-motion.png")

                // The strip is not a text field, so Esc closes the dialog.
                keys.tap(KeyEvent.VK_ESCAPE)
                automator.waitUntil(description = "Esc closes the Deck Theme dialog", timeout = 5.seconds) {
                    !dialog.isShowing && themeDialog() == null
                }
            }
        } finally {
            studio.close()
        }
    }

    private fun themeDialog(): ComposeDialog? =
        Window.getWindows().filterIsInstance<ComposeDialog>().firstOrNull { it.title == DECK_THEME_DIALOG_TITLE && it.isShowing }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun mergedNodes(dialog: ComposeDialog): List<SemanticsNode> {
        fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
        return dialog.semanticsOwners.flatMap { walk(it.rootSemanticsNode) }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun unmergedNode(dialog: ComposeDialog, tag: String): SemanticsNode? {
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) node else node.children.firstNotNullOfOrNull(::find)
        return dialog.semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) }
    }

    private fun stripFocused(dialog: ComposeDialog): Boolean = onEdt {
        mergedNodes(dialog).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == "ciacola-doc-theme-tabs" }
            ?.config?.getOrNull(SemanticsProperties.Focused) == true
    }

    private fun selectedSection(dialog: ComposeDialog): String? = onEdt {
        sections.map { it.first }.singleOrNull { section ->
            unmergedNode(dialog, "ciacola-doc-theme-tab-$section")?.config?.getOrNull(SemanticsProperties.Selected) == true
        }
    }

    /**
     * Crops the dialog's own surface to the row of section tabs, the full dialog width. The bounds are
     * read now, from the dialog as it is at this moment.
     */
    private suspend fun QaStudio.saveCrop(dialog: ComposeDialog, name: String) {
        // The test drives the dialog with keys only, so no hover state or tooltip shows in the crop.
        settle()
        val rows = onEdt {
            sections.mapNotNull { (section, _) -> unmergedNode(dialog, "ciacola-doc-theme-tab-$section")?.boundsInWindow }
        }
        check(rows.isNotEmpty()) { "the section tabs have bounds" }
        val top = rows.minOf { it.top }
        val bottom = rows.maxOf { it.bottom }
        val image = onEdt { dialogSurface(dialog) } ?: error("the dialog has a surface to capture")
        val padding = 16
        val y0 = (top.roundToInt() - padding).coerceIn(0, image.height - 1)
        val y1 = (bottom.roundToInt() + padding).coerceIn(y0 + 1, image.height)
        val file = File(captureDir ?: evidenceDir, name).also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(0, y0, image.width, y1 - y0), "png", file)
        println("THEME_SECTION_TABS_EVIDENCE ${file.absolutePath}")
    }

    private fun dialogSurface(dialog: ComposeDialog): BufferedImage? {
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

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }
}

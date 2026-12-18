package dev.sebastiano.ciacola.studio

import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckMigrations
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.qa.createWritableDecksTempCopy
import dev.sebastiano.ciacola.qa.findSkiaLayer
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import dev.sebastiano.spectre.core.AutomatorNode
import java.awt.Window
import kotlinx.coroutines.delay
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.lang.ref.Reference
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.jetbrains.skiko.toBufferedImage
import org.junit.Rule

/**
 * A font embedded under `<deckId>.assets/fonts/` (#34) in the full Studio window, in both themes.
 *
 * The sample deck gets a font file in its assets folder and a theme role that uses it. Studio loads
 * the file through the renderer's font resolver. The Deck Theme dialog's Type tab lists the family
 * in the Deck fonts list, and its info popover names the file and its license. Picking a built-in
 * family in the Font picker declares it and sets the role in one undo step, which the main
 * window's Undo and Redo shortcuts take back and bring back. Design → Text → Font lists the theme
 * default, the deck's families and the built-in families.
 *
 * With `CIACOLA_SPECTRE_CAPTURE_DIR` set, each step saves the dialog window from its own surface.
 */
class DeckEmbeddedFontsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun embeddedFontInDarkTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        embeddedFont(DeckThemePreset.StageDark)
    }

    @Test
    fun embeddedFontInLightTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        embeddedFont(DeckThemePreset.KeynoteLight)
    }

    private suspend fun embeddedFont(preset: DeckThemePreset) {
        val theme = if (preset == DeckThemePreset.KeynoteLight) "light" else "dark"
        val decks = createWritableDecksTempCopy("ciacola-embedded-fonts-")
        try {
            embedFont(decks)
            val studio = qa.launchStudio(
                preset = preset,
                windowSize = DpSize(1360.dp, 860.dp),
                deckId = DECK_ID,
                decksDir = decks,
                worker = "embedded-fonts-$theme",
            )
            with(studio) {
                // Studio loads the embedded file, not a fallback face.
                val files = onUi { themeController.deckFontFaces.files(FAMILY) }
                assertEquals(listOf("EmbeddedPen-Regular.ttf"), files.map { it.fileName.toString() })
                assertTrue("$DECK_ID.assets" in files.single().toString(), "the file is in the deck's assets folder")
                assertNotNull(onUi { themeController.deckFontFaces.fontFamily(FAMILY) }, "the embedded face loads")

                restOnBeat(sceneIndex = 0, frameIndex = 0)
                onUi { review.stageFocusRequester.requestFocus() }
                automator.waitUntil(description = "the stage holds the keyboard", timeout = 5.seconds) { review.stageHasFocus }
                inputFor(window).tap(KeyEvent.VK_F7)
                val dialog = awaitDialog()
                clickNode(dialog, "ciacola-doc-theme-tab-typography")
                automator.waitForNode(tag = "ciacola-doc-theme-type-roles", timeout = 5.seconds)

                // A built-in family joins the deck with the role change, in one undo step.
                clickNode(dialog, "ciacola-doc-theme-type-role-heading")
                automator.waitUntil(description = "Heading is the selected role", timeout = 5.seconds) {
                    themeController.selectedTypographyRole == "heading"
                }
                val fontsBefore = onUi { store.document.fonts }
                val headingBefore = onUi { themeController.currentThemeSpec().typography["heading"]?.font }
                assertFalse(fontsBefore.any { it.family == "Fredoka" }, "precondition: the deck does not declare Fredoka")
                val fredoka = openAndFind(dialog, "ciacola-doc-theme-typo-family", "Fredoka")
                automator.waitForNode(text = "Built-in", timeout = 2.seconds)
                captureDialog(dialog, "family-picker-$theme")
                automator.click(fredoka)
                settle()
                automator.waitUntil(description = "the heading role uses Fredoka", timeout = 5.seconds) {
                    themeController.currentThemeSpec().typography["heading"]?.font == "Fredoka"
                }
                assertTrue(onUi { BundledFontCatalog.Fredoka in store.document.fonts }, "Fredoka is declared")

                // The Deck fonts list: the embedded family in its own face, and the new one.
                scrollIntoView(dialog, "ciacola-doc-theme-deck-font-Fredoka")
                scrollIntoView(dialog, "ciacola-doc-theme-deck-font-$FAMILY")
                captureDialog(dialog, "deck-fonts-list-$theme")

                // The info popover names the embedded file and its license, and says why the
                // family cannot be removed yet.
                openAndFind(dialog, "ciacola-doc-theme-deck-font-$FAMILY-info", "EmbeddedPen-Regular.ttf")
                automator.waitForNode(text = "SIL Open Font License 1.1", timeout = 5.seconds)
                automator.waitForNode(tag = "ciacola-doc-theme-deck-font-$FAMILY-in-use", timeout = 2.seconds)
                captureDialog(dialog, "deck-font-info-$theme")
                inputFor(dialog).tap(KeyEvent.VK_ESCAPE)
                automator.waitUntil(description = "the info menu closes", timeout = 5.seconds) {
                    automator.findOneByText("EmbeddedPen-Regular.ttf") == null
                }
                assertTrue(onUi { dialog.isShowing }, "Esc closes only the menu")

                inputFor(dialog).tap(KeyEvent.VK_ESCAPE)
                automator.waitUntil(description = "the dialog closes", timeout = 5.seconds) { !dialog.isShowing }

                // The main window's Undo and Redo shortcuts take back and bring back the font
                // change and its declaration as one step.
                onUi { review.stageFocusRequester.requestFocus() }
                automator.waitUntil(description = "the stage holds the keyboard", timeout = 5.seconds) { review.stageHasFocus }
                primaryChord(KeyEvent.VK_Z)
                automator.waitUntil(description = "Undo takes back the font change", timeout = 5.seconds) {
                    store.document.fonts == fontsBefore
                }
                assertEquals(headingBefore, onUi { themeController.currentThemeSpec().typography["heading"]?.font }, "and the role change")
                primaryChord(KeyEvent.VK_Z, shift = true)
                automator.waitUntil(description = "Redo brings the font change back", timeout = 5.seconds) {
                    themeController.currentThemeSpec().typography["heading"]?.font == "Fredoka"
                }
                assertTrue(onUi { BundledFontCatalog.Fredoka in store.document.fonts }, "Redo declares Fredoka again")

                // Design → Text → Font lists the theme default, the deck's families, then the
                // built-in ones.
                onUi {
                    studioWorkspace.activeTab = StudioInspectorTab.Design
                    elementController.selectNode(TEXT_NODE)
                }
                settle()
                val fontItem = openElementFontPicker()
                // Top to bottom: Theme default (the menu's copy, not the dropdown's own label),
                // In this deck with the embedded family, then Built-in. The menu can open above or
                // below the dropdown, so only text outside the dropdown counts.
                val dropdownBox = checkNotNull(fontItem.boundsOnScreen) { "the font dropdown has no bounds" }
                fun topOf(label: String): Int {
                    val inMenu = automator.findByText(label, exact = true).filter { node ->
                        val box = node.boundsOnScreen
                        box != null && !dropdownBox.contains(box.centerX, box.centerY)
                    }
                    check(inMenu.isNotEmpty()) { "the open font menu shows '$label'" }
                    return inMenu.minOf { it.boundsOnScreen.y }
                }
                val order = listOf("Theme default", "In this deck", FAMILY, "Built-in", "Roboto").map(::topOf)
                assertEquals(order.sorted(), order, "the menu lists Theme default, In this deck, then Built-in")
                captureAround(fontItem, "element-font-picker-$theme")
                inputFor(window).tap(KeyEvent.VK_ESCAPE)
                settle()
            }
        } finally {
            decks.toFile().deleteRecursively()
        }
    }

    /** Opens Design → Text → Font and returns the dropdown; it retries a click that opened nothing. */
    private suspend fun QaStudio.openElementFontPicker(): AutomatorNode {
        automator.waitForNode(tag = "ciacola-doc-text-font-dropdown", timeout = 5.seconds)
        // The Text section sits below Layout in the Design tab: wheel the inspector until it shows.
        val windowBox = onUi { java.awt.Rectangle(window.locationOnScreen, window.size) }
        val input = inputFor(window)
        repeat(30) {
            val box = automator.findOneByTestTag("ciacola-doc-text-font-dropdown")?.boundsOnScreen
            if (box != null && box.height >= 10 && box.y + box.height < windowBox.y + windowBox.height - 400) return@repeat
            input.mouseMove(windowBox.x + windowBox.width - 140, windowBox.y + windowBox.height / 2)
            input.mouseWheel(3)
            settle()
        }
        repeat(3) {
            val dropdown = automator.waitForNode(tag = "ciacola-doc-text-font-dropdown", timeout = 5.seconds)
            automator.click(dropdown)
            settle()
            if (runCatching { automator.waitForNode(text = "In this deck", timeout = 2.seconds) }.isSuccess) return dropdown
            delay(300)
        }
        error("Design → Text → Font did not open")
    }

    /** Presses [keyCode] with the platform's primary modifier (`⌘` on macOS, `Ctrl` elsewhere). */
    private suspend fun QaStudio.primaryChord(keyCode: Int, shift: Boolean = false) {
        val primary = if (System.getProperty("os.name").orEmpty().lowercase().contains("mac")) KeyEvent.VK_META else KeyEvent.VK_CONTROL
        val keys = inputFor(window)
        keys.keyPress(primary)
        if (shift) keys.keyPress(KeyEvent.VK_SHIFT)
        try {
            delay(30)
            keys.keyPress(keyCode)
            delay(24)
            keys.keyRelease(keyCode)
        } finally {
            if (shift) keys.keyRelease(KeyEvent.VK_SHIFT)
            keys.keyRelease(primary)
        }
        settle()
    }

    /** Saves the part of the main window around [node] and its open menu: the inspector column. */
    private suspend fun QaStudio.captureAround(node: AutomatorNode, name: String) {
        val dir = captureDir ?: return
        dir.mkdirs()
        val image = screenshot()
        val scale = pixelScale()
        val origin = onUi { window.locationOnScreen }
        val box = node.boundsOnScreen
        val left = ((box.x - origin.x - 160) * scale).toInt().coerceIn(0, image.width - 1)
        val top = ((box.y - origin.y - 120) * scale).toInt().coerceIn(0, image.height - 1)
        val right = ((box.x + box.width - origin.x + 40) * scale).toInt().coerceIn(left + 1, image.width)
        val bottom = ((box.y - origin.y + 560) * scale).toInt().coerceIn(top + 1, image.height)
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", File(dir, "$name.png"))
    }

    /** Copies a bundled OFL face into the sample deck's assets folder and makes the title role use it. */
    private fun embedFont(decks: Path) {
        val fontSource = listOf(
            Path.of("src/desktopMain/resources/fonts/NanumPenScript-Regular.ttf"),
            Path.of("deck/src/desktopMain/resources/fonts/NanumPenScript-Regular.ttf"),
        ).first { Files.isRegularFile(it) }
        val target = decks.resolve("$DECK_ID.assets/fonts/pen/EmbeddedPen-Regular.ttf")
        Files.createDirectories(target.parent)
        Files.copy(fontSource, target)
        // The Google Fonts embedder puts the family's license file next to its faces.
        Files.writeString(target.resolveSibling("OFL.txt"), "This Font Software is licensed under the SIL Open Font License, Version 1.1.\n")
        val deckFile = decks.resolve("$DECK_ID.deck.json")
        val decoded = DeckDocumentCodec.decode(
            rawText = Files.readString(deckFile),
            specimens = DeckCatalog.byId(DECK_ID).specimens,
            migrations = DeckMigrations.Default,
        )
        val base = checkNotNull((decoded as? DeckDecodeResult.Success)?.document) { "The sample deck does not decode" }
        val embedded = base.copy(
            fonts = base.fonts + DeckFontDeclaration(family = FAMILY, src = "fonts/pen/EmbeddedPen-Regular.ttf", weight = 400),
            themes = base.themes.mapValues { (_, spec) ->
                spec.copy(typography = spec.typography + ("title" to (spec.typography["title"] ?: TextStyleOverride()).copy(font = FAMILY)))
            },
        )
        Files.writeString(deckFile, CanonicalJson.print(embedded))
    }

    private suspend fun QaStudio.awaitDialog(): ComposeDialog {
        var dialog: ComposeDialog? = null
        automator.waitUntil(description = "Deck Theme dialog shown", timeout = 10.seconds) {
            dialog = Window.getWindows().filterIsInstance<ComposeDialog>().firstOrNull { it.title == DECK_THEME_DIALOG_TITLE && it.isShowing }
            dialog != null
        }
        settle()
        return checkNotNull(dialog)
    }

    private suspend fun QaStudio.clickNode(dialog: ComposeDialog, tag: String) {
        val node = automator.waitForNode(tag = tag, timeout = 5.seconds)
        val center = checkNotNull(node.centerOnScreen) { "$tag has no bounds" }
        val input = inputFor(dialog)
        input.mouseMove(center.x, center.y)
        input.mousePress()
        input.mouseRelease()
        settle()
    }

    /** Clicks [tag] to open its menu and returns the item showing [label]; it retries a click that opened nothing. */
    private suspend fun QaStudio.openAndFind(dialog: ComposeDialog, tag: String, label: String): AutomatorNode {
        repeat(3) {
            clickNode(dialog, tag)
            runCatching { automator.waitForNode(text = label, timeout = 2.seconds) }.getOrNull()?.let { return it }
            delay(300)
        }
        error("$tag does not offer $label")
    }

    /** Turns the mouse wheel over the dialog's content until [tag] sits fully inside the dialog. */
    private suspend fun QaStudio.scrollIntoView(dialog: ComposeDialog, tag: String) {
        val bounds = onUi { java.awt.Rectangle(dialog.locationOnScreen, dialog.size) }
        val input = inputFor(dialog)
        repeat(30) {
            val box = automator.findOneByTestTag(tag)?.boundsOnScreen
            // The footer with the Close button takes the bottom of the dialog.
            if (box != null && box.height >= 10 && box.y > bounds.y + 100 && box.y + box.height < bounds.y + bounds.height - 90) return
            input.mouseMove(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2)
            input.mouseWheel(4)
            settle()
        }
        error("$tag did not scroll into view")
    }

    /** Saves the dialog window from its own surface. */
    private suspend fun QaStudio.captureDialog(dialog: ComposeDialog, name: String) {
        val dir = captureDir ?: return
        dir.mkdirs()
        settle()
        val image = assertNotNull(onUi { dialogSurface(dialog) }, "the dialog has a surface to capture")
        ImageIO.write(image, "png", File(dir, "$name.png"))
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

    private companion object {
        const val DECK_ID = "foundation"
        const val FAMILY = "Embedded Pen"
        const val TEXT_NODE = "s1:eyebrow"
    }
}

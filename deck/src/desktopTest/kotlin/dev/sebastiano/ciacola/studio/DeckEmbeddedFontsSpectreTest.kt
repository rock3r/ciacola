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
 * in the Deck fonts list, and its info menu names the file. Picking a built-in family in the Family
 * picker declares it and sets the role in one undo step.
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

                // The info menu names the embedded file.
                openAndFind(dialog, "ciacola-doc-theme-deck-font-$FAMILY-info", "EmbeddedPen-Regular.ttf")
                automator.waitForNode(text = "Remove from deck (in use)", timeout = 2.seconds)
                captureDialog(dialog, "deck-font-info-$theme")
                inputFor(dialog).tap(KeyEvent.VK_ESCAPE)
                automator.waitUntil(description = "the info menu closes", timeout = 5.seconds) {
                    automator.findOneByText("EmbeddedPen-Regular.ttf") == null
                }
                assertTrue(onUi { dialog.isShowing }, "Esc closes only the menu")

                onUi { store.undo() }
                settle()
                assertEquals(fontsBefore, onUi { store.document.fonts }, "one undo removes the declaration")
                assertEquals(headingBefore, onUi { themeController.currentThemeSpec().typography["heading"]?.font }, "and the role change")

                inputFor(dialog).tap(KeyEvent.VK_ESCAPE)
                automator.waitUntil(description = "the dialog closes", timeout = 5.seconds) { !dialog.isShowing }
            }
        } finally {
            decks.toFile().deleteRecursively()
        }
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
    }
}

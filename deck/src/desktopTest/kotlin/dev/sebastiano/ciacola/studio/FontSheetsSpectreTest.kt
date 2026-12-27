package dev.sebastiano.ciacola.studio

import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontCategory
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogResource
import dev.sebastiano.ciacola.core.fonts.google.DeckGoogleFontsPickerSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontDeckEdit
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontEmbedder
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsException
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsPickerSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsProgress
import dev.sebastiano.ciacola.core.fonts.google.PreparedGoogleFontFamilies
import dev.sebastiano.ciacola.core.fonts.google.PreparedGoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.core.fonts.sheets.PairFontsState
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.inspector.element.textFontSheetTarget
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.qa.createWritableDecksTempCopy
import dev.sebastiano.ciacola.qa.findSkiaLayer
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Window
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.lang.ref.Reference
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.math.absoluteValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.skiko.toBufferedImage
import org.junit.Rule

/**
 * The Pair Fonts and Browse Google Fonts sheets (#39) in the full Studio window, on the sample
 * deck, in the dark and the light chrome.
 *
 * Pair Fonts opens from Deck Theme → Type → Font. The open roles' dropdowns show the selected pairing.
 * Locking Body makes every suggestion keep it,
 * Shuffle shows new companions, and Use pairing sets the theme's Display, Body and Code fonts in
 * one undo step. Browse Google Fonts opens from Design → Text → Font: the search and the category
 * strip narrow the list, a failed download shows an inline message, Add embeds the family and sets
 * the text's font in one undo step, and `Esc` clears the search, then closes the sheet and gives the
 * stage the keyboard.
 *
 * A fake source stands in for Google Fonts, so the test never reaches the network. It writes a
 * different bundled font file for each candidate into its own preview folder, which the sheets load
 * through the render config as they load the app's font cache, and the test checks pixel by pixel
 * that the thumbnails draw different Body and Code fonts. With `CIACOLA_SPECTRE_CAPTURE_DIR`
 * set, each step saves the sheet window from its own surface.
 */
class FontSheetsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun pairFontsInTheDarkChrome(): Unit = runSpectreTest(timeout = 240.seconds) { pairFonts(DeckThemePreset.StageDark) }

    @Test
    fun pairFontsInTheLightChrome(): Unit = runSpectreTest(timeout = 240.seconds) { pairFonts(DeckThemePreset.KeynoteLight) }

    @Test
    fun browseGoogleFontsInTheDarkChrome(): Unit = runSpectreTest(timeout = 240.seconds) { browse(DeckThemePreset.StageDark) }

    @Test
    fun browseGoogleFontsInTheLightChrome(): Unit = runSpectreTest(timeout = 240.seconds) { browse(DeckThemePreset.KeynoteLight) }

    /** The real catalog, with downloads that wait on [gate] and then fail with [failure] or succeed. */
    private class FakeGoogleFonts : GoogleFontsPickerSource {
        @Volatile var offline = false
        @Volatile var failure: GoogleFontsException? = null
        @Volatile var gate: CountDownLatch? = null

        override fun search(text: String, declaredFamilies: List<String>, limit: Int) =
            DeckGoogleFontsPickerSource.searchCatalog(GoogleFontsCatalogResource.catalog, text, declaredFamilies, limit)

        override fun isDownloaded(family: GoogleFontFamily) = true

        override fun isOffline() = offline

        private fun await(family: String, onProgress: (GoogleFontsProgress) -> Unit) {
            onProgress(GoogleFontsProgress(family, "$family[wght].ttf", 1, 3))
            gate?.await(60, TimeUnit.SECONDS)
            failure?.let { throw it }
        }

        // A system face keeps the fixture free of font files: the edit is what this test checks.
        private fun faces(family: String) = listOf(DeckFontDeclaration(family = family, system = true, fallback = "Inter"))

        override fun prepare(family: GoogleFontFamily, onProgress: (GoogleFontsProgress) -> Unit): PreparedGoogleFontFamily {
            await(family.family, onProgress)
            return object : PreparedGoogleFontFamily {
                override val family: String = family.family

                override fun commit(store: DeckDocumentStore, label: String, then: (DeckDocument) -> DeckDocument): Boolean =
                    store.edit(label) { then(GoogleFontDeckEdit.apply(it, mapOf(family.family to faces(family.family)))) }

                override fun discard() = Unit
            }
        }

        override fun prepareFamilies(families: List<GoogleFontFamily>, onProgress: (GoogleFontsProgress) -> Unit): PreparedGoogleFontFamilies {
            families.forEach { await(it.family, onProgress) }
            return object : PreparedGoogleFontFamilies {
                override val declarations = families.associate { it.family to faces(it.family) }

                override fun discard() = Unit
            }
        }

        /** Where [previewFaces] puts its files, laid out like the app's font cache: `fonts/<slug>/<file>`. */
        val previewRoot: File = kotlin.io.path.createTempDirectory("ciacola-font-sheet-previews-").toFile()

        override val previewFontsDir: Path get() = previewRoot.toPath()

        private val assigned = mutableMapOf<String, String>()

        /** The bundled file that [previewFaces] served for [family], or `null` when it served none. */
        fun fileOf(family: String): String? = synchronized(assigned) { assigned[family] }

        /**
         * A real font file under the candidate's name, written into [previewFontsDir] and declared the
         * way [DeckGoogleFontsPickerSource.previewFaces] declares a downloaded family, so the previews
         * load it through the render config's extra font folder. Each new family gets the next file
         * that no other family has, so different candidates always draw differently.
         */
        override fun previewFaces(family: GoogleFontFamily, onProgress: (GoogleFontsProgress) -> Unit): List<DeckFontDeclaration> {
            val mono = family.isMono == true || GoogleFontCategory.Monospace in family.categories
            val file = synchronized(assigned) {
                assigned.getOrPut(family.family) {
                    val pool = if (mono) MONO_FILES else TEXT_FILES
                    val used = assigned.values.toSet()
                    pool.firstOrNull { it !in used } ?: pool[assigned.count { it.value in pool } % pool.size]
                }
            }
            val bytes = checkNotNull(FakeGoogleFonts::class.java.getResourceAsStream("/fonts/$file")) { "missing test font $file" }.use { it.readBytes() }
            val slug = family.family.lowercase().replace(Regex("[^a-z0-9]+"), "-")
            val target = File(previewRoot, "fonts/$slug/$file")
            target.parentFile.mkdirs()
            target.writeBytes(bytes)
            return listOf(GoogleFontEmbedder.declarationFor(family.family, "fonts/$slug/$file", bytes))
        }

        private companion object {
            // Ciacola's bundled files that look most unlike one another: a pen script, a rounded
            // sans, a geometric sans, and very heavy and very thin cuts.
            val TEXT_FILES = listOf(
                "NanumPenScript-Regular.ttf",
                "Fredoka-VariableFont_wdth_wght.ttf",
                "Inter-Black.ttf",
                "Montserrat-VariableFont_wght.ttf",
                "Inter-Thin.ttf",
                "Roboto-VariableFont_wdth_wght.ttf",
                "PlusJakartaSans-VariableFont_wght.ttf",
                "HankenGrotesk-VariableFont_wght.ttf",
                "Assistant-VariableFont_wght.ttf",
            )
            val MONO_FILES = listOf(
                "JetBrainsMono-ExtraBold.ttf",
                "JetBrainsMono-Thin.ttf",
                "JetBrainsMono-Regular.ttf",
                "JetBrainsMono-SemiBold.ttf",
                "JetBrainsMono-ExtraLight.ttf",
                "JetBrainsMono-Bold.ttf",
                "JetBrainsMono-Light.ttf",
                "JetBrainsMono-Medium.ttf",
            )
        }
    }

    private suspend fun pairFonts(preset: DeckThemePreset) {
        val theme = if (preset == DeckThemePreset.KeynoteLight) "light" else "dark"
        val decks = createWritableDecksTempCopy("ciacola-font-sheets-")
        try {
            val studio = qa.launchStudio(preset = preset, windowSize = DpSize(1360.dp, 860.dp), deckId = DECK_ID, decksDir = decks, worker = "font-pair-$theme")
            with(studio) {
                val fake = FakeGoogleFonts().also { fakes += it }
                onUi { controller.googleFonts = fake }
                restOnBeat(sceneIndex = 0, frameIndex = 0)
                onUi { review.stageFocusRequester.requestFocus() }
                automator.waitUntil(description = "the stage holds the keyboard", timeout = 5.seconds) { review.stageHasFocus }

                // Deck Theme → Type → Font → Pair fonts…, with the Title role selected.
                inputFor(window).tap(KeyEvent.VK_F7)
                val themeDialog = awaitDialog(DECK_THEME_DIALOG_TITLE)
                clickNode(themeDialog, "ciacola-doc-theme-tab-typography")
                clickNode(themeDialog, "ciacola-doc-theme-type-role-title")
                automator.waitUntil(description = "Title is the selected role", timeout = 5.seconds) {
                    themeController.selectedTypographyRole == "title"
                }
                clickNode(themeDialog, openAndFind(themeDialog, "ciacola-doc-theme-typo-family", "Pair fonts…"))
                val sheet = awaitDialog(FontSheetTags.PAIR_TITLE)
                val deckFamilies = onUi { studioWorkspace.fontSheets.currentRoleFamilies() }
                val fontsBefore = onUi { store.document.fonts }
                val typographyBefore = onUi { themeController.currentThemeSpec().typography }

                // Display, the picker's role, starts locked; four pairings show.
                assertEquals(ToggleableState.On, automator.waitForNode(tag = FontSheetTags.PAIR_LOCK + "display", timeout = 5.seconds).toggleableState)
                val first = awaitKits()
                assertTrue(first.all { deckFamilies.getValue(FontRole.Display) in it }, "every pairing keeps the locked Display font: $first")
                awaitPreviews()
                captureDialog(sheet, "pair-fonts-$theme-1-open")
                // The open roles' dropdowns show the selected pairing, the same fonts the audition names.
                val shown = auditionFamilies()
                for (role in listOf(FontRole.Body, FontRole.Code)) {
                    automator.waitUntil(description = "the ${role.name} dropdown shows ${shown.getValue(role)}", timeout = 5.seconds) {
                        roleDropdownText(role)?.contains(shown.getValue(role)) == true
                    }
                }
                assertTrue(roleDropdownText(FontRole.Display)?.contains(deckFamilies.getValue(FontRole.Display)) == true, "the locked Display role keeps its font")
                assertKitsDrawTheirFonts(sheet, first, fake)

                // Locking Body keeps the font its dropdown shows and changes the suggestions at once: each keeps it.
                val body = shown.getValue(FontRole.Body)
                clickNode(sheet, FontSheetTags.PAIR_LOCK + "body")
                assertEquals(ToggleableState.On, automator.waitForNode(tag = FontSheetTags.PAIR_LOCK + "body", timeout = 5.seconds).toggleableState)
                automator.waitUntil(description = "every pairing keeps $body", timeout = 20.seconds) {
                    kitDescriptions().let { kits -> kits.size == 4 && kits.all { body in it } }
                }
                awaitPreviews()
                assertTrue(roleDropdownText(FontRole.Body)?.contains(body) == true, "the locked Body dropdown keeps $body")
                assertTrue(automator.waitForNode(tag = FontSheetTags.PAIR_LOCK + "code", timeout = 2.seconds).isDisabled, "a third lock is off")

                // Shuffle shows four new pairings.
                val beforeShuffle = kitDescriptions()
                clickNode(sheet, FontSheetTags.PAIR_SHUFFLE)
                automator.waitUntil(description = "Shuffle shows new pairings", timeout = 20.seconds) {
                    kitDescriptions().let { kits -> kits.size == 4 && kits != beforeShuffle }
                }
                val afterShuffle = kitDescriptions()
                assertTrue(afterShuffle.none { it in beforeShuffle }, "Shuffle never repeats a pairing: $beforeShuffle then $afterShuffle")

                // Options: the style range and the details switch.
                clickNode(sheet, FontSheetTags.PAIR_OPTIONS)
                automator.waitForNode(tag = FontSheetTags.PAIR_SHOW_DETAILS, timeout = 5.seconds)
                // The popover's first control takes the keyboard, so it works without a pointer.
                automator.waitUntil(description = "a control in the popover holds the keyboard", timeout = 5.seconds) {
                    val popup = automator.findOneByTestTag(FontSheetTags.PAIR_OPTIONS + "-popup")?.boundsOnScreen
                    popup != null && automator.allNodes().any { node -> node.isFocused && node.boundsOnScreen?.let(popup::intersects) == true }
                }
                captureDialog(sheet, "pair-fonts-$theme-2-options")
                clickNode(sheet, FontSheetTags.PAIR_SHOW_DETAILS)
                inputFor(sheet).tap(KeyEvent.VK_ESCAPE)
                settle()
                assertTrue(onUi { sheet.isShowing }, "Esc closes only the popover")

                // The second pairing, auditioned on the current slide, is used in one undo step.
                clickNode(sheet, FontSheetTags.PAIR_KIT + "1")
                awaitPreviews()
                captureDialog(sheet, "pair-fonts-$theme-3-audition")
                val suggested = auditionFamilies()
                assertEquals(body, suggested.getValue(FontRole.Body))

                // Display and Body are locked, so a Code font picked by hand cannot be locked. The sheet still uses it.
                val picked = "JetBrains Mono"
                assertTrue(picked != suggested.getValue(FontRole.Code), "the pick must differ from the suggested font")
                clickNode(sheet, FontSheetTags.PAIR_FAMILY + "code")
                val dropdown = checkNotNull(automator.findOneByTestTag(FontSheetTags.PAIR_FAMILY + "code")?.boundsOnScreen)
                // The Deck Theme dialog behind the sheet names the same font, so only the menu under the dropdown counts.
                fun menuItem() = automator.allNodes().firstOrNull { node ->
                    val box = node.boundsOnScreen
                    node.testTag == null && node.text == picked && box.y > dropdown.y && box.centerX.toInt() in dropdown.x..(dropdown.x + dropdown.width)
                }
                automator.waitUntil(description = "the Code menu offers $picked", timeout = 5.seconds) { menuItem() != null }
                clickNode(sheet, checkNotNull(menuItem()))
                automator.waitUntil(description = "the audition names $picked", timeout = 5.seconds) {
                    auditionFamilies()[FontRole.Code] == picked
                }
                settle()
                val chosen = auditionFamilies()
                assertEquals(suggested + (FontRole.Code to picked), chosen, "only the Code font changes")
                assertTrue(roleDropdownText(FontRole.Code)?.contains(picked) == true, "the Code dropdown keeps $picked")
                clickNode(sheet, FontSheetTags.PAIR_USE)
                automator.waitUntil(description = "the sheet closes", timeout = 20.seconds) { !sheet.isShowing }
                val typography = onUi { themeController.currentThemeSpec().typography }
                assertEquals(chosen.getValue(FontRole.Display), typography["title"]?.font)
                assertEquals(chosen.getValue(FontRole.Body), typography["body"]?.font)
                assertEquals(chosen.getValue(FontRole.Code), typography["code"]?.font)
                assertEquals("“${onUi { themeController.activeThemeName }}”: use font pairing", onUi { store.undoLabel })
                assertTrue(onUi { themeDialog.isShowing }, "the Deck Theme dialog stays open")

                // Esc closes Deck Theme; the stage gets the keyboard and ⌘Z takes the pairing back.
                inputFor(themeDialog).tap(KeyEvent.VK_ESCAPE)
                automator.waitUntil(description = "the Deck Theme dialog closes", timeout = 5.seconds) { !themeDialog.isShowing }
                automator.waitUntil(description = "the stage holds the keyboard", timeout = 5.seconds) { review.stageHasFocus }
                primaryChord(KeyEvent.VK_Z)
                automator.waitUntil(description = "one undo takes the pairing back", timeout = 5.seconds) {
                    store.document.fonts == fontsBefore
                }
                assertEquals(typographyBefore, onUi { themeController.currentThemeSpec().typography })
            }
        } finally {
            decks.toFile().deleteRecursively()
            fakes.forEach { it.previewRoot.deleteRecursively() }
        }
    }

    private suspend fun browse(preset: DeckThemePreset) {
        val theme = if (preset == DeckThemePreset.KeynoteLight) "light" else "dark"
        val decks = createWritableDecksTempCopy("ciacola-font-sheets-")
        try {
            val studio = qa.launchStudio(preset = preset, windowSize = DpSize(1360.dp, 860.dp), deckId = DECK_ID, decksDir = decks, worker = "font-browse-$theme")
            with(studio) {
                val fake = FakeGoogleFonts()
                onUi { controller.googleFonts = fake }
                restOnBeat(sceneIndex = 0, frameIndex = 0)
                onUi {
                    studioWorkspace.activeTab = StudioInspectorTab.Design
                    elementController.selectNode(TEXT_NODE)
                }
                settle()

                // Design → Text → Font → Browse Google Fonts….
                openElementFontPicker()
                automator.click(automator.waitForNode(text = "Browse Google Fonts…", timeout = 5.seconds))
                settle()
                val sheet = awaitDialog(FontSheetTags.BROWSE_TITLE)
                automator.waitForNode(tag = FontSheetTags.BROWSE_LIST, timeout = 20.seconds)
                val inter = automator.waitForNode(tag = FontSheetTags.BROWSE_ROW + "inter", timeout = 5.seconds)
                assertTrue(inter.contentDescription.orEmpty().contains("in deck"), "Inter, which the deck has, is marked In deck")
                captureDialog(sheet, "browse-fonts-$theme-1-open")

                // The search and the category strip narrow the list.
                type(sheet, "bitter")
                automator.waitForNode(tag = FontSheetTags.BROWSE_ROW + "bitter", timeout = 10.seconds)
                clickNode(sheet, "${FontSheetTags.BROWSE_CATEGORY}-mono")
                automator.waitForNode(tag = FontSheetTags.BROWSE_EMPTY, timeout = 10.seconds)
                clickNode(sheet, "${FontSheetTags.BROWSE_CATEGORY}-serif")
                automator.waitForNode(tag = FontSheetTags.BROWSE_ROW + "bitter", timeout = 10.seconds)
                clickNode(sheet, FontSheetTags.BROWSE_FILTER)
                automator.waitForNode(tag = FontSheetTags.BROWSE_VARIABLE_ONLY, timeout = 5.seconds)
                captureDialog(sheet, "browse-fonts-$theme-2-filter")
                inputFor(sheet).tap(KeyEvent.VK_ESCAPE)
                settle()

                // A failed download shows an inline message, and the deck does not change.
                val before = onUi { store.document }
                fake.gate = CountDownLatch(1)
                fake.failure = GoogleFontsException(GoogleFontsException.Reason.Network, "Could not download Bitter. Check the internet connection and try again.")
                clickNode(sheet, FontSheetTags.BROWSE_ROW + "bitter-add")
                automator.waitForNode(tag = "${FontSheetTags.BROWSE_STATUS}-progress", timeout = 5.seconds)
                captureDialog(sheet, "browse-fonts-$theme-3-downloading")
                fake.gate?.countDown()
                automator.waitForNode(tag = "${FontSheetTags.BROWSE_STATUS}-failed", timeout = 10.seconds)
                captureDialog(sheet, "browse-fonts-$theme-4-failed")
                assertEquals(before, onUi { store.document })

                // Add embeds Bitter and sets the text's font in one undo step; the stage gets the keyboard.
                fake.failure = null
                fake.gate = null
                clickNode(sheet, FontSheetTags.BROWSE_ROW + "bitter-add")
                automator.waitUntil(description = "the sheet closes", timeout = 10.seconds) { !sheet.isShowing }
                assertEquals("Add font “Bitter” to the text", onUi { store.undoLabel })
                assertTrue(onUi { store.document.fonts.any { it.family == "Bitter" } }, "Bitter is declared")
                assertTrue(onUi { textFont() } == "Bitter", "the text uses Bitter")
                automator.waitUntil(description = "the stage holds the keyboard", timeout = 5.seconds) { review.stageHasFocus }
                primaryChord(KeyEvent.VK_Z)
                automator.waitUntil(description = "one undo takes Bitter back", timeout = 5.seconds) { store.document == before }

                // The first Esc clears the search, the next closes the sheet and gives the stage the keyboard.
                onUi { studioWorkspace.fontSheets.browseGoogleFonts(elementController.textFontSheetTarget("body")) }
                val again = awaitDialog(FontSheetTags.BROWSE_TITLE)
                type(again, "lora")
                automator.waitForNode(tag = FontSheetTags.BROWSE_ROW + "lora", timeout = 10.seconds)

                inputFor(again).tap(KeyEvent.VK_ESCAPE)
                automator.waitForNode(tag = FontSheetTags.BROWSE_ROW + "inter", timeout = 10.seconds)
                assertTrue(onUi { again.isShowing }, "the first Esc only clears the search")
                inputFor(again).tap(KeyEvent.VK_ESCAPE)
                automator.waitUntil(description = "the second Esc closes the sheet", timeout = 5.seconds) { !again.isShowing }
                automator.waitUntil(description = "the stage holds the keyboard", timeout = 5.seconds) { review.stageHasFocus }
                assertFalse(onUi { studioWorkspace.fontSheets.isOpen })

                // Pairing from the keyboard only: Tab reaches the active row's Pair…, a kit and Use pairing.
                val fontsBefore = onUi { store.document.fonts }
                onUi { studioWorkspace.fontSheets.browseGoogleFonts(elementController.textFontSheetTarget("body")) }
                val keyboard = awaitDialog(FontSheetTags.BROWSE_TITLE)
                type(keyboard, "lora")
                automator.waitForNode(tag = FontSheetTags.BROWSE_ROW + "lora", timeout = 10.seconds)
                tabTo(keyboard, FontSheetTags.BROWSE_ROW + "lora-pair")
                inputFor(keyboard).tap(KeyEvent.VK_ENTER)
                val pairSheet = awaitDialog(FontSheetTags.PAIR_TITLE)
                assertEquals(ToggleableState.On, automator.waitForNode(tag = FontSheetTags.PAIR_LOCK + "body", timeout = 5.seconds).toggleableState)
                assertTrue(awaitKits().all { "Lora" in it }, "every pairing keeps Lora")
                tabTo(pairSheet, FontSheetTags.PAIR_KIT + "1")
                automator.waitUntil(description = "focus selects the second kit", timeout = 5.seconds) {
                    automator.findOneByTestTag(FontSheetTags.PAIR_KIT + "1")?.isSelected == true
                }
                tabTo(pairSheet, FontSheetTags.PAIR_USE)
                inputFor(pairSheet).tap(KeyEvent.VK_ENTER)
                automator.waitUntil(description = "the pairing is used", timeout = 20.seconds) { !pairSheet.isShowing }
                assertEquals("“${onUi { themeController.activeThemeName }}”: use font pairing", onUi { store.undoLabel })
                assertTrue(onUi { store.document.fonts != fontsBefore && store.document.fonts.any { it.family == "Lora" } }, "Lora is declared")
            }
        } finally {
            decks.toFile().deleteRecursively()
        }
    }

    private fun QaStudio.textFont(): String? =
        store.document.slides.firstNotNullOfOrNull { slide -> slide.nodes.firstOrNull { it.id == TEXT_NODE } }?.text?.font

    /** The family names under each suggested pairing, in order. */
    private fun QaStudio.kitDescriptions(): List<String> =
        (0 until 4).mapNotNull { automator.findOneByTestTag(FontSheetTags.PAIR_KIT + it)?.contentDescription }

    private suspend fun QaStudio.awaitKits(): List<String> {
        automator.waitUntil(description = "four pairings show", timeout = 30.seconds) { kitDescriptions().size == 4 }
        return kitDescriptions()
    }

    /** Waits for the previews to load their fonts, then for one more frame. */
    private suspend fun QaStudio.awaitPreviews() {
        delay(1500)
        settle()
    }

    /** The text of [role]'s dropdown in the Pair Fonts bar. */
    private fun QaStudio.roleDropdownText(role: FontRole): String? {
        val tag = FontSheetTags.PAIR_FAMILY + role.name.lowercase()
        return automator.findOneByTestTag(tag)?.text
    }

    /** The Display, Body and Code fonts the audition names. */
    private fun QaStudio.auditionFamilies(): Map<FontRole, String> {
        val text = checkNotNull(automator.findOneByTestTag(FontSheetTags.PAIR_AUDITION_NAMES)?.text)
        return FontRole.entries.associateWith { role ->
            Regex("${role.name}: (.*?)(?=   [A-Z][a-z]+: |$)").find(text)?.groupValues?.get(1)?.trim().orEmpty()
        }.also { families -> assertTrue(families.values.all { it.isNotEmpty() }, text) }
    }

    /** Opens Design → Text → Font; it retries a click that opened nothing. */
    private suspend fun QaStudio.openElementFontPicker(): AutomatorNode {
        automator.waitForNode(tag = "ciacola-doc-text-font-dropdown", timeout = 5.seconds)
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
            if (runCatching { automator.waitForNode(text = "Browse Google Fonts…", timeout = 2.seconds) }.isSuccess) return dropdown
            delay(300)
        }
        error("Design → Text → Font did not open")
    }

    /** Presses Tab in [dialog] until [tag] holds the keyboard. */
    private suspend fun QaStudio.tabTo(dialog: ComposeDialog, tag: String) {
        val keys = inputFor(dialog)
        repeat(40) {
            if (automator.findOneByTestTag(tag)?.isFocused == true) return
            keys.tap(KeyEvent.VK_TAB)
            settle()
        }
        error("Tab never reaches $tag")
    }

    private suspend fun QaStudio.primaryChord(keyCode: Int) {
        val primary = if (System.getProperty("os.name").orEmpty().lowercase().contains("mac")) KeyEvent.VK_META else KeyEvent.VK_CONTROL
        val keys = inputFor(window)
        keys.keyPress(primary)
        try {
            delay(30)
            keys.keyPress(keyCode)
            delay(24)
            keys.keyRelease(keyCode)
        } finally {
            keys.keyRelease(primary)
        }
        settle()
    }

    private suspend fun QaStudio.awaitDialog(title: String): ComposeDialog {
        var dialog: ComposeDialog? = null
        automator.waitUntil(description = "$title dialog shown", timeout = 10.seconds) {
            dialog = Window.getWindows().filterIsInstance<ComposeDialog>().firstOrNull { it.title == title && it.isShowing }
            dialog != null
        }
        settle()
        return checkNotNull(dialog)
    }

    private suspend fun QaStudio.clickNode(dialog: ComposeDialog, tag: String) =
        clickNode(dialog, automator.waitForNode(tag = tag, timeout = 5.seconds))

    private suspend fun QaStudio.clickNode(dialog: ComposeDialog, node: AutomatorNode) {
        val center = checkNotNull(node.centerOnScreen) { "${node.testTag} has no bounds" }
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

    /** Clicks the sheet's search field and types [text]. */
    private suspend fun QaStudio.type(dialog: ComposeDialog, text: String) {
        clickNode(dialog, FontSheetTags.BROWSE_SEARCH)
        val keys = inputFor(dialog)
        for (ch in text) {
            val code = KeyEvent.getExtendedKeyCodeForChar(ch.code)
            keys.keyPress(code)
            delay(20)
            keys.keyRelease(code)
            delay(30)
        }
        settle()
    }

    /**
     * Proves that the thumbnails draw the candidate fonts: wherever the fake served two kits a
     * different Body or Code file, those lines of their thumbnails differ pixel by pixel. The fonts
     * load from the fake's preview folder through the render config, as the app loads downloaded
     * families.
     */
    private suspend fun QaStudio.assertKitsDrawTheirFonts(sheet: ComposeDialog, kits: List<String>, fake: FakeGoogleFonts) {
        // A kit names its Display, Body and Code families in that order when all three differ.
        val families = kits.map { it.split(" · ") }.filter { it.size == 3 }
        check(families.size == kits.size) { "every kit names three families: $kits" }
        var compared = 0
        for ((role, band) in listOf(1 to BODY_BAND, 2 to CODE_BAND)) {
            val bands = kitBands(sheet, band)
            for (i in kits.indices) for (j in i + 1 until kits.size) {
                // Two candidates are told apart only when the fake served them different files.
                val a = fake.fileOf(families[i][role]) ?: continue
                val b = fake.fileOf(families[j][role]) ?: continue
                if (a == b) continue
                val difference = difference(bands[i], bands[j])
                println("FONT_SHEETS_DIFF ${families[i][role]} ($a) / ${families[j][role]} ($b): ${"%.3f".format(difference)}")
                assertTrue(difference > MIN_DIFFERENCE, "${families[i][role]} ($a) and ${families[j][role]} ($b) draw differently (difference $difference)")
                compared++
            }
        }
        assertTrue(compared > 0, "at least two kits differ in Body or Code: $kits")
    }

    /** The [band] (top and bottom, as shares of the slide height) of each kit thumbnail, from the sheet's surface. */
    private suspend fun QaStudio.kitBands(sheet: ComposeDialog, band: ClosedFloatingPointRange<Double>): List<BufferedImage> {
        val image = checkNotNull(onUi { dialogSurface(sheet) }) { "the sheet has a surface" }
        val (origin, scale) = onUi {
            val layer = checkNotNull(findSkiaLayer(sheet))
            layer.locationOnScreen to image.width.toDouble() / layer.width
        }
        return (0 until PairFontsState.KIT_COUNT).map { index ->
            val box = checkNotNull(automator.findOneByTestTag(FontSheetTags.PAIR_KIT + index)?.boundsOnScreen)
            val height = box.width * 9.0 / 16.0
            val x = ((box.x - origin.x + box.width * 0.1) * scale).toInt()
            val y = ((box.y - origin.y + height * band.start) * scale).toInt()
            image.getSubimage(x, y, (box.width * 0.8 * scale).toInt(), (height * (band.endInclusive - band.start) * scale).toInt())
        }
    }

    /** The share of pixels whose colour differs clearly between [a] and [b]. */
    private fun difference(a: BufferedImage, b: BufferedImage): Double {
        val width = minOf(a.width, b.width)
        val height = minOf(a.height, b.height)
        var changed = 0
        for (y in 0 until height) for (x in 0 until width) {
            val p = a.getRGB(x, y)
            val q = b.getRGB(x, y)
            val delta = (0..2).maxOf { shift -> (((p shr (shift * 8)) and 0xFF) - ((q shr (shift * 8)) and 0xFF)).absoluteValue }
            if (delta > MIN_PIXEL_CHANGE) changed++
        }
        return changed.toDouble() / (width * height)
    }

    /** Saves the dialog window from its own surface. */
    private suspend fun QaStudio.captureDialog(dialog: ComposeDialog, name: String) {
        val dir = captureDir ?: return
        dir.mkdirs()
        settle()
        val image = checkNotNull(onUi { dialogSurface(dialog) }) { "the dialog has a surface to capture" }
        ImageIO.write(image, "png", File(dir, "$name.png"))
        println("FONT_SHEETS_EVIDENCE ${File(dir, "$name.png").absolutePath}")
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

    private val fakes = mutableListOf<FakeGoogleFonts>()

    private companion object {
        // The sample slide puts the body at 42 to 70 % of its height and the code at 74 to 88 %.
        val BODY_BAND = 0.42..0.70
        val CODE_BAND = 0.74..0.88

        /**
         * A pixel changes when one of its channels moves by more than this many levels of 255. Two near
         * weights of one design move a small line in the light theme by 38 levels at most.
         */
        const val MIN_PIXEL_CHANGE = 16

        /**
         * Two fonts draw differently when more than this share of a line's pixels changes. The same
         * file draws a pixel-identical line (0.0); two weights of one mono design differ by 0.04 or more.
         */
        const val MIN_DIFFERENCE = 0.002

        const val DECK_ID = "foundation"
        const val TEXT_NODE = "s1:eyebrow"
    }
}

package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogResource
import dev.sebastiano.ciacola.core.fonts.google.DeckGoogleFontsPickerSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontDeckEdit
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsException
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsPickerSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsProgress
import dev.sebastiano.ciacola.core.fonts.google.PreparedGoogleFontFamily
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Window
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.skiko.toBufferedImage
import org.junit.Rule

/**
 * Search Google Fonts from the Font cycle Add picker, in a real Studio window, in the dark and the
 * light chrome: the popup lists catalog families, shows a download in progress, a failed download
 * and the offline state, and a picked family is declared and added to the list in one undo step.
 *
 * The catalog is the real offline one. A fake source stands in for the download, so the test
 * never reaches the network and writes no font files. Crops of the popup and of the Animate pane
 * go to `CIACOLA_SPECTRE_CAPTURE_DIR` (or the QA evidence directory); each path is printed as
 * `GOOGLE_FONTS_EVIDENCE`.
 */
class FontCycleGoogleFontsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    /** The real catalog search, with a download that waits on [gate] and then fails with [failure] or succeeds. */
    private class FakeGoogleFonts : GoogleFontsPickerSource {
        @Volatile var offline = false
        @Volatile var failure: GoogleFontsException? = null
        @Volatile var gate: CountDownLatch? = null
        val downloaded = setOf("bitter", "lobster")

        override fun search(text: String, declaredFamilies: List<String>, limit: Int) =
            DeckGoogleFontsPickerSource.searchCatalog(GoogleFontsCatalogResource.catalog, text, declaredFamilies, limit)

        override fun isDownloaded(family: GoogleFontFamily) = family.slug in downloaded

        override fun isOffline() = offline

        override fun prepare(family: GoogleFontFamily, onProgress: (GoogleFontsProgress) -> Unit): PreparedGoogleFontFamily {
            onProgress(GoogleFontsProgress(family.family, "${family.family}[wght].ttf", 1, 3))
            gate?.await(60, TimeUnit.SECONDS)
            failure?.let { throw it }
            // A system face keeps the fixture free of font files: the edit is what this test checks.
            val faces = listOf(DeckFontDeclaration(family = family.family, system = true, fallback = "Inter"))
            return object : PreparedGoogleFontFamily {
                override val family: String = family.family

                override fun commit(store: DeckDocumentStore, label: String, then: (DeckDocument) -> DeckDocument): Boolean =
                    store.edit(label) { then(GoogleFontDeckEdit.apply(it, mapOf(family.family to faces))) }

                override fun discard() = Unit
            }
        }
    }

    private fun fixture(): DeckDocument = DeckDocument(
        id = "font-cycle-google-fixture",
        title = "Font cycle Google Fonts fixture",
        fonts = listOf(
            DeckFontDeclaration(family = "Inter", src = "fonts/Inter-Regular.ttf", weight = 400),
            DeckFontDeclaration(family = "Fredoka", src = "fonts/Fredoka-VariableFont_wdth_wght.ttf", variable = true),
        ),
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Font cycle",
                background = Fill.Solid("#0B0D12"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 160.0, y = 300.0, w = 1600.0, h = 360.0),
                        text = TextPayload(value = RichTextValue.Plain("Cycling fonts"), size = 180.0, weight = 700),
                        builds = listOf(
                            Build.Enter(
                                beat = 1,
                                effect = MotionPresetDeclarations.FONT_CYCLE,
                                by = DeliveryBy.Character,
                                durationMs = 1200,
                                args = mapOf("fonts" to JsonPrimitive("Inter, Fredoka")),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun QaStudio.fonts(): String? =
        store.document.slides.first().nodes.first { it.id == "title" }.builds.single().let { build ->
            (build as Build.Enter).args["fonts"]?.jsonPrimitive?.content
        }

    private fun QaStudio.outDir(): File = (defaultSpectreCaptureDir() ?: evidenceDir).also { it.mkdirs() }

    private fun write(image: BufferedImage, file: File) {
        check(ImageIO.write(image, "png", file)) { "Failed to write $file" }
        println("GOOGLE_FONTS_EVIDENCE ${file.absolutePath}")
    }

    /**
     * Saves the popup tagged [tag]. A popup in its own native window is captured from that window's
     * Skia surface; a popup drawn in the Studio window is cut from it. Never a desktop capture.
     */
    private suspend fun QaStudio.popupCrop(tag: String, name: String) {
        settle()
        delay(200)
        val box = checkNotNull(automator.findOneByTestTag(tag)?.boundsOnScreen) { "Missing $tag" }
        val own = runOnEdt {
            Window.getWindows()
                .filter { it.isShowing && it !== window && it.bounds.contains(box.x + box.width / 2, box.y + box.height / 2) }
                .firstNotNullOfOrNull { w -> findSkiaLayer(w)?.screenshot()?.let { bitmap -> bitmap.toBufferedImage().also { bitmap.close() } } }
        }
        // In the Studio window, a margin keeps the popup's shadow and the picker it opens from.
        val margin = java.awt.Rectangle(box.x - CROP_MARGIN, box.y - CROP_MARGIN, box.width + 2 * CROP_MARGIN, box.height + 2 * CROP_MARGIN)
        write(own ?: cropOfWindow(margin), File(outDir(), "$name.png"))
    }

    /** The part of the Studio window under [box] (screen points), from the window's own frame. */
    private suspend fun QaStudio.cropOfWindow(box: java.awt.Rectangle): BufferedImage {
        val image = screenshot()
        val origin = window.locationOnScreen
        val scale = image.width.toDouble() / window.width.coerceAtLeast(1)
        val x = ((box.x - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
        val y = ((box.y - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
        val w = (box.width * scale).toInt().coerceIn(1, image.width - x)
        val h = (box.height * scale).toInt().coerceIn(1, image.height - y)
        return image.getSubimage(x, y, w, h)
    }

    /** Saves the Animate pane, cut from the window at its bounds at this moment. */
    private suspend fun QaStudio.paneCrop(name: String) {
        val pane = checkNotNull(automator.findOneByTestTag("ciacola-doc-animate-panel-root")?.boundsOnScreen) { "Missing Animate pane" }
        write(cropOfWindow(pane), File(outDir(), "$name.png"))
    }

    /** Scrolls the Animate pane until [tag] sits inside the pane, clear of its sticky header and bottom fade. */
    private suspend fun QaStudio.scrollIntoView(tag: String): AutomatorNode {
        automator.waitForNode(tag = tag, timeout = 10.seconds)
        val wheel = inputFor(window)
        repeat(40) {
            val pane = checkNotNull(automator.findOneByTestTag("ciacola-doc-animate-panel-root")?.boundsOnScreen)
            val box = automator.findOneByTestTag(tag)?.boundsOnScreen
            if (box != null && box.height > 4 && box.y > pane.y + 90 && box.y + box.height < pane.y + pane.height - 40) {
                return checkNotNull(automator.findOneByTestTag(tag))
            }
            val down = box == null || box.height <= 4 || box.y > pane.y + pane.height / 2
            wheel.mouseMove(pane.x + pane.width / 2, pane.y + 160)
            wheel.mouseWheel(if (down) 1 else -1)
            delay(60)
            settle()
        }
        return checkNotNull(automator.findOneByTestTag(tag)) { "$tag is on screen" }
    }

    /** Opens Add font family, then Search Google Fonts; a click while a popup closes can open nothing, so it retries. */
    private suspend fun QaStudio.openGoogleSearch() {
        for (attempt in 1..3) {
            automator.click(scrollIntoView("ciacola-track-font-cycle-add"))
            settle()
            val item = runCatching { automator.waitForNode(text = "Search Google Fonts…", timeout = 2.seconds) }.getOrNull()
            if (item != null) {
                automator.click(item)
                settle()
                if (runCatching { automator.waitForNode(tag = "ciacola-track-font-cycle-add-google-list", timeout = 5.seconds) }.isSuccess) return
            }
            delay(300)
        }
        error("Search Google Fonts never opened")
    }

    private suspend fun QaStudio.key(code: Int) {
        val keys = inputFor(window)
        keys.keyPress(code)
        delay(50)
        keys.keyRelease(code)
        delay(60)
        settle()
    }

    /** Clicks the search field of the open Google Fonts popup and types [text] into it. */
    private suspend fun QaStudio.type(text: String) {
        automator.click(automator.waitForNode(tag = "ciacola-track-font-cycle-add-google-search", timeout = 5.seconds))
        settle()
        val keys = inputFor(window)
        for (ch in text) {
            val code = KeyEvent.getExtendedKeyCodeForChar(ch.code)
            keys.keyPress(code)
            delay(20)
            keys.keyRelease(code)
            delay(30)
        }
        settle()
    }

    private fun runScenario(preset: DeckThemePreset, theme: String) = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(preset = preset, worker = "font-cycle-google-$theme", documentFactory = { fixture() to deckSpecimens { } })
        val fake = FakeGoogleFonts()
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            onUi {
                studioWorkspace.inspectorWidthDp = 420f
                controller.googleFonts = fake
                val track = controller.snapshot.trackRefsByTrackId.values
                    .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                    .single { it.nodeId == "title" }
                controller.selectTrack(track.trackId)
                studioWorkspace.activeTab = StudioInspectorTab.Animate
            }
            settle()
            automator.waitForNode(tag = "ciacola-animate-section-track-font-cycle", timeout = 5.seconds)

            // 1. The search lists the catalog's most popular families the deck does not have yet.
            openGoogleSearch()
            popupCrop("ciacola-track-font-cycle-add-google-popup", "google-fonts-$theme-1-results")

            // 2. A pick shows its download in the popup.
            type("bitter")
            automator.waitForNode(tag = "ciacola-track-font-cycle-add-google-family-bitter", timeout = 5.seconds)
            fake.gate = CountDownLatch(1)
            fake.failure = GoogleFontsException(
                GoogleFontsException.Reason.Network,
                "Could not download ofl/bitter/Bitter[wght].ttf (cdn.jsdelivr.net: HTTP 503; raw.githubusercontent.com: HTTP 503). Check the internet connection and try again.",
            )
            automator.click(automator.waitForNode(tag = "ciacola-track-font-cycle-add-google-family-bitter", timeout = 5.seconds))
            automator.waitForNode(tag = "ciacola-track-font-cycle-add-google-progress", timeout = 5.seconds)
            popupCrop("ciacola-track-font-cycle-add-google-popup", "google-fonts-$theme-2-downloading")

            // 3. A failed download stays in the popup, with its message; the deck is unchanged.
            fake.gate?.countDown()
            automator.waitForNode(tag = "ciacola-track-font-cycle-add-google-failed", timeout = 10.seconds)
            assertEquals("Inter, Fredoka", fonts())
            popupCrop("ciacola-track-font-cycle-add-google-popup", "google-fonts-$theme-3-failed")

            // Esc clears the search, the next Esc closes the popup.
            key(KeyEvent.VK_ESCAPE)
            key(KeyEvent.VK_ESCAPE)
            automator.waitUntil(description = "the Google Fonts popup closes", timeout = 5.seconds) {
                automator.findOneByTestTag("ciacola-track-font-cycle-add-google-popup") == null
            }

            // 4. Offline, only downloaded families can be picked.
            fake.offline = true
            fake.failure = null
            fake.gate = null
            openGoogleSearch()
            automator.waitForNode(tag = "ciacola-track-font-cycle-add-google-offline", timeout = 5.seconds)
            type("lobster")
            automator.waitForNode(tag = "ciacola-track-font-cycle-add-google-family-lobster", timeout = 5.seconds)
            popupCrop("ciacola-track-font-cycle-add-google-popup", "google-fonts-$theme-4-offline")

            // 5. A downloaded family is declared and added to the list in one undo step.
            val fontsBefore = store.document.fonts
            automator.click(automator.waitForNode(tag = "ciacola-track-font-cycle-add-google-family-lobster", timeout = 5.seconds))
            automator.waitUntil(description = "Lobster joins the list", timeout = 5.seconds) { fonts() == "Inter, Fredoka, Lobster" }
            assertEquals("Add font family “Lobster”", store.undoLabel)
            assertEquals(DeckFontDeclaration(family = "Lobster", system = true, fallback = "Inter"), store.document.fonts.last())
            scrollIntoView("ciacola-track-font-cycle-add")
            paneCrop("google-fonts-$theme-5-added")
            onUi { store.undo() }
            settle()
            assertEquals("Inter, Fredoka", fonts(), "one undo takes the family out of the list")
            assertEquals(fontsBefore, store.document.fonts, "the same undo takes back its declaration")
        }
    }

    private companion object {
        /** Screen points kept around a popup cut from the Studio window. */
        const val CROP_MARGIN = 48
    }

    @Test
    fun googleFontsSearchInTheDarkChrome() = runScenario(DeckThemePreset.StageDark, "dark")

    @Test
    fun googleFontsSearchInTheLightChrome() = runScenario(DeckThemePreset.KeynoteLight, "light")
}

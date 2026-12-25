package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.InstalledFontFamilies
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontCategory
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontLicense
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalog
import dev.sebastiano.ciacola.core.fonts.google.DeckGoogleFontsPickerSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontDeckEdit
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontPreviewSubsetSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontPreviews
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsException
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsTransport
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsPickerSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsProgress
import dev.sebastiano.ciacola.core.fonts.google.PreparedGoogleFontFamily
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalInstalledFontFamilies
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * The Font cycle pickers offer the Google Fonts catalog through Search Google Fonts. A picked
 * family is declared in the deck and put in the list in one undo step. The popup shows the
 * download, a failure and the offline state. A fake source stands in for the catalog and the
 * network, so no test downloads anything.
 */
@OptIn(ExperimentalTestApi::class)
class FontCycleGoogleFontsTest {

    private fun googleFamily(name: String, slug: String, rank: Int) = GoogleFontFamily(
        family = name,
        repoDir = "ofl/$slug",
        license = GoogleFontLicense.Ofl,
        categories = listOf(GoogleFontCategory.Serif),
        subStyle = null,
        popularityRank = rank,
        weights = listOf(400),
        hasUpright = true,
        hasItalicStyle = false,
        axes = emptyList(),
        xHeightRatio = null,
        capWidthRatio = null,
        contrastRatio = null,
        serifScore = null,
        isMono = null,
        hasLatinCoverage = true,
        subsets = listOf("latin"),
    )

    private val bitter = googleFamily("Bitter", "bitter", rank = 1)
    private val lobster = googleFamily("Lobster", "lobster", rank = 2)

    /** A [GoogleFontsPickerSource] with no network: [prepare] waits on [gate] and fails with [failure]. */
    private inner class FakeGoogleFonts(override val previews: GoogleFontPreviews? = null) : GoogleFontsPickerSource {
        private val catalog = GoogleFontsCatalog(source = null, families = listOf(bitter, lobster, googleFamily("Inter", "inter", 3)))
        @Volatile var offline = false
        @Volatile var failure: GoogleFontsException? = null
        @Volatile var gate: CountDownLatch? = null
        val downloaded = mutableSetOf<String>()
        val discarded = mutableListOf<String>()
        @Volatile var interrupted = false

        override fun search(text: String, declaredFamilies: List<String>, limit: Int) =
            DeckGoogleFontsPickerSource.searchCatalog(catalog, text, declaredFamilies, limit)

        override fun isDownloaded(family: GoogleFontFamily) = family.slug in downloaded

        override fun isOffline() = offline

        override fun prepare(family: GoogleFontFamily, onProgress: (GoogleFontsProgress) -> Unit): PreparedGoogleFontFamily {
            onProgress(GoogleFontsProgress(family.family, "${family.family}.ttf", 1, 3))
            // The wait ignores interrupts, like a copy that is already past its last blocking call.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (gate?.let { it.count > 0 } == true && System.nanoTime() < deadline) {
                try {
                    gate?.await(50, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
            failure?.let { throw it }
            val faces = listOf(DeckFontDeclaration(family = family.family, src = "fonts/${family.slug}/${family.family}[wght].ttf", variable = true))
            return object : PreparedGoogleFontFamily {
                override val family: String = family.family

                override fun commit(store: DeckDocumentStore, label: String, then: (DeckDocument) -> DeckDocument): Boolean =
                    store.edit(label) { then(GoogleFontDeckEdit.apply(it, mapOf(family.family to faces))) }

                override fun discard() {
                    discarded += family.family
                }
            }
        }
    }

    private fun deck(fonts: String): DeckDocument {
        val doc = TimelineFixtures.deck()
        val build = Build.Enter(
            beat = 1,
            effect = MotionPresetDeclarations.FONT_CYCLE,
            by = DeliveryBy.Word,
            durationMs = 1200,
            args = mapOf("fonts" to JsonPrimitive(fonts)),
        )
        return doc.copy(
            fonts = listOf("Fraunces", "Inter").map { DeckFontDeclaration(family = it, src = "fonts/$it.ttf") },
            slides = doc.slides.map { slide ->
                slide.copy(nodes = slide.nodes.map { if (it.id == "s1:prose") it.copy(builds = listOf(build)) else it })
            },
        )
    }

    private fun DocumentTimelineController.fonts(): String? {
        val build = store.document.slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds.single()
        return BuildEffectEdits.argsOf(build)[FontCycleEdits.ARG]?.jsonPrimitive?.content
    }

    private fun ComposeUiTest.show(fonts: String, source: GoogleFontsPickerSource?): DocumentTimelineController = show(deck(fonts), source)

    private fun ComposeUiTest.show(document: DeckDocument, source: GoogleFontsPickerSource?): DocumentTimelineController {
        val controller = TimelineFixtures.controller(document)
        controller.googleFonts = source
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" }
        controller.selectTrack(track.trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalInstalledFontFamilies provides InstalledFontFamilies { emptyList() }) {
                    Box(Modifier.size(420.dp, 900.dp)) { DocumentTimelineMotionInspector(controller = controller) }
                }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.tag(tag: String) = onNodeWithTag(tag, useUnmergedTree = true)

    private fun ComposeUiTest.waitForTag(tag: String) = waitUntil(timeoutMillis = 5_000) {
        onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    /** An offline picker looks for the network every two seconds of the test clock, which runs with the wait. */
    private fun ComposeUiTest.waitForTagGone(tag: String) = waitUntil(timeoutMillis = 10_000) {
        onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
    }

    private fun ComposeUiTest.openAddSearch() {
        tag("ciacola-track-font-cycle-add").performScrollTo().performClick()
        waitForIdle()
        tag("ciacola-track-font-cycle-add-google").performClick()
        waitForTag("ciacola-track-font-cycle-add-google-family-bitter")
    }

    @Test
    fun `adding a Google family declares it and appends it in one undo step`() = runComposeUiTest {
        val controller = show("Inter", FakeGoogleFonts())
        val before = controller.store.document.fonts
        openAddSearch()
        // Families the deck declares (and the bundled Inter) are not listed.
        tag("ciacola-track-font-cycle-add-google-family-inter").assertDoesNotExist()
        tag("ciacola-track-font-cycle-add-google-family-bitter").performClick()
        waitUntil(timeoutMillis = 5_000) { controller.fonts() == "Inter, Bitter" }
        waitForIdle()

        assertEquals("Add font family “Bitter”", controller.store.undoLabel)
        assertEquals("fonts/bitter/Bitter[wght].ttf", controller.store.document.fonts.last().src)
        tag("ciacola-track-font-cycle-add-google-popup").assertDoesNotExist()

        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertEquals("Inter", controller.fonts(), "one undo takes the family out of the list")
        assertEquals(before, controller.store.document.fonts, "the same undo takes back its declaration")
    }

    @Test
    fun `result rows show each name in its own font when the source has previews`() = runComposeUiTest {
        val fontsDir = listOf(File("deck/src/desktopMain/resources/fonts"), File("../deck/src/desktopMain/resources/fonts")).first { it.isDirectory }
        val inter = File(fontsDir, "Inter-Regular.ttf").readBytes()
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        // A fake Google Fonts: every stylesheet names one subset, served from a bundled font.
        val transport = GoogleFontsTransport { url, _ ->
            requests += url
            if (url.startsWith(GoogleFontPreviewSubsetSource.CSS_ENDPOINT)) {
                "@font-face { src: url(https://fonts.gstatic.com/l/font?kit=test) format('truetype'); }".toByteArray()
            } else {
                inter
            }
        }
        val cache = Files.createTempDirectory("font-cycle-previews")
        show("Inter", FakeGoogleFonts(previews = GoogleFontPreviews(GoogleFontPreviewSubsetSource(transport), cache)))
        openAddSearch()

        val preview = hasContentDescription("Bitter") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image)
        waitUntil(timeoutMillis = 5_000) { onAllNodes(preview, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(requests.any { it.contains("family=Bitter") }, "No preview was fetched for Bitter: $requests")
        tag("ciacola-track-font-cycle-add-google-family-bitter").assertExists()
    }

    @Test
    fun `opening the popup warms up the preview downloads once, off the UI thread`() = runComposeUiTest {
        val warmUpThreads = java.util.Collections.synchronizedList(mutableListOf<Thread>())
        val transport = object : GoogleFontsTransport {
            override fun get(url: String, maxBytes: Long): ByteArray = throw java.io.IOException("offline")

            override fun warmUp() {
                warmUpThreads += Thread.currentThread()
            }
        }
        val cache = Files.createTempDirectory("font-cycle-warm-up")
        val controller = show("Inter", FakeGoogleFonts(previews = GoogleFontPreviews(GoogleFontPreviewSubsetSource(transport), cache)))
        val uiThread = runOnUiThread { Thread.currentThread() }
        val trackId = (controller.selection as DocumentTimelineSelection.Track).trackId
        openAddSearch()
        waitUntil(timeoutMillis = 5_000) { warmUpThreads.isNotEmpty() }

        // Close the popup with its section, then open it again: the store is already warm.
        runOnIdle { controller.selection = DocumentTimelineSelection.None }
        waitForIdle()
        runOnIdle { controller.selectTrack(trackId) }
        waitForIdle()
        openAddSearch()
        waitForIdle()

        assertEquals(1, warmUpThreads.size, "The warm-up runs once for a previews store.")
        assertTrue(warmUpThreads.single() !== uiThread, "The warm-up ran on the UI thread.")
    }

    @Test
    fun `without previews the result rows keep the plain names`() = runComposeUiTest {
        show("Inter", FakeGoogleFonts())
        openAddSearch()
        waitForIdle()
        assertTrue(onAllNodes(hasText("Bitter"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        val preview = hasContentDescription("Bitter") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image)
        assertTrue(onAllNodes(preview, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a row picker replaces its family with a Google family`() = runComposeUiTest {
        val controller = show("Comic Sans, Inter", FakeGoogleFonts())
        tag("ciacola-track-font-cycle-0-family").performScrollTo().performClick()
        waitForIdle()
        tag("ciacola-track-font-cycle-0-choice-google").performClick()
        waitForTag("ciacola-track-font-cycle-0-google-search")
        tag("ciacola-track-font-cycle-0-google-search").performTextInput("lob")
        waitForTag("ciacola-track-font-cycle-0-google-family-lobster")
        tag("ciacola-track-font-cycle-0-google-family-bitter").assertDoesNotExist()
        tag("ciacola-track-font-cycle-0-google-family-lobster").performClick()
        waitUntil(timeoutMillis = 5_000) { controller.fonts() == "Lobster, Inter" }
        assertEquals("Change font family to “Lobster”", controller.store.undoLabel)
    }

    @Test
    fun `Enter right after typing does not add a family of the search before`() = runComposeUiTest {
        val source = FakeGoogleFonts().apply { gate = CountDownLatch(1) }
        val controller = show("Inter", source)
        openAddSearch()
        val search = tag("ciacola-track-font-cycle-add-google-search")
        // No frame passes between the two, so the list still shows the families of the empty search.
        mainClock.autoAdvance = false
        search.performTextInput("lob")
        search.performKeyInput { pressKey(Key.Enter) }
        mainClock.autoAdvance = true
        waitForTagGone("ciacola-track-font-cycle-add-google-family-bitter")
        tag("ciacola-track-font-cycle-add-google-progress").assertDoesNotExist()

        search.performKeyInput { pressKey(Key.Enter) }
        waitForTag("ciacola-track-font-cycle-add-google-progress")
        source.gate?.countDown()
        waitUntil(timeoutMillis = 5_000) { controller.store.canUndo }
        assertEquals("Inter, Lobster", controller.fonts())
    }

    /** Picks Lobster in the Google Fonts search of the row at [index], and leaves it downloading. */
    private fun ComposeUiTest.downloadForRow(index: Int) {
        tag("ciacola-track-font-cycle-$index-family").performScrollTo().performClick()
        waitForIdle()
        tag("ciacola-track-font-cycle-$index-choice-google").performClick()
        waitForTag("ciacola-track-font-cycle-$index-google-family-lobster")
        tag("ciacola-track-font-cycle-$index-google-family-lobster").performClick()
        waitForTag("ciacola-track-font-cycle-$index-google-progress")
    }

    private fun assertReplaces(fonts: String, row: Int, movedTo: String, expected: String) = runComposeUiTest {
        val source = FakeGoogleFonts().apply { gate = CountDownLatch(1) }
        val controller = show(fonts, source)
        downloadForRow(row)
        runOnIdle { controller.store.edit("Move") { deck(movedTo) } }
        waitForIdle()
        source.gate?.countDown()
        waitUntil(timeoutMillis = 5_000) { controller.store.undoLabel == "Change font family to “Lobster”" || source.discarded.isNotEmpty() }
        assertEquals(expected, controller.fonts())
    }

    @Test
    fun `a family that downloads replaces the one it was picked for, wherever that moved`() =
        assertReplaces("Comic Sans, Fraunces, Inter", row = 0, movedTo = "Fraunces, Comic Sans, Inter", expected = "Fraunces, Lobster, Inter")

    /** The pickers never add a family twice, but a deck file can hold one twice. */
    @Test
    fun `a family that downloads replaces the right one of two equal families`() =
        assertReplaces("Inter, Fraunces, Inter", row = 2, movedTo = "Comic Sans, Inter, Fraunces, Inter", expected = "Comic Sans, Inter, Fraunces, Lobster")

    @Test
    fun `a family that downloads changes nothing when the one it was picked for is gone`() = runComposeUiTest {
        val source = FakeGoogleFonts().apply { gate = CountDownLatch(1) }
        val controller = show("Comic Sans, Fraunces, Inter", source)
        downloadForRow(0)
        val without = deck("Fraunces, Inter")
        runOnIdle { controller.store.edit("Remove") { without } }
        waitForIdle()
        source.gate?.countDown()
        waitUntil(timeoutMillis = 5_000) { controller.store.undoLabel == "Change font family to “Lobster”" || source.discarded.isNotEmpty() }
        assertEquals(without, controller.store.document)

        // The family comes back with an undo: its search does not.
        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertEquals("Comic Sans, Fraunces, Inter", controller.fonts())
        tag("ciacola-track-font-cycle-0-google-popup").assertDoesNotExist()
    }

    @Test
    fun `clearing the search with a click gives the keyboard back to the field`() = runComposeUiTest {
        show("Inter", FakeGoogleFonts())
        openAddSearch()
        tag("ciacola-track-font-cycle-add-google-search").performTextInput("zzzz")
        waitForIdle()
        tag("Jewel.Search.Clear").performClick()
        waitForIdle()
        tag("ciacola-track-font-cycle-add-google-search").assertIsFocused()
    }

    @Test
    fun `the popup shows the download, then a failure with the message`() = runComposeUiTest {
        val source = FakeGoogleFonts().apply {
            gate = CountDownLatch(1)
            failure = GoogleFontsException(GoogleFontsException.Reason.Network, "Could not download ofl/bitter/Bitter[wght].ttf.")
        }
        val controller = show("Inter", source)
        openAddSearch()
        tag("ciacola-track-font-cycle-add-google-family-bitter").performClick()
        waitForTag("ciacola-track-font-cycle-add-google-progress")
        // While one family downloads, no other can be picked.
        tag("ciacola-track-font-cycle-add-google-family-lobster").assertIsNotEnabled()

        source.gate?.countDown()
        waitForTag("ciacola-track-font-cycle-add-google-failed")
        assertEquals("Inter", controller.fonts(), "a failed download changes nothing")
        assertFalse(controller.store.canUndo)
        tag("ciacola-track-font-cycle-add-google-popup").assertExists()
    }

    @Test
    fun `offline, only downloaded families can be added`() = runComposeUiTest {
        val source = FakeGoogleFonts().apply {
            offline = true
            downloaded += "lobster"
        }
        val controller = show("Inter", source)
        openAddSearch()
        waitForTag("ciacola-track-font-cycle-add-google-offline")
        tag("ciacola-track-font-cycle-add-google-family-bitter").assertIsNotEnabled()
        tag("ciacola-track-font-cycle-add-google-family-lobster").performClick()
        waitUntil(timeoutMillis = 5_000) { controller.fonts() == "Inter, Lobster" }
    }

    @Test
    fun `families can be added again when the network comes back`() = runComposeUiTest {
        val source = FakeGoogleFonts().apply { offline = true }
        val controller = show("Inter", source)
        openAddSearch()
        waitForTag("ciacola-track-font-cycle-add-google-offline")

        source.offline = false
        waitForTagGone("ciacola-track-font-cycle-add-google-offline")
        tag("ciacola-track-font-cycle-add-google-family-bitter").performClick()
        waitUntil(timeoutMillis = 5_000) { controller.fonts() == "Inter, Bitter" }
    }

    @Test
    fun `a download that failed offline can be tried again when the network comes back`() = runComposeUiTest {
        val source = FakeGoogleFonts().apply {
            gate = CountDownLatch(1)
            failure = GoogleFontsException(GoogleFontsException.Reason.Network, "Could not download ofl/bitter/Bitter[wght].ttf.")
        }
        val controller = show("Inter", source)
        openAddSearch()
        tag("ciacola-track-font-cycle-add-google-family-bitter").performClick()
        waitForTag("ciacola-track-font-cycle-add-google-progress")
        source.offline = true
        source.gate?.countDown()
        waitForTag("ciacola-track-font-cycle-add-google-failed")
        waitForIdle()
        assertTrue(onAllNodes(hasText("Try again")).fetchSemanticsNodes().isEmpty(), "offline, there is nothing to try yet")

        source.offline = false
        source.failure = null
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasText("Try again")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Try again").performClick()
        waitUntil(timeoutMillis = 5_000) { controller.fonts() == "Inter, Bitter" }
    }

    @Test
    fun `a family that downloads is not added to another animation selected meanwhile`() = runComposeUiTest {
        val source = FakeGoogleFonts().apply { gate = CountDownLatch(1) }
        val doc = deck("Inter")
        val cycle = doc.slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds
        val controller = show(
            doc.copy(
                slides = doc.slides.map { slide ->
                    slide.copy(nodes = slide.nodes.map { if (it.id == "s1:aside") it.copy(builds = cycle) else it })
                },
            ),
            source,
        )
        openAddSearch()
        tag("ciacola-track-font-cycle-add-google-family-bitter").performClick()
        waitForTag("ciacola-track-font-cycle-add-google-progress")
        runOnIdle {
            controller.selectTrack(
                controller.snapshot.trackRefsByTrackId.values
                    .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                    .single { it.slideId == "s001" && it.nodeId == "s1:aside" }
                    .trackId,
            )
        }
        waitForIdle()
        tag("ciacola-track-font-cycle-add-google-popup").assertDoesNotExist()
        source.gate?.countDown()
        waitUntil(timeoutMillis = 5_000) { source.discarded == listOf("Bitter") }
        assertFalse(controller.store.canUndo, "neither animation changed")
    }

    @Test
    fun `closing the popup during a download discards the copied files`() = runComposeUiTest {
        val source = FakeGoogleFonts().apply { gate = CountDownLatch(1) }
        val controller = show("Inter", source)
        openAddSearch()
        tag("ciacola-track-font-cycle-add-google-family-bitter").performClick()
        waitForTag("ciacola-track-font-cycle-add-google-progress")
        // Selecting another track removes the section, and with it the popup.
        runOnIdle { controller.selection = DocumentTimelineSelection.None }
        waitForIdle()
        source.gate?.countDown()
        waitUntil(timeoutMillis = 5_000) { source.discarded == listOf("Bitter") }
        assertTrue(source.interrupted, "closing the popup interrupts the download")
        assertEquals("Inter", controller.fonts())
        assertFalse(controller.store.canUndo)
    }

    @Test
    fun `without a Google Fonts source the pickers offer no search`() = runComposeUiTest {
        show("Inter", source = null)
        tag("ciacola-track-font-cycle-add").performScrollTo().performClick()
        waitForIdle()
        tag("ciacola-track-font-cycle-add-deck-Fraunces").assertExists()
        tag("ciacola-track-font-cycle-add-google").assertDoesNotExist()
    }

    @Test
    fun `captions name the category and a downloaded family`() {
        assertEquals("Serif", googleFontCaption(bitter, downloaded = false))
        assertEquals("Serif · Downloaded", googleFontCaption(bitter, downloaded = true))
        assertEquals("Adding Bitter…", googleFontsProgressText(GoogleFontsBrowserStatus.Adding("Bitter", null)))
        assertEquals(
            "Downloading Bitter: 2 of 3 files",
            googleFontsProgressText(GoogleFontsBrowserStatus.Adding("Bitter", GoogleFontsProgress("Bitter", "x.ttf", 2, 3))),
        )
    }
}

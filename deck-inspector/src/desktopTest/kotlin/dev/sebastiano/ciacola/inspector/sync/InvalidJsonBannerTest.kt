package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import java.io.File
import javax.imageio.ImageIO
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

@OptIn(ExperimentalTestApi::class)
class InvalidJsonBannerTest {

    private val filePath = "/decks/talk.deck.json"

    private val document = DeckDocument(
        id = "talk",
        title = "Talk",
        slides = listOf(
            SlideSpec(id = "s1", title = "Intro"),
            SlideSpec(
                id = "s68",
                title = "Fonts",
                nodes = listOf(
                    NodeSpec(
                        id = "s68:chip-font",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 200.0, h = 40.0),
                        text = TextPayload(value = RichTextValue.Plain("Chip font")),
                    ),
                ),
            ),
        ),
    )

    private val buildsIssue = DocumentIssue(
        severity = IssueSeverity.LoadError,
        code = "SCHEMA_DECODE_ERROR",
        address = "s68/s68:chip-font/builds",
        message = "Unexpected JSON token at offset 1234: Expected JsonArray, but had JsonObject as the serialized " +
            "body of kotlin.collections.ArrayList at path: \$.slides[1].nodes[0].builds\nJSON input: {\"id\":…",
    )

    private val syntaxIssue = DocumentIssue(
        severity = IssueSeverity.LoadError,
        code = "MALFORMED_JSON",
        address = "<root>",
        message = "Unexpected JSON token at offset 412: Expected end of the object '}', but had ',' instead",
        line = 42,
        column = 17,
    )

    private class FakeHandoff(connected: Boolean) : DeckErrorAgentHandoff {
        var connected by mutableStateOf(connected)
        val sent = mutableListOf<String>()
        val slideIds = mutableListOf<String?>()
        override val isAgentConnected: Boolean get() = connected
        override suspend fun send(errorReport: String, slideId: String?): DeckErrorHandoffResult {
            sent += errorReport
            slideIds += slideId
            return if (connected) DeckErrorHandoffResult.SentToAgent else DeckErrorHandoffResult.Copied
        }
    }

    /** Saves the Details popup when CIACOLA_SYNC_SCREENSHOTS_DIR is set, for manual review. */
    private fun ComposeUiTest.maybeSaveScreenshot(name: String) {
        val dir = System.getenv("CIACOLA_SYNC_SCREENSHOTS_DIR")?.takeIf { it.isNotBlank() } ?: return
        val image = onNodeWithTag(InvalidJsonBannerTestTags.DETAILS_POPUP).captureToImage().toAwtImage()
        File(dir).mkdirs()
        ImageIO.write(image, "png", File(dir, "$name.png"))
    }

    // ---- Error mapping ----

    @Test
    fun mapsKindMismatchToPlainLanguage() {
        assertEquals("builds should be a list, but it is a single object.", plainDeckErrorMessage(buildsIssue))
        val treeStyle = buildsIssue.copy(
            message = "Expected class kotlinx.serialization.json.JsonObject, but had class " +
                "kotlinx.serialization.json.JsonArray as the serialized body of Frame at element: \$.slides[0].nodes[0].frame",
        )
        assertEquals("frame should be a single object, but it is a list.", plainDeckErrorMessage(treeStyle))
    }

    @Test
    fun mapsCommonParserMessagesToPlainLanguage() {
        fun msg(code: String, message: String, address: String = "s1/s1:title") =
            plainDeckErrorMessage(DocumentIssue(IssueSeverity.LoadError, code, address, message))

        assertEquals(
            "The required field id is missing.",
            msg("SCHEMA_DECODE_ERROR", "Field 'id' is required for type with serial name 'NodeSpec', but it was missing at path: \$.slides[0].nodes[0]"),
        )
        assertEquals(
            "heigth is not a field that Ciacola knows.",
            msg("UNKNOWN_KEY", "Unknown key 'heigth' in frame at s1/s1:title/frame."),
        )
        assertEquals(
            "size should be a number, but it is text.",
            msg("SCHEMA_DECODE_ERROR", "Unexpected JSON token at offset 9: Expected numeric literal at path: \$.slides[0].nodes[0].text.size, but had '\"big\"'"),
        )
        assertEquals(
            "“wobble” is not an allowed value for kind.",
            msg("SCHEMA_DECODE_ERROR", "BuildKind does not contain element with name 'wobble' at path: \$.slides[0].nodes[0].builds[0].kind"),
        )
        assertEquals("The same field appears twice in one object.", msg("DUPLICATE_JSON_KEY", "Duplicate key 'id'."))
        assertEquals(
            "The JSON syntax is broken, for example a missing comma, bracket, or quote.",
            plainDeckErrorMessage(syntaxIssue),
        )
    }

    @Test
    fun mapsTheRealDecoderMessageForAnObjectWhereAListBelongs() {
        val valid = CanonicalJson.print(document)
        // A node whose `builds` is an object instead of a list, as an editor might write by mistake.
        val broken = valid.replaceFirst("\"id\": \"s68:chip-font\"", "\"id\": \"s68:chip-font\", \"builds\": {}")
        assertTrue(broken != valid, "Fixture did not inject the broken builds field")
        val result = dev.sebastiano.ciacola.document.DeckDocumentCodec.decode(broken)
        val failure = assertIs<dev.sebastiano.ciacola.document.DeckDecodeResult.Failure>(result)
        val issue = failure.errors.first()
        assertEquals("builds should be a list, but it is a single object.", plainDeckErrorMessage(issue), issue.message)
        assertEquals("Slide 2 · “Chip font” · builds", plainDeckErrorLocation(issue, document))
    }

    @Test
    fun locationUsesSlideNumberAndElementNameNotInternalIds() {
        val location = plainDeckErrorLocation(buildsIssue, document)
        assertEquals("Slide 2 · “Chip font” · builds", location)
        assertFalse("s68" in location)
        assertEquals("Line 42, column 17", plainDeckErrorLocation(syntaxIssue, document))
        assertEquals("Unknown location", plainDeckErrorLocation(null, document))
    }

    @Test
    fun locationNumbersSlidesAsTheTimelineDoesWithoutSkippedSlides() {
        val (intro, fonts) = document.slides
        val hiddenFirst = document.copy(slides = listOf(SlideSpec(id = "s0", title = "Backup", skipped = true), intro, fonts))
        assertEquals("Slide 2 · “Chip font” · builds", plainDeckErrorLocation(buildsIssue, hiddenFirst))
        assertEquals("Slide 2", plainDeckErrorLocation(buildsIssue.copy(address = "slide[2]"), hiddenFirst))
        assertEquals("Skipped slide “Backup”", plainDeckErrorLocation(buildsIssue.copy(address = "s0"), hiddenFirst))
    }

    @Test
    fun slideIdComesFromTheErrorAddressWhenTheSlideIsKnown() {
        assertEquals("s68", deckErrorSlideId(buildsIssue, document))
        assertEquals("s68", deckErrorSlideId(buildsIssue.copy(address = "slide[1]/node[0]"), document))
        assertEquals(null, deckErrorSlideId(syntaxIssue, document))
        assertEquals(null, deckErrorSlideId(buildsIssue.copy(address = "new-slide/x"), document))
        assertEquals(null, deckErrorSlideId(null, document))
    }

    @Test
    fun agentReportKeepsPlainAndRawErrors() {
        val report = formatInvalidJsonAgentReport(filePath, listOf(buildsIssue, syntaxIssue), document)
        assertTrue(filePath in report)
        assertTrue("these 2 errors" in report)
        assertTrue("Slide 2 · “Chip font” · builds: builds should be a list, but it is a single object." in report, report)
        assertTrue("address s68/s68:chip-font/builds" in report, report)
        assertTrue("Expected JsonArray, but had JsonObject" in report, report)
        assertTrue("line 42, column 17" in report, report)
        assertTrue("reloads it automatically" in report)
    }

    // ---- Banner ----

    @Test
    fun bannerIsOneCompactStockLineWithReloadAndDetailsLinks() = runComposeUiTest {
        var reloads = 0
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(1280.dp)) {
                    DocumentInvalidJsonBanner(
                        filePath = filePath,
                        errors = listOf(buildsIssue),
                        document = document,
                        isBusy = false,
                        onReload = { reloads++ },
                        onOverwrite = {},
                        onOpenRecovery = {},
                        handoff = FakeHandoff(connected = false),
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithText(INVALID_JSON_BANNER_TEXT, useUnmergedTree = true).assertExists()
        onNodeWithText(InvalidJsonBannerLabels.RELOAD, useUnmergedTree = true).assertExists()
        onNodeWithText(InvalidJsonBannerLabels.DETAILS, useUnmergedTree = true).assertExists()
        // No raw parser output, JSON input, or file path in the banner, and none of the old buttons.
        onNodeWithText("Expected JsonArray", substring = true, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText(filePath, substring = true, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Copy Error for Agent", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Retry", useUnmergedTree = true).assertDoesNotExist()
        // One line: the stock banner is far shorter than the old multi-row card (about 170 px).
        val height = onNodeWithTag(InvalidJsonBannerTestTags.BANNER).getBoundsInRoot().let { it.bottom - it.top }
        assertTrue(height < 48.dp, "Banner should be one compact line, was $height tall")

        onNodeWithText(InvalidJsonBannerLabels.RELOAD).performClick()
        waitForIdle()
        assertEquals(1, reloads)
    }

    @Test
    fun detailsShowsPlainLocationProblemRawMessageAndCopyButton() = runComposeUiTest {
        val handoff = FakeHandoff(connected = false)
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.width(1280.dp)) {
                    DocumentInvalidJsonBanner(
                        filePath = filePath,
                        errors = listOf(buildsIssue, syntaxIssue),
                        document = document,
                        isBusy = false,
                        onReload = {},
                        onOverwrite = {},
                        onOpenRecovery = {},
                        handoff = handoff,
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag(InvalidJsonBannerTestTags.DETAILS_POPUP).assertDoesNotExist()
        onNodeWithText(InvalidJsonBannerLabels.DETAILS).performClick()
        waitForIdle()

        onNodeWithTag(InvalidJsonBannerTestTags.DETAILS_POPUP).assertExists()
        onNodeWithTag(InvalidJsonBannerTestTags.LOCATION, useUnmergedTree = true)
            .assertTextEquals("Slide 2 · “Chip font” · builds")
        onNodeWithTag(InvalidJsonBannerTestTags.MESSAGE, useUnmergedTree = true)
            .assertTextEquals("builds should be a list, but it is a single object.")
        onNodeWithTag(InvalidJsonBannerTestTags.RAW_MESSAGE, useUnmergedTree = true)
            .assertTextContains("Expected JsonArray, but had JsonObject", substring = true)
        onNodeWithTag(InvalidJsonBannerTestTags.FILE_PATH, useUnmergedTree = true).assertTextEquals(filePath)
        onNodeWithTag(InvalidJsonBannerTestTags.BTN_SEND_TO_AGENT).assertDoesNotExist()

        onNodeWithTag(InvalidJsonBannerTestTags.BTN_COPY_FOR_AGENT).performClick()
        waitForIdle()
        assertEquals(listOf(formatInvalidJsonAgentReport(filePath, listOf(buildsIssue, syntaxIssue), document)), handoff.sent)
        onNodeWithTag(InvalidJsonBannerTestTags.HANDOFF_DONE, useUnmergedTree = true).assertTextEquals("Copied")
    }

    @Test
    fun detailsSendsToTheAgentWhenOneIsConnected() = runComposeUiTest {
        val handoff = FakeHandoff(connected = true)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(1280.dp)) {
                    DocumentInvalidJsonBanner(
                        filePath = filePath,
                        errors = listOf(buildsIssue),
                        document = document,
                        isBusy = false,
                        onReload = {},
                        onOverwrite = {},
                        onOpenRecovery = {},
                        handoff = handoff,
                        initiallyShowDetails = true,
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag(InvalidJsonBannerTestTags.BTN_COPY_FOR_AGENT).assertDoesNotExist()
        onNodeWithText(InvalidJsonBannerLabels.SEND_TO_AGENT, useUnmergedTree = true).assertExists()
        onNodeWithTag(InvalidJsonBannerTestTags.BTN_SEND_TO_AGENT).performClick()
        waitForIdle()
        assertEquals(1, handoff.sent.size)
        // The request points at the slide the error is on.
        assertEquals(listOf<String?>("s68"), handoff.slideIds)
        onNodeWithTag(InvalidJsonBannerTestTags.HANDOFF_DONE, useUnmergedTree = true).assertTextEquals("Sent")

        // Disconnecting the agent falls back to the copy button.
        runOnIdle { handoff.connected = false }
        waitForIdle()
        onNodeWithTag(InvalidJsonBannerTestTags.BTN_SEND_TO_AGENT).assertDoesNotExist()
        onNodeWithTag(InvalidJsonBannerTestTags.BTN_COPY_FOR_AGENT).assertExists()
    }

    @Test
    fun overwriteAsksForConfirmationFirst() = runComposeUiTest {
        var overwrites = 0
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(1280.dp)) {
                    DocumentInvalidJsonBanner(
                        filePath = filePath,
                        errors = listOf(buildsIssue),
                        document = document,
                        isBusy = false,
                        onReload = {},
                        onOverwrite = { overwrites++ },
                        onOpenRecovery = {},
                        handoff = FakeHandoff(connected = false),
                        initiallyShowDetails = true,
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag(SyncUiTestTags.BTN_OPEN_RECOVERY).assertExists()
        onNodeWithTag(InvalidJsonBannerTestTags.OVERWRITE_CONFIRMATION).assertDoesNotExist()

        maybeSaveScreenshot("invalid-json-details-dark")

        onNodeWithTag(SyncUiTestTags.BTN_OVERWRITE_INVALID).performClick()
        waitForIdle()
        assertEquals(0, overwrites, "Overwrite must not run before confirmation")
        onNodeWithTag(InvalidJsonBannerTestTags.OVERWRITE_CONFIRMATION).assertExists()
        onNodeWithText(InvalidJsonBannerLabels.OVERWRITE_QUESTION, useUnmergedTree = true).assertExists()
        maybeSaveScreenshot("invalid-json-details-overwrite-confirm-dark")

        onNodeWithTag(InvalidJsonBannerTestTags.BTN_OVERWRITE_CANCEL).performClick()
        waitForIdle()
        assertEquals(0, overwrites)
        onNodeWithTag(InvalidJsonBannerTestTags.OVERWRITE_CONFIRMATION).assertDoesNotExist()

        onNodeWithTag(SyncUiTestTags.BTN_OVERWRITE_INVALID).performClick()
        waitForIdle()
        onNodeWithTag(InvalidJsonBannerTestTags.BTN_OVERWRITE_CONFIRM).performClick()
        waitForIdle()
        assertEquals(1, overwrites)
    }

    // ---- Wired to the real file sync ----

    private fun writeDeck(path: Path, doc: DeckDocument) {
        Files.createDirectories(path.parent)
        Files.writeString(path, CanonicalJson.print(doc), StandardCharsets.UTF_8)
    }

    @Test
    fun reloadReReadsTheFileFromDisk() = runComposeUiTest {
        val tempDir = Files.createTempDirectory("ciacola-invalid-reload-")
        val deckFile = tempDir.resolve("talk.deck.json")
        writeDeck(deckFile, document)
        val store = DeckDocumentStore()
        val sync = DeckFileSync(deckFile, tempDir.resolve("recovery"), store)
        runBlocking {
            sync.open()
            Files.writeString(deckFile, "{ bad json", StandardCharsets.UTF_8)
            sync.pollExternalChangesNow()
        }
        assertIs<SyncState.ExternalInvalid>(store.sync)
        // The banner actions run in the controller's scope; this test has no Swing main dispatcher.
        val controller = DocumentSyncController(store, sync, ownerContext = Dispatchers.Default)
        try {
            setKeymapContent {
                CiacolaJewelTheme(isDark = true) {
                    DocumentSyncStatusBanner(controller = controller, handoff = FakeHandoff(connected = false))
                }
            }
            waitForIdle()
            onNodeWithText(INVALID_JSON_BANNER_TEXT, useUnmergedTree = true).assertExists()

            // The author fixes the file; Reload picks it up without waiting for the watcher.
            writeDeck(deckFile, document.copy(title = "Fixed on disk"))
            onNodeWithText(InvalidJsonBannerLabels.RELOAD).performClick()
            waitUntil(timeoutMillis = 10_000) { store.sync == SyncState.Saved }
            assertEquals("Fixed on disk", store.document.title)
            // The state changes on another thread, so the UI can be idle just before it hears of the change.
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(INVALID_JSON_BANNER_TEXT, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        } finally {
            sync.close()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun reloadedFromDiskShowsNoBannerAndUndoRestoresStudioVersion() = runComposeUiTest {
        val tempDir = Files.createTempDirectory("ciacola-reload-notice-")
        val deckFile = tempDir.resolve("talk.deck.json")
        writeDeck(deckFile, document)
        val store = DeckDocumentStore()
        val sync = DeckFileSync(deckFile, tempDir.resolve("recovery"), store)
        runBlocking {
            sync.open()
            store.edit("Rename") { it.copy(title = "Studio Title") }
            sync.flushNow()
            writeDeck(deckFile, document.copy(title = "External Title"))
            sync.pollExternalChangesNow()
        }
        val controller = DocumentSyncController(store, sync)
        try {
            setKeymapContent {
                CiacolaJewelTheme(isDark = false) {
                    DocumentSyncStatusBanner(controller = controller)
                }
            }
            waitForIdle()
            assertEquals("External Title", store.document.title)
            assertEquals(1L, controller.externalReloadCount)
            // A routine reload is not a banner: nothing above the stage, and no Keep Studio Version.
            onNodeWithTag(SyncUiTestTags.STICKY_BANNER).assertDoesNotExist()
            onNodeWithTag(SyncUiTestTags.STATUS_NOTICE_BANNER).assertDoesNotExist()
            onNodeWithText(SyncBannerLabels.KEEP_STUDIO_VERSION, useUnmergedTree = true).assertDoesNotExist()

            // The reload is the latest undo step, so Undo puts Studio's version back and saves it.
            runOnIdle { store.undo() }
            assertEquals("Studio Title", store.document.title)
            assertEquals(SyncState.Saved, runBlocking { sync.flushNow() })
            assertEquals(CanonicalJson.print(store.document), Files.readString(deckFile))
            waitForIdle()
            onNodeWithTag(SyncUiTestTags.STICKY_BANNER).assertDoesNotExist()
        } finally {
            sync.close()
            tempDir.toFile().deleteRecursively()
        }
    }
}

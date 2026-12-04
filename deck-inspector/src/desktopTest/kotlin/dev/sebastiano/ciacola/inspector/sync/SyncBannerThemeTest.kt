package dev.sebastiano.ciacola.inspector.sync

import dev.sebastiano.ciacola.inspector.element.setKeymapContent

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.ConflictInfo
import dev.sebastiano.ciacola.document.ConflictKind
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.SyncStep
import dev.sebastiano.ciacola.document.WriteFailure
import dev.sebastiano.ciacola.theme.contrastRatio
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

@OptIn(ExperimentalTestApi::class)
class SyncBannerThemeTest {

    private val captureRootTag = "sync-theme-capture-root"

    private val screenshotDir: Path? =
        (System.getenv("CIACOLA_SYNC_SCREENSHOTS_DIR") ?: System.getProperty("ciacola.sync.screenshots.dir"))
            ?.takeIf { it.isNotBlank() }
            ?.let(Path::of)

    private fun sampleDeck(title: String = "Sync Theme Test Deck"): DeckDocument = DeckDocument(
        id = "sync-theme-deck",
        title = title,
        slides = listOf(SlideSpec(id = "slide-1", title = "Title")),
    )

    private fun writeDeck(path: Path, doc: DeckDocument) {
        Files.createDirectories(path.parent)
        Files.writeString(path, CanonicalJson.print(doc), StandardCharsets.UTF_8)
    }

    private val sampleIssues = listOf(
        DocumentIssue(
            code = "JSON_SYNTAX",
            severity = IssueSeverity.LoadError,
            address = "slides[0].nodes[1]",
            message = "Expected ',' or '}' after property value",
            line = 18,
            column = 9,
        ),
        DocumentIssue(
            code = "UNKNOWN_KEY",
            severity = IssueSeverity.LoadError,
            address = "slides[1].frame",
            message = "Unknown key 'heigth'",
        ),
    )

    private fun maybeSaveScreenshot(name: String, bitmap: ImageBitmap) {
        val dir = screenshotDir ?: return
        Files.createDirectories(dir)
        ImageIO.write(bitmap.toAwtImage(), "png", File(dir.toFile(), "$name.png"))
    }

    private fun luminance(c: Color): Float =
        0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue

    private fun meanRegionLuminance(
        bitmap: ImageBitmap,
        xStartFraction: Float = 0f,
        xEndFraction: Float = 1f,
        yStartFraction: Float = 0f,
        yEndFraction: Float = 1f,
    ): Float {
        val pm = bitmap.toPixelMap()
        val x0 = (pm.width * xStartFraction).toInt().coerceIn(0, pm.width - 1)
        val x1 = (pm.width * xEndFraction).toInt().coerceIn(x0 + 1, pm.width)
        val y0 = (pm.height * yStartFraction).toInt().coerceIn(0, pm.height - 1)
        val y1 = (pm.height * yEndFraction).toInt().coerceIn(y0 + 1, pm.height)
        var total = 0.0
        var count = 0
        for (y in y0 until y1 step 2) {
            for (x in x0 until x1 step 2) {
                total += luminance(pm[x, y])
                count++
            }
        }
        return if (count == 0) 0f else (total / count).toFloat()
    }

    private fun meanChannelDeltaRedMinusGreen(bitmap: ImageBitmap): Float {
        val pm = bitmap.toPixelMap()
        var total = 0.0
        var count = 0
        for (y in 0 until pm.height step 2) {
            for (x in 0 until pm.width step 2) {
                val c = pm[x, y]
                total += (c.red - c.green)
                count++
            }
        }
        return if (count == 0) 0f else (total / count).toFloat()
    }

    private fun assertThemeLuminance(label: String, isDark: Boolean, lum: Float) {
        if (isDark) {
            assertTrue(lum < 0.30f, "$label expected dark surface luminance < 0.30 in StageDark, got $lum")
        } else {
            assertTrue(lum > 0.70f, "$label expected light surface luminance > 0.70 in KeynoteLight, got $lum")
        }
    }

    @Test
    fun paletteContrastClearsWcagAaInStageDarkAndKeynoteLight() {
        for ((isDark, label) in listOf(true to "StageDark", false to "KeynoteLight")) {
            runDesktopComposeUiTest(width = 400, height = 200) {
                var captured: SyncBannerPalette? = null
                setKeymapContent {
                    CiacolaJewelTheme(isDark = isDark) {
                        captured = rememberSyncBannerPalette()
                    }
                }
                waitForIdle()
                val palette = requireNotNull(captured)
                for ((idx, surface) in palette.textBearingSurfaces().withIndex()) {
                    val normalContrast = contrastRatio(palette.textNormal, surface)
                    val secondaryContrast = contrastRatio(palette.textSecondary, surface)
                    val infoAccentContrast = contrastRatio(palette.textInfoAccent, surface)
                    assertTrue(
                        normalContrast >= 4.5f,
                        "$label surface[$idx] textNormal contrast $normalContrast < 4.5",
                    )
                    assertTrue(
                        secondaryContrast >= 4.5f,
                        "$label surface[$idx] textSecondary contrast $secondaryContrast < 4.5",
                    )
                    assertTrue(
                        infoAccentContrast >= 4.5f,
                        "$label surface[$idx] textInfoAccent contrast $infoAccentContrast < 4.5",
                    )
                }
            }
        }
    }

    @Test
    fun allSyncBannerStatesRenderInStageDarkAndKeynoteLightAtDefaultAndNarrowWidths() {
        val widths = listOf(1200, 720)
        val themes = listOf(true to "dark", false to "light")

        for ((isDark, themeLabel) in themes) {
            for (widthDp in widths) {
                runDesktopComposeUiTest(width = widthDp, height = 420) {
                    val tempDir = Files.createTempDirectory("ciacola-sync-banners-")
                    val deckFile = tempDir.resolve("deck.deck.json")
                    val recoveryDir = tempDir.resolve("recovery")
                    writeDeck(deckFile, sampleDeck())

                    val store = DeckDocumentStore(
                        initialDocument = sampleDeck(),
                        initialLoad = DeckLoadState.Loaded,
                        initialSync = SyncState.Saved,
                    )
                    val sync = DeckFileSync(deckFile, recoveryDir, store)

                    val displayDeckPath = "/decks/talk/talk.deck.json"
                    var currentSync by mutableStateOf<SyncState>(
                        SyncState.Conflict(
                            ConflictInfo(
                                kind = ConflictKind.Unwritten,
                                targetPath = displayDeckPath,
                                theirsPath = displayDeckPath,
                                theirsHash = "abc",
                                reason = "Disk timestamp advanced while Studio held unsaved changes.",
                            ),
                        ),
                    )
                    var currentStatus by mutableStateOf<SyncStatusNotice?>(null)

                    try {
                        setKeymapContent {
                            CiacolaJewelTheme(isDark = isDark) {
                                val previewStore = DeckDocumentStore(
                                    initialDocument = sampleDeck(),
                                    initialLoad = DeckLoadState.Loaded,
                                    initialSync = currentSync,
                                )
                                val previewController = DocumentSyncController(previewStore, sync).apply {
                                    currentStatus?.let { setStatusNotice(it.message, it.severity) }
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(JewelTheme.globalColors.panelBackground)
                                        .padding(12.dp)
                                        .testTag(captureRootTag),
                                ) {
                                    DocumentSyncStatusBanner(
                                        controller = previewController,
                                        targetFilePath = displayDeckPath,
                                    )
                                }
                            }
                        }

                        // 1. Conflict (Unwritten)
                        waitForIdle()
                        onNodeWithTag(SyncUiTestTags.STICKY_BANNER).assertExists()
                        onNodeWithText(SyncBannerLabels.CONFLICT_UNWRITTEN_TEXT, useUnmergedTree = true).assertExists()
                        onNodeWithText(SyncBannerLabels.KEEP_STUDIO_VERSION, useUnmergedTree = true).assertExists()
                        onNodeWithText(SyncBannerLabels.RELOAD_FROM_DISK, useUnmergedTree = true).assertExists()
                        onNodeWithText(SyncBannerLabels.OPEN_RECOVERY, useUnmergedTree = true).assertExists()
                        val conflictUnwrittenImg = onNodeWithTag(captureRootTag).captureToImage()
                        maybeSaveScreenshot("banner-conflict-unwritten-$themeLabel-${widthDp}dp", conflictUnwrittenImg)
                        assertThemeLuminance(
                            "Conflict(Unwritten) $themeLabel ${widthDp}dp",
                            isDark,
                            meanRegionLuminance(conflictUnwrittenImg),
                        )

                        // 1b. Sticky banner WITH inline error statusMessage (matching button copy + icon)
                        currentStatus = SyncStatusNotice(
                            "Keep Studio Version failed: disk write refused",
                            SyncStatusSeverity.Error,
                        )
                        waitForIdle()
                        onNodeWithText("Keep Studio Version failed: disk write refused", useUnmergedTree = true)
                            .assertExists()
                        val conflictWithStatusImg = onNodeWithTag(captureRootTag).captureToImage()
                        if (widthDp == 1200) {
                            maybeSaveScreenshot("banner-conflict-with-error-status-$themeLabel-${widthDp}dp", conflictWithStatusImg)
                        }
                        assertThemeLuminance(
                            "Conflict+Status $themeLabel ${widthDp}dp",
                            isDark,
                            meanRegionLuminance(conflictWithStatusImg),
                        )
                        currentStatus = null

                        // 2. Conflict (Overwrote)
                        currentSync = SyncState.Conflict(
                            ConflictInfo(
                                kind = ConflictKind.Overwrote,
                                targetPath = displayDeckPath,
                                theirsPath = "/decks/talk/.sync/quarantine/external.deck.json",
                                theirsHash = "def",
                                reason = "An external change was moved to recovery while saving.",
                            ),
                        )
                        waitForIdle()
                        onNodeWithTag(SyncUiTestTags.STICKY_BANNER).assertExists()
                        onNodeWithText(SyncBannerLabels.LOAD_EXTERNAL_VERSION, useUnmergedTree = true).assertExists()
                        onNodeWithText(SyncBannerLabels.CONFLICT_OVERWROTE_TEXT, useUnmergedTree = true).assertExists()
                        onNodeWithText("displaced", substring = true, ignoreCase = true, useUnmergedTree = true)
                            .assertDoesNotExist()
                        onNodeWithText("flush", substring = true, ignoreCase = true, useUnmergedTree = true)
                            .assertDoesNotExist()
                        val conflictOverwroteImg = onNodeWithTag(captureRootTag).captureToImage()
                        maybeSaveScreenshot("banner-conflict-overwrote-$themeLabel-${widthDp}dp", conflictOverwroteImg)
                        assertThemeLuminance(
                            "Conflict(Overwrote) $themeLabel ${widthDp}dp",
                            isDark,
                            meanRegionLuminance(conflictOverwroteImg),
                        )

                        // 3. WriteFailed (BeforeExchange)
                        currentSync = SyncState.WriteFailed(
                            WriteFailure.BeforeExchange(message = "Permission denied writing temporary staging file."),
                        )
                        waitForIdle()
                        onNodeWithTag(SyncUiTestTags.STICKY_BANNER).assertExists()
                        onNodeWithText(SyncBannerLabels.RETRY, useUnmergedTree = true).assertExists()
                        val writeFailedBeforeImg = onNodeWithTag(captureRootTag).captureToImage()
                        maybeSaveScreenshot("banner-write-failed-before-$themeLabel-${widthDp}dp", writeFailedBeforeImg)
                        assertThemeLuminance(
                            "WriteFailed(BeforeExchange) $themeLabel ${widthDp}dp",
                            isDark,
                            meanRegionLuminance(writeFailedBeforeImg),
                        )

                        // 4. WriteFailed (AfterExchange)
                        currentSync = SyncState.WriteFailed(
                            WriteFailure.AfterExchange(
                                displacedAt = "/decks/talk/.sync/quarantine/prev.deck.json",
                                message = "Could not delete staging lock file.",
                            ),
                        )
                        waitForIdle()
                        onNodeWithTag(SyncUiTestTags.STICKY_BANNER).assertExists()
                        onNodeWithText(SyncBannerLabels.RETRY, useUnmergedTree = true).assertExists()
                        onNodeWithText("displaced", substring = true, ignoreCase = true, useUnmergedTree = true)
                            .assertDoesNotExist()
                        val writeFailedAfterImg = onNodeWithTag(captureRootTag).captureToImage()
                        maybeSaveScreenshot("banner-write-failed-after-$themeLabel-${widthDp}dp", writeFailedAfterImg)
                        assertThemeLuminance(
                            "WriteFailed(AfterExchange) $themeLabel ${widthDp}dp",
                            isDark,
                            meanRegionLuminance(writeFailedAfterImg),
                        )

                        // 5. ReadOnly
                        currentSync = SyncState.ReadOnly(
                            reason = "File is read-only on disk; edits cannot be saved back.",
                        )
                        waitForIdle()
                        onNodeWithTag(SyncUiTestTags.STICKY_BANNER).assertExists()
                        onNodeWithText(SyncBannerLabels.READ_ONLY_TEXT, useUnmergedTree = true).assertExists()
                        onNodeWithText(SyncBannerLabels.OPEN_RECOVERY, useUnmergedTree = true).assertExists()
                        val readOnlyImg = onNodeWithTag(captureRootTag).captureToImage()
                        maybeSaveScreenshot("banner-read-only-$themeLabel-${widthDp}dp", readOnlyImg)
                        assertThemeLuminance(
                            "ReadOnly $themeLabel ${widthDp}dp",
                            isDark,
                            meanRegionLuminance(readOnlyImg),
                        )

                        // 6. ExternalInvalid (unified branch + optional statusMessage)
                        currentStatus = SyncStatusNotice("Retry failed: file still malformed", SyncStatusSeverity.Error)
                        currentSync = SyncState.ExternalInvalid(
                            errors = sampleIssues,
                            targetPath = displayDeckPath,
                        )
                        waitForIdle()
                        onNodeWithTag(SyncUiTestTags.STICKY_BANNER).assertExists()
                        onNodeWithTag(InvalidJsonBannerTestTags.BANNER).assertExists()
                        onNodeWithText(INVALID_JSON_BANNER_TEXT, useUnmergedTree = true).assertExists()
                        onNodeWithText(InvalidJsonBannerLabels.RELOAD, useUnmergedTree = true).assertExists()
                        onNodeWithText(InvalidJsonBannerLabels.DETAILS, useUnmergedTree = true).assertExists()
                        // Raw parser output and file paths stay out of the banner.
                        onNodeWithText(displayDeckPath, substring = true, useUnmergedTree = true).assertDoesNotExist()
                        onNodeWithText("Expected ',' or '}'", substring = true, useUnmergedTree = true).assertDoesNotExist()
                        onNodeWithText("Retry failed: file still malformed", useUnmergedTree = true).assertExists()
                        val externalInvalidImg = onNodeWithTag(captureRootTag).captureToImage()
                        maybeSaveScreenshot("banner-external-invalid-$themeLabel-${widthDp}dp", externalInvalidImg)
                        assertThemeLuminance(
                            "ExternalInvalid $themeLabel ${widthDp}dp",
                            isDark,
                            meanRegionLuminance(externalInvalidImg),
                        )
                    } finally {
                        sync.close()
                        tempDir.toFile().deleteRecursively()
                    }
                }
            }
        }
    }

    @Test
    fun externalReloadNoticeAndStatusSeverityBannersRenderInStageDarkAndKeynoteLight() {
        val widths = listOf(1200, 720)
        val themes = listOf(true to "dark", false to "light")

        for ((isDark, themeLabel) in themes) {
            for (widthDp in widths) {
                runDesktopComposeUiTest(width = widthDp, height = 360) {
                    val tempDir = Files.createTempDirectory("ciacola-reload-status-")
                    val deckFile = tempDir.resolve("reload.deck.json")
                    val recoveryDir = tempDir.resolve("recovery")
                    writeDeck(deckFile, sampleDeck("Initial"))

                    val store = DeckDocumentStore()
                    val sync = DeckFileSync(deckFile, recoveryDir, store)
                    runBlocking {
                        sync.open()
                        store.edit("Studio Edit") { it.copy(title = "Studio Local") }
                        sync.flushNow()
                        writeDeck(deckFile, sampleDeck("External Edit"))
                        sync.pollExternalChangesNow()
                    }
                    val controller = DocumentSyncController(store, sync)

                    try {
                        setKeymapContent {
                            CiacolaJewelTheme(isDark = isDark) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(JewelTheme.globalColors.panelBackground)
                                        .padding(12.dp)
                                        .testTag(captureRootTag),
                                ) {
                                    DocumentSyncStatusBanner(controller = controller)
                                }
                            }
                        }

                        // 1. External reload notice (with error statusMessage visible inside it!)
                        waitForIdle()
                        onNodeWithTag(SyncUiTestTags.EXTERNAL_RELOAD_BANNER).assertExists()
                        onNodeWithText(SyncBannerLabels.EXTERNAL_RELOAD_TEXT, useUnmergedTree = true).assertExists()
                        onNodeWithText(SyncBannerLabels.KEEP_STUDIO_VERSION, useUnmergedTree = true).assertExists()
                        onNodeWithContentDescription(SyncBannerLabels.DISMISS_RELOAD_NOTICE).assertExists()
                        val reloadImg = onNodeWithTag(captureRootTag).captureToImage()
                        maybeSaveScreenshot("banner-external-reload-$themeLabel-${widthDp}dp", reloadImg)
                        assertThemeLuminance("ExternalReload $themeLabel ${widthDp}dp", isDark, meanRegionLuminance(reloadImg))

                        runOnIdle {
                            controller.setStatusNotice(
                                "Keep Studio Version failed: disk is read-only",
                                SyncStatusSeverity.Error,
                            )
                        }
                        waitForIdle()
                        onNodeWithText("Keep Studio Version failed: disk is read-only", useUnmergedTree = true).assertExists()
                        val reloadErrImg = onNodeWithTag(captureRootTag).captureToImage()
                        maybeSaveScreenshot("banner-external-reload-error-$themeLabel-${widthDp}dp", reloadErrImg)

                        // 2. Dismiss reload notice -> error statusMessage renders in InlineErrorBanner (NOT InlineSuccessBanner)
                        onNodeWithContentDescription(SyncBannerLabels.DISMISS_RELOAD_NOTICE).performClick()
                        waitForIdle()
                        onNodeWithTag(SyncUiTestTags.EXTERNAL_RELOAD_BANNER).assertDoesNotExist()
                        onNodeWithTag(SyncUiTestTags.STATUS_NOTICE_BANNER).assertExists()
                        onNodeWithText("Keep Studio Version failed: disk is read-only", useUnmergedTree = true).assertExists()
                        val standaloneErrorImg = onNodeWithTag(captureRootTag).captureToImage()
                        maybeSaveScreenshot("banner-status-error-$themeLabel-${widthDp}dp", standaloneErrorImg)
                        assertThemeLuminance("StatusError $themeLabel ${widthDp}dp", isDark, meanRegionLuminance(standaloneErrorImg))

                        // 3. Success statusMessage renders in InlineSuccessBanner
                        runOnIdle {
                            controller.setStatusNotice(
                                "Loaded external version. Previous Studio copy saved to backup.deck.json.",
                                SyncStatusSeverity.Success,
                            )
                        }
                        waitForIdle()
                        onNodeWithTag(SyncUiTestTags.STATUS_NOTICE_BANNER).assertExists()
                        val standaloneSuccessImg = onNodeWithTag(captureRootTag).captureToImage()
                        maybeSaveScreenshot("banner-status-success-$themeLabel-${widthDp}dp", standaloneSuccessImg)
                        assertThemeLuminance("StatusSuccess $themeLabel ${widthDp}dp", isDark, meanRegionLuminance(standaloneSuccessImg))

                        // Verify error banner has noticeably warmer/redder tint than success banner (not both green!)
                        val errRedDelta = meanChannelDeltaRedMinusGreen(standaloneErrorImg)
                        val okRedDelta = meanChannelDeltaRedMinusGreen(standaloneSuccessImg)
                        assertTrue(
                            errRedDelta > okRedDelta + 0.02f,
                            "Expected error banner (r-g=$errRedDelta) to be visually redder than success banner (r-g=$okRedDelta)",
                        )

                        // 4. Info statusMessage renders in InlineInformationBanner
                        runOnIdle {
                            controller.setStatusNotice("Synced metadata with disk.", SyncStatusSeverity.Info)
                        }
                        waitForIdle()
                        onNodeWithTag(SyncUiTestTags.STATUS_NOTICE_BANNER).assertExists()
                        assertThemeLuminance(
                            "StatusInfo $themeLabel ${widthDp}dp",
                            isDark,
                            meanRegionLuminance(onNodeWithTag(captureRootTag).captureToImage()),
                        )
                    } finally {
                        sync.close()
                        tempDir.toFile().deleteRecursively()
                    }
                }
            }
        }
    }

    @Test
    fun controllerFailureCopyMatchesUiButtonLabels() = runBlocking {
        val tempDir = Files.createTempDirectory("ciacola-sync-copy-")
        val deckFile = tempDir.resolve("copy.deck.json")
        val recoveryDir = tempDir.resolve("recovery")
        writeDeck(deckFile, sampleDeck())

        val store = DeckDocumentStore()
        val sync = DeckFileSync(deckFile, recoveryDir, store)
        sync.open()
        val controller = DocumentSyncController(store, sync)

        try {
            // Unwritten conflict: Reload from Disk failed when recoveryDir is blocked by a file
            store.edit("Local") { it.copy(title = "Local") }
            writeDeck(deckFile, sampleDeck("External"))
            sync.flushNow()
            assertIs<SyncState.Conflict>(store.sync)

            // Replace recoveryDir with a regular file so takeTheirs refuses
            recoveryDir.toFile().deleteRecursively()
            Files.writeString(recoveryDir, "blocker", StandardCharsets.UTF_8)

            val unwrittenTakeRes = controller.takeTheirs()
            assertTrue(unwrittenTakeRes.isFailure)
            assertTrue(
                controller.statusMessage?.startsWith("Reload from Disk failed:") == true,
                "Expected 'Reload from Disk failed:', got ${controller.statusMessage}",
            )
            assertEquals(SyncStatusSeverity.Error, controller.statusNotice?.severity)

            // Clean up conflict using a fresh store/sync for ExternalInvalid overwrite failure test
            sync.close()
            recoveryDir.toFile().delete()
            writeDeck(deckFile, sampleDeck("Clean"))
            val store2 = DeckDocumentStore()
            val sync2 = DeckFileSync(deckFile, recoveryDir, store2)
            sync2.open()
            val controller2 = DocumentSyncController(store2, sync2)
            try {
                Files.writeString(deckFile, "{ bad json", StandardCharsets.UTF_8)
                sync2.pollExternalChangesNow()
                assertIs<SyncState.ExternalInvalid>(store2.sync)
                recoveryDir.toFile().deleteRecursively()
                Files.writeString(recoveryDir, "blocker", StandardCharsets.UTF_8)

                val overwriteRes = controller2.overwriteExternalInvalid()
                assertTrue(overwriteRes.isFailure)
                assertTrue(
                    controller2.statusMessage?.startsWith("Overwrite with Studio\u2019s Version failed:") == true,
                    "Expected 'Overwrite with Studio’s Version failed:', got ${controller2.statusMessage}",
                )
                assertEquals(SyncStatusSeverity.Error, controller2.statusNotice?.severity)
            } finally {
                sync2.close()
            }

            // Overwrote conflict: Load External Version failed when recoveryDir is blocked by a file
            recoveryDir.toFile().delete()
            writeDeck(deckFile, sampleDeck("Clean Overwrote"))
            val store3 = DeckDocumentStore()
            val injectRace = AtomicBoolean(false)
            val sync3 = DeckFileSync(
                deckFile,
                recoveryDir,
                store3,
                stepHook = { step ->
                    if (step == SyncStep.WriteAfterCheck && injectRace.compareAndSet(true, false)) {
                        writeDeck(deckFile, sampleDeck("Raced External"))
                    }
                },
            )
            sync3.open()
            val controller3 = DocumentSyncController(store3, sync3)
            try {
                store3.edit("Local race") { it.copy(title = "Local race") }
                injectRace.set(true)
                sync3.flushNow()
                val conflict3 = assertIs<SyncState.Conflict>(store3.sync)
                assertEquals(ConflictKind.Overwrote, conflict3.info.kind)
                recoveryDir.toFile().deleteRecursively()
                Files.writeString(recoveryDir, "blocker", StandardCharsets.UTF_8)

                val overwroteTakeRes = controller3.takeTheirs()
                assertTrue(overwroteTakeRes.isFailure)
                assertTrue(
                    controller3.statusMessage?.startsWith("Load External Version failed:") == true,
                    "Expected 'Load External Version failed:', got ${controller3.statusMessage}",
                )
                assertEquals(SyncStatusSeverity.Error, controller3.statusNotice?.severity)
            } finally {
                sync3.close()
            }
        } finally {
            sync.close()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun recoveryPickerPanelRendersAlignedOutlinedOpenWithoutScrollbarGutterWhenNotScrollable() {
        val widths = listOf(1200, 720)
        val themes = listOf(true to "dark", false to "light")

        for ((isDark, themeLabel) in themes) {
            for (widthDp in widths) {
                runDesktopComposeUiTest(width = widthDp, height = 640) {
                    val tempDir = Files.createTempDirectory("ciacola-recovery-picker-")
                    val deckFile = tempDir.resolve("talk.deck.json")
                    val recoveryDir = tempDir.resolve("app-recovery")
                    writeDeck(deckFile, sampleDeck())

                    val store = DeckDocumentStore()
                    val injectRace = AtomicBoolean(false)
                    val sync = DeckFileSync(
                        deckFile,
                        recoveryDir,
                        store,
                        stepHook = { step ->
                            if (step == SyncStep.WriteAfterCheck && injectRace.compareAndSet(true, false)) {
                                writeDeck(deckFile, sampleDeck("Displaced External"))
                            }
                        },
                    )
                    val controller = DocumentSyncController(store, sync)

                    val deterministicEntries = runBlocking {
                        sync.open()
                        store.edit("Studio edit") { it.copy(title = "Studio Title") }
                        injectRace.set(true)
                        sync.flushNow()
                        repeat(4) { idx ->
                            sync.saveRecoveryCopy(label = "snapshot-$idx")
                        }
                        controller.openRecoveryPicker()
                        // Pin short deterministic display paths so host java.io.tmpdir path lengths never
                        // trigger line wrapping and unintended scrolling at 720dp.
                        val quarantineBase = controller.recoveryEntries.first { it.quarantineEntry != null }
                        (3 downTo 0).map { idx ->
                            RecoveryCopyEntry(
                                id = "app-snap-$idx",
                                label = "snapshot-$idx.deck.json",
                                path = Path.of("/decks/talk/recovery/snapshot-$idx.deck.json"),
                                source = RecoverySource.AppDataRecovery,
                                modifiedMillis = 1_760_000_000_000L + idx * 1_000L,
                            )
                        } + quarantineBase.copy(
                            label = "Theirs (theirs.deck.json)",
                            path = Path.of("/decks/talk/.sync/quarantine/theirs.deck.json"),
                            modifiedMillis = 1_760_000_000_000L,
                        )
                    }

                    lateinit var pickerListState: LazyListState
                    try {
                        setKeymapContent {
                            CiacolaJewelTheme(isDark = isDark) {
                                pickerListState = rememberLazyListState()
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(JewelTheme.globalColors.panelBackground)
                                        .testTag(captureRootTag),
                                ) {
                                    DocumentRecoveryPickerPanel(
                                        controller = controller,
                                        listState = pickerListState,
                                        entries = deterministicEntries,
                                    )
                                }
                            }
                        }

                        waitForIdle()
                        assertFalse(
                            pickerListState.canScrollForward || pickerListState.canScrollBackward,
                            "Short deterministic recovery entries should fit without scrolling at ${widthDp}dp",
                        )
                        onNodeWithTag(SyncUiTestTags.RECOVERY_PICKER).assertExists()
                        onNodeWithText("Open recovery copy", useUnmergedTree = true).assertExists()
                        onNodeWithText("displaced", substring = true, ignoreCase = true, useUnmergedTree = true)
                            .assertDoesNotExist()
                        onAllNodesWithText("Quarantine", useUnmergedTree = true).assertCountEquals(1)
                        onAllNodesWithText("App-Data Recovery", useUnmergedTree = true).assertCountEquals(4)

                        // Verify Dismiss is to the left of Open on Quarantine rows and all Open buttons
                        // align cleanly along the trailing edge (matching Close when no scrollbar).
                        val openButtons = onAllNodesWithText("Open", useUnmergedTree = false)
                        openButtons.assertCountEquals(5)
                        val dismissBtn = onNodeWithText("Dismiss", useUnmergedTree = false)
                        dismissBtn.assertExists()
                        val firstOpenBounds = openButtons[0].getBoundsInRoot()
                        val lastOpenBounds = openButtons[4].getBoundsInRoot()
                        val dismissBounds = dismissBtn.getBoundsInRoot()
                        val closeBounds = onNodeWithTag(SyncUiTestTags.BTN_RECOVERY_CLOSE).getBoundsInRoot()
                        assertTrue(
                            abs(firstOpenBounds.right.value - lastOpenBounds.right.value) < 1.5f,
                            "All row Open buttons should align along trailing edge: $firstOpenBounds vs $lastOpenBounds",
                        )
                        assertTrue(
                            dismissBounds.right <= lastOpenBounds.left,
                            "Dismiss ($dismissBounds) should sit to the left of Open ($lastOpenBounds)",
                        )
                        // When not scrollable, LazyColumn has 0dp extra end gutter, so row border aligns flush with Close
                        // (row has 10.dp horizontal padding inside row border -> closeBounds.right - firstOpenBounds.right ~= 10.dp).
                        assertTrue(
                            abs((closeBounds.right - firstOpenBounds.right).value - 10f) < 3f,
                            "Row trailing edge should align with Close when no scrollbar: close=$closeBounds open=$firstOpenBounds",
                        )

                        val img = onNodeWithTag(captureRootTag).captureToImage()
                        maybeSaveScreenshot("recovery-picker-$themeLabel-${widthDp}dp", img)
                        val centerLum = meanRegionLuminance(
                            img,
                            xStartFraction = 0.35f,
                            xEndFraction = 0.65f,
                            yStartFraction = 0.30f,
                            yEndFraction = 0.70f,
                        )
                        assertThemeLuminance("RecoveryPicker center $themeLabel ${widthDp}dp", isDark, centerLum)
                    } finally {
                        sync.close()
                        tempDir.toFile().deleteRecursively()
                    }
                }
            }
        }
    }

    @Test
    fun closeGuardDialogRendersPlainEnglishConflictInStageDarkAndKeynoteLight() {
        val widths = listOf(1200, 720)
        val themes = listOf(true to "dark", false to "light")

        for ((isDark, themeLabel) in themes) {
            for (widthDp in widths) {
                runDesktopComposeUiTest(width = widthDp, height = 560) {
                    val tempDir = Files.createTempDirectory("ciacola-close-guard-")
                    val deckFile = tempDir.resolve("talk.deck.json")
                    val recoveryDir = tempDir.resolve("app-recovery")
                    writeDeck(deckFile, sampleDeck())

                    val store = DeckDocumentStore()
                    val sync = DeckFileSync(deckFile, recoveryDir, store)
                    val controller = DocumentSyncController(store, sync)

                    runBlocking {
                        sync.open()
                        store.edit("Edit") { it.copy(title = "Mine") }
                        writeDeck(deckFile, sampleDeck("External Edit"))
                        sync.flushNow()
                        controller.requestClose {}
                    }

                    try {
                        setKeymapContent {
                            CiacolaJewelTheme(isDark = isDark) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(JewelTheme.globalColors.panelBackground)
                                        .testTag(captureRootTag),
                                ) {
                                    DocumentCloseGuardDialog(controller = controller, onAllowClose = {})
                                }
                            }
                        }

                        waitForIdle()
                        onNodeWithTag(SyncUiTestTags.CLOSE_GUARD_DIALOG).assertExists()
                        onNodeWithTag(SyncUiTestTags.BTN_CANCEL_CLOSE).assertExists()
                        onNodeWithTag(SyncUiTestTags.BTN_SAVE_RECOVERY_AND_CLOSE).assertExists()
                        onNodeWithText("Unsaved changes couldn\u2019t be saved", useUnmergedTree = true).assertExists()
                        onNodeWithText("Save Recovery Copy and Close", useUnmergedTree = true).assertExists()
                        onNodeWithText("An unresolved unsaved edit conflict remains", substring = true, useUnmergedTree = true)
                            .assertExists()
                        onNodeWithText("flush", substring = true, ignoreCase = true, useUnmergedTree = true).assertDoesNotExist()
                        onNodeWithText("displaced", substring = true, ignoreCase = true, useUnmergedTree = true).assertDoesNotExist()
                        onNodeWithText("Unwritten", substring = true, useUnmergedTree = true).assertDoesNotExist()
                        onNodeWithText(".).", substring = true, useUnmergedTree = true).assertDoesNotExist()

                        val img = onNodeWithTag(captureRootTag).captureToImage()
                        maybeSaveScreenshot("close-guard-$themeLabel-${widthDp}dp", img)
                        val centerLum = meanRegionLuminance(
                            img,
                            xStartFraction = 0.35f,
                            xEndFraction = 0.65f,
                            yStartFraction = 0.35f,
                            yEndFraction = 0.65f,
                        )
                        assertThemeLuminance("CloseGuard center $themeLabel ${widthDp}dp", isDark, centerLum)
                    } finally {
                        sync.close()
                        tempDir.toFile().deleteRecursively()
                    }
                }
            }
        }
    }

    @Test
    fun modalScrimsBlockClicksTrapTabAndShiftTabAcrossOverflowingRowsAndHandleBusyAndStackedModals() =
        runDesktopComposeUiTest(width = 1000, height = 640) {
            val tempDir = Files.createTempDirectory("ciacola-modal-focus-")
            val deckFile = tempDir.resolve("modal.deck.json")
            val recoveryDir = tempDir.resolve("app-recovery")
            writeDeck(deckFile, sampleDeck())

            val store = DeckDocumentStore()
            val sync = DeckFileSync(deckFile, recoveryDir, store)
            runBlocking {
                sync.open()
                store.edit("Edit") { it.copy(title = "Mine") }
                writeDeck(deckFile, sampleDeck("External"))
                sync.flushNow()
                // Create 35 recovery copies so LazyColumn overflows and last row is not initially composed
                repeat(35) { idx ->
                    sync.saveRecoveryCopy(label = "overflow-${idx.toString().padStart(2, '0')}")
                }
            }
            val controller = DocumentSyncController(store, sync)

            try {
                setKeymapContent {
                    CiacolaJewelTheme(isDark = false) {
                        DocumentLoadStateGate(store = store, controller = controller, onAllowClose = {}) {
                            Text("Stage Canvas")
                        }
                    }
                }

                waitForIdle()
                // Focus the background "Open Recovery Copy…" button and open the modal.
                onNodeWithText(SyncBannerLabels.OPEN_RECOVERY).requestFocus()
                waitForIdle()
                onNodeWithText(SyncBannerLabels.OPEN_RECOVERY).assertIsFocused()

                onNodeWithText(SyncBannerLabels.OPEN_RECOVERY).performClick()
                // The picker opens once the recovery copies are listed on the sync's IO dispatcher, which
                // waitForIdle() does not wait for (#288).
                waitUntil(timeoutMillis = 10_000) { controller.recoveryPickerOpen }
                waitForIdle()
                onNodeWithTag(SyncUiTestTags.RECOVERY_PICKER).assertExists()

                // Backdrop scrim must NOT be focusable or carry click semantics (zero ghost Tab stops).
                val scrimNode = onNodeWithTag(SyncUiTestTags.RECOVERY_PICKER).fetchSemanticsNode()
                assertFalse(SemanticsProperties.Focused in scrimNode.config)
                assertFalse(SemanticsActions.RequestFocus in scrimNode.config)
                assertFalse(SemanticsActions.OnClick in scrimNode.config)

                // Clicking the backdrop scrim must neither dismiss the modal nor click background controls.
                onNodeWithTag(SyncUiTestTags.RECOVERY_PICKER).performMouseInput {
                    click(Offset(10f, 10f))
                }
                waitForIdle()
                assertTrue(controller.recoveryPickerOpen)
                assertEquals(SyncState.Conflict::class, store.sync::class)

                // Initial focus enters Close. Pressing Shift+Tab with 35 overflowing rows must scroll
                // to the last row and focus its Open button without leaking behind the modal.
                val lastIdx = controller.recoveryEntries.lastIndex
                assertTrue(lastIdx >= 34, "Expected >= 35 recovery entries, got ${controller.recoveryEntries.size}")
                val lastLabel = controller.recoveryEntries.last().label
                onNodeWithTag(SyncUiTestTags.BTN_RECOVERY_CLOSE).assertIsFocused()
                onNodeWithTag(SyncUiTestTags.BTN_RECOVERY_CLOSE).performKeyInput {
                    withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) }
                }
                waitForIdle()
                val focusedAfterShiftTab = onAllNodes(isFocused()).fetchSemanticsNodes()
                assertEquals(
                    1,
                    focusedAfterShiftTab.size,
                    "Expected 1 focused node after Shift+Tab, got: $focusedAfterShiftTab",
                )
                onNodeWithTag(SyncUiTestTags.BTN_RECOVERY_CLOSE).assertIsNotFocused()
                onNodeWithText(SyncBannerLabels.KEEP_STUDIO_VERSION).assertIsNotFocused()
                onNodeWithText(SyncBannerLabels.OPEN_RECOVERY).assertIsNotFocused()
                onNodeWithText(lastLabel).assertIsDisplayed()
                onNodeWithTag(SyncUiTestTags.recoveryEntryOpen(lastIdx)).assertIsFocused()
                onAllNodes(isFocused()).assertCountEquals(1)

                // Tab from the bottom row wraps back to Close (and stays inside the modal).
                onNodeWithTag(SyncUiTestTags.recoveryEntryOpen(lastIdx)).performKeyInput {
                    pressKey(Key.Tab)
                }
                waitForIdle()
                onNodeWithTag(SyncUiTestTags.BTN_RECOVERY_CLOSE).assertIsFocused()
                onAllNodes(isFocused()).assertCountEquals(1)

                // Open Close Guard ON TOP of the still-open Recovery Picker, then test busy Esc guard
                // and focus restoration back to the Recovery Picker when Close Guard closes.
                runBlocking { controller.requestClose {} }
                waitForIdle()
                onNodeWithTag(SyncUiTestTags.CLOSE_GUARD_DIALOG).assertExists()
                onNodeWithTag(SyncUiTestTags.BTN_CANCEL_CLOSE).assertIsFocused()

                // While busy, both buttons disable, focus stays inside Close Guard, and Escape does NOT dismiss.
                runOnIdle { controller.setBusyForTest(true) }
                waitForIdle()
                onNodeWithTag(SyncUiTestTags.CLOSE_GUARD_DIALOG).performKeyInput { pressKey(Key.Escape) }
                waitForIdle()
                assertIs<CloseGuardState.Confirming>(controller.closeGuard)
                onNode(hasTestTag(SyncUiTestTags.CLOSE_GUARD_DIALOG) and hasAnyDescendant(isFocused()))
                    .assertExists()
                assertFalse(
                    onNodeWithText(SyncBannerLabels.OPEN_RECOVERY).fetchSemanticsNode()
                        .config.getOrNull(SemanticsProperties.Focused) == true,
                )
                assertFalse(
                    onNodeWithTag(SyncUiTestTags.BTN_RECOVERY_CLOSE).fetchSemanticsNode()
                        .config.getOrNull(SemanticsProperties.Focused) == true,
                )

                // Once no longer busy, Cancel regains focus, Tab/Shift+Tab wrap inside Close Guard, and Escape closes it.
                runOnIdle { controller.setBusyForTest(false) }
                waitForIdle()
                onNodeWithTag(SyncUiTestTags.BTN_CANCEL_CLOSE).assertIsFocused()

                onNodeWithTag(SyncUiTestTags.BTN_CANCEL_CLOSE).performKeyInput {
                    withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) }
                }
                waitForIdle()
                onNodeWithTag(SyncUiTestTags.BTN_SAVE_RECOVERY_AND_CLOSE).assertIsFocused()

                onNodeWithTag(SyncUiTestTags.BTN_SAVE_RECOVERY_AND_CLOSE).performKeyInput { pressKey(Key.Tab) }
                waitForIdle()
                onNodeWithTag(SyncUiTestTags.BTN_CANCEL_CLOSE).assertIsFocused()

                // Dismiss Close Guard via Escape -> focus returns to underlying Recovery Picker's Close button!
                onNodeWithTag(SyncUiTestTags.BTN_CANCEL_CLOSE).performKeyInput { pressKey(Key.Escape) }
                waitForIdle()
                assertEquals(CloseGuardState.Idle, controller.closeGuard)
                assertTrue(controller.recoveryPickerOpen)
                onNodeWithTag(SyncUiTestTags.BTN_RECOVERY_CLOSE).assertIsFocused()

                // Dismiss Recovery Picker via Escape -> focus restores back to BTN_OPEN_RECOVERY!
                onNodeWithTag(SyncUiTestTags.BTN_RECOVERY_CLOSE).performKeyInput { pressKey(Key.Escape) }
                waitForIdle()
                assertFalse(controller.recoveryPickerOpen)
                onNodeWithTag(SyncUiTestTags.RECOVERY_PICKER).assertDoesNotExist()
                onNodeWithText(SyncBannerLabels.OPEN_RECOVERY).assertIsFocused()
            } finally {
                sync.close()
                tempDir.toFile().deleteRecursively()
            }
        }

    @Test
    fun loadStateGateAndInvalidLoadScreenRenderInStageDarkAndKeynoteLight() {
        val widths = listOf(1200, 720)
        val themes = listOf(true to "dark", false to "light")

        for ((isDark, themeLabel) in themes) {
            for (widthDp in widths) {
                runDesktopComposeUiTest(width = widthDp, height = 600) {
                    val tempDir = Files.createTempDirectory("ciacola-load-gate-")
                    val deckFile = tempDir.resolve("broken.deck.json")
                    val recoveryDir = tempDir.resolve("app-recovery")
                    writeDeck(deckFile, sampleDeck())

                    val displayBrokenPath = "/decks/talk/broken.deck.json"
                    val sync = DeckFileSync(deckFile, recoveryDir, DeckDocumentStore())
                    var loadState by mutableStateOf<DeckLoadState>(DeckLoadState.Invalid(sampleIssues))

                    try {
                        setKeymapContent {
                            CiacolaJewelTheme(isDark = isDark) {
                                val store = DeckDocumentStore(
                                    initialDocument = sampleDeck(),
                                    initialLoad = loadState,
                                    initialSync = SyncState.Saved,
                                )
                                val controller = DocumentSyncController(store, sync)
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .testTag(captureRootTag),
                                ) {
                                    DocumentLoadStateGate(
                                        store = store,
                                        controller = controller,
                                        onAllowClose = {},
                                        targetFilePath = displayBrokenPath,
                                    ) {
                                        Text("Stage Canvas")
                                    }
                                }
                            }
                        }

                        // 1. Invalid Load screen (2 errors -> error container wraps its content snugly)
                        waitForIdle()
                        onNodeWithTag(SyncUiTestTags.LOAD_INVALID_SCREEN).assertExists()
                        onNodeWithText(displayBrokenPath, useUnmergedTree = true).assertExists()
                        onNodeWithText("Re-read File", useUnmergedTree = true).assertExists()
                        onNodeWithText("Open Recovery Copy\u2026", useUnmergedTree = true).assertExists()
                        val errorBoxBounds = onNodeWithTag(SyncUiTestTags.LOAD_INVALID_ERROR_BOX).getBoundsInRoot()
                        val errorBoxHeight = errorBoxBounds.bottom - errorBoxBounds.top
                        val retryBounds = onNodeWithText("Re-read File", useUnmergedTree = false).getBoundsInRoot()
                        assertTrue(
                            errorBoxHeight < 220.dp,
                            "Expected 2-error container to wrap content (< 220.dp), got $errorBoxHeight",
                        )
                        assertTrue(
                            retryBounds.top - errorBoxBounds.bottom < 32.dp,
                            "Expected action buttons directly below wrapped error box: boxBottom=${errorBoxBounds.bottom}, btnTop=${retryBounds.top}",
                        )
                        val invalidImg = onNodeWithTag(captureRootTag).captureToImage()
                        maybeSaveScreenshot("load-invalid-$themeLabel-${widthDp}dp", invalidImg)
                        assertThemeLuminance("InvalidLoadScreen $themeLabel ${widthDp}dp", isDark, meanRegionLuminance(invalidImg))

                        // 2. ReadOnlyNewerFormat screen
                        loadState = DeckLoadState.ReadOnlyNewerFormat(
                            foundVersion = 2,
                            supportedVersion = 1,
                            message = "This deck was saved with a newer schema version.",
                        )
                        waitForIdle()
                        onNodeWithTag(SyncUiTestTags.LOAD_NEWER_FORMAT_SCREEN).assertExists()
                        val newerImg = onNodeWithTag(captureRootTag).captureToImage()
                        assertThemeLuminance("ReadOnlyNewerFormat $themeLabel ${widthDp}dp", isDark, meanRegionLuminance(newerImg))

                        // 3. Loading screen
                        loadState = DeckLoadState.Loading
                        waitForIdle()
                        onNodeWithText("Loading deck broken.deck.json…", useUnmergedTree = true).assertExists()
                        val loadingImg = onNodeWithTag(captureRootTag).captureToImage()
                        assertThemeLuminance("Loading $themeLabel ${widthDp}dp", isDark, meanRegionLuminance(loadingImg))
                    } finally {
                        sync.close()
                        tempDir.toFile().deleteRecursively()
                    }
                }
            }
        }
    }

    @Test
    fun invalidLoadScreenScrollsManyErrorsWhileKeepingActionsVisible() =
        runDesktopComposeUiTest(width = 960, height = 600) {
            val tempDir = Files.createTempDirectory("ciacola-load-overflow-")
            val deckFile = tempDir.resolve("broken.deck.json")
            val recoveryDir = tempDir.resolve("app-recovery")
            writeDeck(deckFile, sampleDeck())

            val manyErrors = (1..25).map { idx ->
                DocumentIssue(
                    code = "SCHEMA_ERR_$idx",
                    severity = IssueSeverity.LoadError,
                    address = "slides[$idx].nodes[0]",
                    message = "Invalid property on node #$idx",
                    line = idx * 4,
                    column = 3,
                )
            }
            val sync = DeckFileSync(deckFile, recoveryDir, DeckDocumentStore())
            val store = DeckDocumentStore(
                initialDocument = sampleDeck(),
                initialLoad = DeckLoadState.Invalid(manyErrors),
                initialSync = SyncState.Saved,
            )
            val controller = DocumentSyncController(store, sync)

            try {
                setKeymapContent {
                    CiacolaJewelTheme(isDark = true) {
                        DocumentLoadStateGate(
                            store = store,
                            controller = controller,
                            onAllowClose = {},
                            targetFilePath = "/decks/talk/broken.deck.json",
                        ) {
                            Text("Stage Canvas")
                        }
                    }
                }

                waitForIdle()
                onNodeWithTag(SyncUiTestTags.LOAD_INVALID_SCREEN).assertExists()
                onNodeWithText("Re-read File", useUnmergedTree = false).assertIsDisplayed()
                onNodeWithText("Open Recovery Copy\u2026", useUnmergedTree = false).assertIsDisplayed()
                onNodeWithText("[Line 4, Col 3] SCHEMA_ERR_1", useUnmergedTree = true).assertIsDisplayed()

                val errorBoxBounds = onNodeWithTag(SyncUiTestTags.LOAD_INVALID_ERROR_BOX).getBoundsInRoot()
                val errorBoxHeight = errorBoxBounds.bottom - errorBoxBounds.top
                assertTrue(
                    errorBoxHeight > 260.dp,
                    "Expected overflowing error container to expand up to bounded max height, got $errorBoxHeight",
                )

                onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)).performScrollToIndex(24)
                waitForIdle()
                onNodeWithText("[Line 100, Col 3] SCHEMA_ERR_25", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithText("Re-read File", useUnmergedTree = false).assertIsDisplayed()
            } finally {
                sync.close()
                tempDir.toFile().deleteRecursively()
            }
        }

    @Test
    fun dynamicThemeSwitchUpdatesSyncBannerPaletteCache() = runDesktopComposeUiTest(width = 1000, height = 300) {
        val tempDir = Files.createTempDirectory("ciacola-theme-switch-")
        val deckFile = tempDir.resolve("switch.deck.json")
        val recoveryDir = tempDir.resolve("app-recovery")
        writeDeck(deckFile, sampleDeck())

        val store = DeckDocumentStore(
            initialDocument = sampleDeck(),
            initialLoad = DeckLoadState.Loaded,
            initialSync = SyncState.ReadOnly("Read-only filesystem"),
        )
        val sync = DeckFileSync(deckFile, recoveryDir, store)
        val controller = DocumentSyncController(store, sync)
        var isDark by mutableStateOf(true)

        try {
            setKeymapContent {
                CiacolaJewelTheme(isDark = isDark) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(JewelTheme.globalColors.panelBackground)
                            .padding(12.dp)
                            .testTag(captureRootTag),
                    ) {
                        DocumentSyncStatusBanner(controller = controller)
                    }
                }
            }

            waitForIdle()
            val darkLum = meanRegionLuminance(onNodeWithTag(captureRootTag).captureToImage())
            assertThemeLuminance("Initial dark", true, darkLum)

            isDark = false
            waitForIdle()
            val lightLum = meanRegionLuminance(onNodeWithTag(captureRootTag).captureToImage())
            assertThemeLuminance("Switched light", false, lightLum)

            isDark = true
            waitForIdle()
            val backToDarkLum = meanRegionLuminance(onNodeWithTag(captureRootTag).captureToImage())
            assertThemeLuminance("Switched back dark", true, backToDarkLum)
            assertEquals(darkLum, backToDarkLum, absoluteTolerance = 0.02f)
        } finally {
            sync.close()
            tempDir.toFile().deleteRecursively()
        }
    }
}

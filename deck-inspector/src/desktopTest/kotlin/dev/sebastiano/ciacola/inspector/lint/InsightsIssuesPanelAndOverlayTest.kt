package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.inspector.element.setKeymapContent

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.bnorm.storyboard.easel.LocalSceneMode
import dev.bnorm.storyboard.easel.SceneMode
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreScope
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class, ExperimentalPathApi::class)
class InsightsIssuesPanelAndOverlayTest {

    private fun insightsDoc(): DeckDocument = DeckDocument(
        id = "insights-ux-doc",
        title = "Insights UX",
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(
                preset = "stageDark",
                colors = mapOf(
                    "background" to "#111827",
                    "foreground" to "#F8FAFC",
                    "accent" to "#FF6B5E",
                ),
            ),
        ),
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Opening",
                background = Fill.Solid("background"),
                nodes = listOf(
                    NodeSpec(
                        id = "emoji-title",
                        frame = FrameSpec(x = 120.0, y = 120.0, w = 820.0, h = 90.0),
                        text = TextPayload(
                            value = RichTextValue.Plain("\uD83D\uDE80 Ship faster without ceremony"),
                            color = "foreground",
                            size = 64.0,
                            style = "title",
                        ),
                    ),
                    NodeSpec(
                        id = "dim-warn",
                        frame = FrameSpec(x = 120.0, y = 320.0, w = 640.0, h = 64.0),
                        text = TextPayload(
                            value = RichTextValue.Plain("Low contrast text"),
                            color = "#1C2534",
                            size = 40.0,
                            style = "body",
                        ),
                    ),
                ),
            ),
            SlideSpec(
                id = "s2",
                title = "Second slide",
                background = Fill.Solid("background"),
                nodes = listOf(
                    NodeSpec(
                        id = "emoji-card",
                        frame = FrameSpec(x = 160.0, y = 200.0, w = 780.0, h = 84.0),
                        text = TextPayload(
                            value = RichTextValue.Plain("\u2728 Highlighted takeaway for teams"),
                            color = "foreground",
                            size = 48.0,
                            style = "heading",
                        ),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun insightsFilterNeutralRowsSuppressPopupAndSuppressedRestoreRoundTrip() = runComposeUiTest {
        val tempDir = Files.createTempDirectory("insights-ux-panel-")
        try {
            val ignoreFile = tempDir.resolve("insights-ux-doc.insights-ignores.json")
            val ignoreStore = InsightsIgnoreStore(sidecarFile = ignoreFile)
            val store = DeckDocumentStore(insightsDoc(), initialLoad = DeckLoadState.Loaded)
            val controller = DocumentDeckLintController(
                store = store,
                deckDir = tempDir,
                ignoreStore = ignoreStore,
            )
            val reviewCalls = mutableListOf<Pair<String, Boolean>>()
            val jumped = mutableListOf<String>()

            setKeymapContent {
                val scope = rememberCoroutineScope()
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(1100.dp, 360.dp)) {
                        DocumentDeckLintPanel(
                            controller = controller,
                            currentSlideIndex = 0,
                            autoAuditCurrentSlide = false,
                            auditScope = scope,
                            onJumpToIssue = { jumped += it.id },
                            onSendToReview = { issue, editBeforeSending ->
                                reviewCalls += issue.id to editBeforeSending
                            },
                        )
                    }
                }
            }
            waitForIdle()

            runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
            waitForIdle()

            val insight = controller.issues.first { it.severity == LintSeverity.Insight }
            assertEquals("Emoji used as an icon", humanInsightRuleTitle(insight.code))
            assertTrue(controller.errorCount >= 1)
            assertTrue(controller.insightCount >= 1)

            // Switch to Insights N filter: shows Insights rows and filters out Errors/Warnings.
            onNodeWithTag("ciacola-doc-lint-filter-insightsonly", useUnmergedTree = true)
                .assertIsDisplayed()
                .performClick()
            waitForIdle()
            assertEquals(LintSeverityFilter.InsightsOnly, controller.severityFilter)
            onNodeWithTag("ciacola-doc-lint-issue-${insight.id}", useUnmergedTree = true).assertIsDisplayed()
            assertTrue(
                controller.issues
                    .filter { it.severity != LintSeverity.Insight }
                    .all { nonInsight ->
                        onAllNodesWithTag("ciacola-doc-lint-issue-${nonInsight.id}", useUnmergedTree = true)
                            .fetchSemanticsNodes().isEmpty()
                    },
            )
            // Zero per-row theme/category badge pills on Insight rows.
            onAllNodesWithTag("ciacola-doc-lint-theme-${insight.id}", useUnmergedTree = true)
                .assertCountEquals(0)

            // Hover reveals compact ellipsis menu (`⋯`), opening `Send to Review` + `Suppress…`.
            onNodeWithTag("ciacola-doc-lint-issue-${insight.id}", useUnmergedTree = true)
                .performMouseInput { moveTo(center) }
            waitForIdle()
            onNodeWithTag("ciacola-doc-lint-more-${insight.id}", useUnmergedTree = true)
                .assertIsDisplayed()
                .performClick()
            waitForIdle()

            // Click `Send to Review` without Alt -> editBeforeSending = false.
            onNodeWithTag("ciacola-doc-lint-action-review-${insight.id}", useUnmergedTree = true)
                .assertIsDisplayed()
                .performClick()
            waitForIdle()
            assertEquals(listOf(insight.id to false), reviewCalls)

            // Reopen `⋯` -> open `Suppress…` popup, pick `This slide`, add optional note, and save.
            onNodeWithTag("ciacola-doc-lint-more-${insight.id}", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("ciacola-doc-lint-action-suppress-${insight.id}", useUnmergedTree = true)
                .assertIsDisplayed()
                .performClick()
            waitForIdle()

            onNodeWithTag("ciacola-suppress-popup", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("ciacola-suppress-scope-dropdown", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("ciacola-suppress-scope-slide", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("ciacola-suppress-note-input", useUnmergedTree = true)
                .performTextInput("Intentional section icon")
            waitForIdle()
            onNodeWithTag("ciacola-suppress-confirm", useUnmergedTree = true).performClick()
            waitForIdle()

            // Insight is removed live and persisted to `<deckId>.insights-ignores.json`.
            assertEquals(0, controller.insightCount)
            val savedDoc = ignoreStore.load()
            assertEquals(1, savedDoc.ignores.size)
            assertEquals(InsightsIgnoreScope.Slide, savedDoc.ignores.single().scope)
            assertEquals("s1", savedDoc.ignores.single().slideId)
            assertEquals("Intentional section icon", savedDoc.ignores.single().note)

            // Filter shows clean suppressed empty state + `Suppressed 1` toggle pill.
            onNodeWithTag("ciacola-doc-lint-empty-title", useUnmergedTree = true)
                .assertTextContains("No insights")
            onNodeWithTag("ciacola-doc-lint-suppressed-toggle", useUnmergedTree = true)
                .assertIsDisplayed()
                .performClick()
            waitForIdle()

            val entryKey = stableSuppressedEntryKey(savedDoc.ignores.single())
            onNodeWithTag("ciacola-suppressed-row-$entryKey", useUnmergedTree = true)
                .assertIsDisplayed()
                .performMouseInput { moveTo(center) }
            waitForIdle()
            onNodeWithTag("ciacola-suppressed-restore-$entryKey", useUnmergedTree = true)
                .assertIsDisplayed()
                .performClick()
            waitUntil(timeoutMillis = 5_000) {
                ignoreStore.load().ignores.isEmpty() && controller.insightCount >= 1
            }

            // Switch back from Suppressed and verify clicking row navigates to slide/element.
            onNodeWithTag("ciacola-doc-lint-filter-insightsonly", useUnmergedTree = true).performClick()
            waitForIdle()
            val restoredInsight = controller.issues.first { it.severity == LintSeverity.Insight }
            onNodeWithTag("ciacola-doc-lint-issue-${restoredInsight.id}", useUnmergedTree = true).performClick()
            waitForIdle()
            assertTrue(restoredInsight.id in jumped)
        } finally {
            controllerCloseSilently()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun stageOverlayRendersNeutralInsightTagAndEscDismissesSuppressPopup() = runComposeUiTest {
        val tempDir = Files.createTempDirectory("insights-overlay-")
        try {
            val ignoreStore = InsightsIgnoreStore(tempDir.resolve("insights-ux-doc.insights-ignores.json"))
            val store = DeckDocumentStore(insightsDoc(), initialLoad = DeckLoadState.Loaded)
            val controller = DocumentDeckLintController(store = store, deckDir = tempDir, ignoreStore = ignoreStore)
            runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
            val insight = controller.issues.first { it.severity == LintSeverity.Insight }
            var selectedFromOverlay: String? = null
            var stageRestoredFocusCount = 0

            setKeymapContent {
                CiacolaJewelTheme(isDark = false) {
                    androidx.compose.foundation.layout.Column {
                        Box(Modifier.size(960.dp, 260.dp)) {
                            androidx.compose.runtime.CompositionLocalProvider(
                                LocalOverviewOpen provides false,
                                LocalPresentingFullscreen provides false,
                                LocalSceneMode provides SceneMode.Story,
                            ) {
                                DocumentDeckLintStageOverlay(
                                    controller = controller,
                                    activeSlideId = "s1",
                                    activeBeatIndex = 0,
                                    isInspectionVisible = true,
                                    stageFormatSize = IntSize(1920, 1080),
                                    onSelectIssue = { selectedFromOverlay = it.id },
                                )
                            }
                        }
                        Box(Modifier.size(960.dp, 260.dp)) {
                            DocumentDeckLintPanel(
                                controller = controller,
                                currentSlideIndex = 0,
                                autoAuditCurrentSlide = false,
                                onRestoreStageFocus = { stageRestoredFocusCount++ },
                            )
                        }
                    }
                }
            }
            waitForIdle()

            onNodeWithTag("ciacola-lint-overlay", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("ciacola-lint-stage-tag-${insight.id}", useUnmergedTree = true)
                .assertIsDisplayed()
                .performClick()
            waitForIdle()
            assertEquals(insight.id, selectedFromOverlay)
            assertEquals(insight.id, controller.selectedIssueId)

            // Open Suppress via right-click context menu on the selected row, then press Esc.
            onNodeWithTag("ciacola-doc-lint-issue-${insight.id}", useUnmergedTree = true)
                .performMouseInput { rightClick(center) }
            waitForIdle()
            onNodeWithText("Suppress…", useUnmergedTree = true).assertIsDisplayed().performClick()
            waitForIdle()
            onNodeWithTag("ciacola-suppress-popup", useUnmergedTree = true).assertIsDisplayed()

            onNodeWithTag("ciacola-suppress-note-input", useUnmergedTree = true)
                .performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            onAllNodesWithTag("ciacola-suppress-popup", useUnmergedTree = true).assertCountEquals(0)
            assertEquals(1, stageRestoredFocusCount)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun readOnlyIgnoreStoreDisablesSuppressAndShowsClearExplanation() = runComposeUiTest {
        val tempDir = Files.createTempDirectory("insights-readonly-")
        try {
            val readOnlyDir = tempDir.resolve("readonly")
            Files.createDirectories(readOnlyDir)
            readOnlyDir.toFile().setWritable(false)
            val ignoreStore = InsightsIgnoreStore(readOnlyDir.resolve("insights-ux-doc.insights-ignores.json"))
            val store = DeckDocumentStore(insightsDoc(), initialLoad = DeckLoadState.Loaded)
            val controller = DocumentDeckLintController(store = store, deckDir = readOnlyDir, ignoreStore = ignoreStore)
            runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
            val insight = controller.issues.first { it.severity == LintSeverity.Insight }

            setKeymapContent {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(1100.dp, 340.dp)) {
                        DocumentDeckLintPanel(
                            controller = controller,
                            currentSlideIndex = 0,
                            autoAuditCurrentSlide = false,
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithTag("ciacola-doc-lint-issue-${insight.id}", useUnmergedTree = true)
                .performMouseInput { moveTo(center) }
            waitForIdle()
            onNodeWithTag("ciacola-doc-lint-more-${insight.id}", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("ciacola-doc-lint-action-suppress-${insight.id}", useUnmergedTree = true).performClick()
            waitForIdle()

            onNodeWithTag("ciacola-suppress-popup", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("ciacola-suppress-confirm", useUnmergedTree = true).assertIsNotEnabled()
            onNodeWithTag("ciacola-suppress-error", useUnmergedTree = true)
                .assertTextContains("read-only", substring = true, ignoreCase = true)
            onNodeWithTag("ciacola-suppress-cancel", useUnmergedTree = true).assertIsEnabled().performClick()
            waitForIdle()
        } finally {
            tempDir.resolve("readonly").toFile().setWritable(true)
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun hoverRevealsFixForFixableIssuesWhileInsightRowsHideFixUntilHover() = runComposeUiTest {
        val tempDir = Files.createTempDirectory("insights-fix-hover-")
        try {
            val ignoreStore = InsightsIgnoreStore(tempDir.resolve("insights-ux-doc.insights-ignores.json"))
            val store = DeckDocumentStore(insightsDoc(), initialLoad = DeckLoadState.Loaded)
            val controller = DocumentDeckLintController(store = store, deckDir = tempDir, ignoreStore = ignoreStore)
            setKeymapContent {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(1100.dp, 340.dp)) {
                        DocumentDeckLintPanel(
                            controller = controller,
                            currentSlideIndex = 0,
                            autoAuditCurrentSlide = false,
                        )
                    }
                }
            }
            waitForIdle()
            runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
            waitForIdle()
            val contrast = controller.issues.first { it.code == "LOW_CONTRAST" }
            val insight = controller.issues.first { it.severity == LintSeverity.Insight }
            // Every row's actions (Show/Fix, `⋯`) start hidden until the row is hovered, focused or selected.
            onAllNodesWithTag("ciacola-doc-lint-show-${contrast.id}", useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithTag("ciacola-doc-lint-fix-${contrast.id}", useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithTag("ciacola-doc-lint-more-${insight.id}", useUnmergedTree = true).assertCountEquals(0)
            onNodeWithTag("ciacola-doc-lint-issue-${contrast.id}", useUnmergedTree = true)
                .performMouseInput { moveTo(center) }
            waitForIdle()
            onNodeWithTag("ciacola-doc-lint-show-${contrast.id}", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("ciacola-doc-lint-fix-${contrast.id}", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("ciacola-doc-lint-issue-${insight.id}", useUnmergedTree = true)
                .performMouseInput { moveTo(center) }
            waitForIdle()
            onNodeWithTag("ciacola-doc-lint-more-${insight.id}", useUnmergedTree = true).assertIsDisplayed()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun controllerCloseSilently() = Unit
}

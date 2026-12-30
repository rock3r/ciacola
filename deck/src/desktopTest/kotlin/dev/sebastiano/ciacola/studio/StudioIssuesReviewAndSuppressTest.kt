package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.decks.DeckReviewCli
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.insights.InsightsConfig
import dev.sebastiano.ciacola.inspector.insights.InsightsConfigStore
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreUpdateResult
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.insights.StudioInsightsController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import dev.sebastiano.ciacola.inspector.lint.LintSeverity
import dev.sebastiano.ciacola.inspector.lint.LintSeverityFilter
import dev.sebastiano.ciacola.inspector.lint.StructuralInsightRules
import dev.sebastiano.ciacola.inspector.lint.plainLintSentence
import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewStoreLeakRule
import dev.sebastiano.ciacola.review.SlideReviewWindow
import dev.sebastiano.ciacola.review.rememberReviewStageCoordinator
import dev.sebastiano.ciacola.review.rememberSlideReviewWindow
import dev.sebastiano.ciacola.review.waitUntilShown
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.decorateInTheme
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule

@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class, ExperimentalPathApi::class)
class StudioIssuesReviewAndSuppressTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private fun testDoc(): DeckDocument = DeckDocument(
        id = "issues-review-doc",
        title = "Issues Review",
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
                title = "Intro",
                background = Fill.Solid("background"),
                nodes = listOf(
                    NodeSpec(
                        id = "emoji-heading",
                        frame = FrameSpec(x = 120.0, y = 120.0, w = 820.0, h = 90.0),
                        text = TextPayload(
                            value = RichTextValue.Plain("\uD83D\uDE80 Ship faster"),
                            color = "foreground",
                            size = 64.0,
                            style = "title",
                        ),
                    ),
                ),
            ),
            SlideSpec(
                id = "s2",
                title = "Second Slide",
                background = Fill.Solid("background"),
                nodes = listOf(
                    NodeSpec(
                        id = "second-emoji",
                        frame = FrameSpec(x = 160.0, y = 260.0, w = 780.0, h = 86.0),
                        text = TextPayload(
                            value = RichTextValue.Plain("\uD83D\uDCA1 Crisp takeaway"),
                            color = "foreground",
                            size = 56.0,
                            style = "title",
                        ),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun clickAndAltClickSendToReviewWorkAndSettingsHasNoSuppressedSection() = runComposeUiTest {
        val tempRoot = Files.createTempDirectory("studio-issues-review-")
        try {
            val appPaths = CiacolaAppPaths(
                configDir = tempRoot.resolve("config"),
                dataDir = tempRoot.resolve("data"),
                logDir = tempRoot.resolve("logs"),
                cacheDir = tempRoot.resolve("cache"),
            )
            val deckFile = tempRoot.resolve("issues-review-doc.deck.json").also { Files.writeString(it, "{}") }
            val ignoreFile = tempRoot.resolve("issues-review-doc.insights-ignores.json")
            val ignoreStore = InsightsIgnoreStore(ignoreFile)
            val storyboardDir = tempRoot.resolve(".storyboard").also { Files.createDirectories(it) }
            val store = DeckDocumentStore(testDoc(), initialLoad = DeckLoadState.Loaded)
            val lint = DocumentDeckLintController(store = store, deckDir = tempRoot, ignoreStore = ignoreStore)
            val configStore = InsightsConfigStore(appPaths).apply {
                save(InsightsConfig(level = InsightsLevel.Structure))
            }
            val insightsController = StudioInsightsController(
                lintController = lint,
                appPaths = appPaths,
                configStore = configStore,
            )
            val reviewStore = reviewStores.track(ReviewCommentStore(
                storyboardDir = storyboardDir,
                workspaceRoot = tempRoot,
                defaultDeckId = "issues-review-doc",
                defaultDeckFilePath = deckFile.toString(),
                envProvider = { null },
                systemPropertyProvider = { null },
            ))

            lateinit var workspace: StudioWorkspaceController
            lateinit var reviewWindow: SlideReviewWindow
            lateinit var uiScope: kotlinx.coroutines.CoroutineScope
            setContent {
                val scope = rememberCoroutineScope()
                uiScope = scope
                val timeline = remember { DocumentTimelineController(store) }
                val element = remember { DocumentElementInspectorController(store) }
                val theme = remember { DocumentThemeInspectorController(store) }
                workspace = remember {
                    StudioWorkspaceController(store, timeline, element, theme, lint).apply {
                        this.insightsController = insightsController
                        issuesDockOpen = true
                    }
                }
                val reviewCoordinator = rememberReviewStageCoordinator()
                val session = remember { RenderSession.forStill(store.document) }
                val sb = remember {
                    buildDocumentStoryboard(
                        session = session,
                        config = DocumentRenderConfig(
                            themeName = "dark",
                            specimens = DeckSpecimenRegistry.Empty,
                            isEditMode = true,
                            stageDecorator = reviewCoordinator.stageDecorator,
                        ),
                    )
                }
                val animatic = rememberAnimatic { sb }
                reviewWindow = rememberSlideReviewWindow(
                    animatic = animatic,
                    store = reviewStore,
                    stageCoordinator = reviewCoordinator,
                    currentPresetProvider = { DeckThemePreset.StageDark },
                    deckIdProvider = { "issues-review-doc" },
                    deckFilePathProvider = { deckFile.toString() },
                    slideIdProvider = { idx -> store.document.slides.filterNot { it.skipped }.getOrNull(idx)?.id },
                ).apply { visible = true }

                CompositionLocalProvider(
                    LocalOverviewOpen provides false,
                    LocalPresentingFullscreen provides false,
                ) {
                    CiacolaJewelTheme(isDark = true) {
                        Row(Modifier.size(1440.dp, 720.dp)) {
                            Box(Modifier.weight(1f).fillMaxSize()) {
                                reviewWindow.decorator.decorateInTheme(isDark = true) {
                                    androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
                                        Box(Modifier.weight(1f).fillMaxSize()) {
                                            Easel(animatic)
                                        }
                                        StudioIssuesDock(
                                            workspace = workspace,
                                            animatic = animatic,
                                            scope = scope,
                                            onSendToReview = { issue, editBeforeSending ->
                                                handleIssueSendToReview(
                                                    issue = issue,
                                                    editBeforeSending = editBeforeSending,
                                                    workspace = workspace,
                                                    animatic = animatic,
                                                    reviewStore = reviewStore,
                                                    reviewStageCoordinator = reviewCoordinator,
                                                    specimens = DeckSpecimenRegistry.Empty,
                                                    assetsRootDir = null,
                                                    fontsDir = null,
                                                    deckId = "issues-review-doc",
                                                    deckFilePath = deckFile.toString(),
                                                    scope = scope,
                                                )
                                            },
                                        )
                                    }
                                }
                                if (workspace.insightsSettingsOpen) {
                                    StudioInsightsSettingsDialog(
                                        controller = insightsController,
                                        scope = scope,
                                        onClose = { workspace.closeInsightsSettings() },
                                    )
                                }
                            }
                            Box(Modifier.size(420.dp, 720.dp)) {
                                reviewWindow.Content()
                            }
                        }
                    }
                }
            }
            waitForIdle()

            runBlocking {
                val deckJob = lint.startFullDeckAudit(this, listOf("dark"))
                deckJob.join()
            }
            waitUntil(timeoutMillis = 5_000) {
                !lint.isAuditing && lint.issues.any { it.severity == LintSeverity.Insight && it.slideId == "s2" }
            }
            waitForIdle()

            // Switch to Insights filter and pick the issue on Slide 2 (off current Slide 1).
            onNodeWithTag("ciacola-doc-lint-filter-insightsonly", useUnmergedTree = true).performClick()
            waitForIdle()
            val slide2Insight = lint.issues.first {
                it.severity == LintSeverity.Insight && it.slideId == "s2"
            }

            // 1. Plain click on `Send to Review` immediately queues a normal SlideReviewComment with PNG capture.
            onNodeWithTag("ciacola-doc-lint-issue-${slide2Insight.id}", useUnmergedTree = true)
                .performMouseInput { moveTo(center) }
            waitForIdle()
            onNodeWithTag("ciacola-doc-lint-more-${slide2Insight.id}", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("ciacola-doc-lint-action-review-${slide2Insight.id}", useUnmergedTree = true).performClick()
            waitUntil(timeoutMillis = 8_000) { reviewStore.comments.size == 1 }
            waitUntilShown(hasText("#1 · Build Step 1 · Text", substring = true))

            val immediateComment = reviewStore.comments.toList().single()
            assertEquals(1, immediateComment.sceneIndex)
            assertEquals("s2", immediateComment.slideId)
            // The header goes to the agent as it is, so a slide number in it would be wrong after slides move.
            assertEquals("Second Slide", immediateComment.sceneHeader)
            assertEquals("second-emoji", immediateComment.nodeId)
            assertEquals(plainLintSentence(slide2Insight, store.document), immediateComment.note)
            assertEquals(ReviewCommentStatus.Queued, immediateComment.status)
            val stored = DeckReviewCli.encodeComments(listOf(immediateComment))
            assertTrue(Regex("\"stageWidth\": *1920").containsMatchIn(stored), stored)
            assertTrue(Regex("\"stageHeight\": *1080").containsMatchIn(stored), stored)
            val screenshotPath = assertNotNull(immediateComment.screenshotPath)
            assertTrue(Files.isRegularFile(Path.of(screenshotPath)), "Expected PNG capture at $screenshotPath")
            assertTrue(Files.size(Path.of(screenshotPath)) > 500L, "Expected non-empty annotated PNG")
            // Renders cleanly inside the standard Review feed card format (Slide 2, its title, then
            // #1 · Build Step 1 · Text) with zero Insight branding.
            onNodeWithText("#1 · Build Step 1 · Text", substring = true, useUnmergedTree = true)
                .assertIsDisplayed()

            // 2. Alt/Option-click `Send to Review` opens AnchoredCommentComposerPopup pre-filled cleanly on Slide 1's element.
            val slide1Insight = lint.issues.first {
                it.severity == LintSeverity.Insight && it.slideId == "s1"
            }
            onNodeWithTag("ciacola-doc-lint-issue-${slide1Insight.id}", useUnmergedTree = true)
                .performMouseInput { moveTo(center) }
            waitForIdle()
            onNodeWithTag("ciacola-doc-lint-more-${slide1Insight.id}", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("ciacola-doc-lint-menu-${slide1Insight.id}", useUnmergedTree = true)
                .performKeyInput { keyDown(Key.AltLeft) }
            onNodeWithTag("ciacola-doc-lint-action-review-${slide1Insight.id}", useUnmergedTree = true).performClick()
            waitUntil(timeoutMillis = 8_000) {
                onAllNodesWithTag("ciacola-review-composer-popup", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            waitForIdle()
            onNodeWithTag("ciacola-review-composer-popup", useUnmergedTree = true).assertIsDisplayed()
            val prefilledNote = onNodeWithTag("ciacola-review-note-input").fetchSemanticsNode()
                .config[SemanticsProperties.EditableText].text
            assertTrue(prefilledNote.isNotBlank(), "Alt-click must open the composer with the insight's note")
            onNodeWithTag("ciacola-review-queue-button", useUnmergedTree = true).performClick()
            waitUntil(timeoutMillis = 8_000) { reviewStore.comments.size == 2 }

            // 3. Hide the Slide 1 insight. Hidden findings live in the Issues list, never in Settings.
            assertTrue(lint.hideInsight(slide1Insight) is InsightsIgnoreUpdateResult.Updated)
            waitForIdle()
            assertTrue(lint.hiddenIssues.any { it.id == slide1Insight.id })
            workspace.openInsightsSettings()
            waitForIdle()
            assertSettingsHasNoSuppressedSection()

            insightsController.close()
        } finally {
            reviewStores.closeAll()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `computeIssueCaptureSize preserves non-16x9 deck aspect ratios`() {
        assertEquals(androidx.compose.ui.unit.IntSize(960, 540), computeIssueCaptureSize(1920, 1080))
        assertEquals(androidx.compose.ui.unit.IntSize(720, 540), computeIssueCaptureSize(1200, 900))
        assertEquals(androidx.compose.ui.unit.IntSize(303, 540), computeIssueCaptureSize(1080, 1920))
    }

    @Test
    fun `resolveIssueCaptureThemeName prefers diagnosed issue theme when declared in document`() {
        val doc = testDoc()
        val declaredTheme = doc.themes.keys.first()
        val issueWithDeclaredTheme = DocumentLintIssue(
            id = "i-theme",
            severity = LintSeverity.Error,
            source = DocumentLintSource.StaticContrast,
            code = "LOW_CONTRAST",
            title = "Low contrast",
            detail = "Low contrast in theme",
            slideIndex = 0,
            slideId = doc.slides.first().id,
            themeName = declaredTheme,
        )
        assertEquals(
            declaredTheme,
            resolveIssueCaptureThemeName(issueWithDeclaredTheme, doc, activeThemeName = "other-active"),
        )
        val issueWithUnknownTheme = issueWithDeclaredTheme.copy(themeName = "nonexistent")
        assertEquals(
            "other-active",
            resolveIssueCaptureThemeName(issueWithUnknownTheme, doc, activeThemeName = "other-active"),
        )
    }

    @Test
    fun `hidden finding on a non-first slide survives a re-check and unhides in place`() = runComposeUiTest {
        val tempRoot = Files.createTempDirectory("ciacola-hidden-slide2-")
        try {
            val appPaths = CiacolaAppPaths(
                configDir = tempRoot.resolve("config"),
                dataDir = tempRoot.resolve("data"),
                logDir = tempRoot.resolve("logs"),
                cacheDir = tempRoot.resolve("cache"),
            )
            val ignoreStore = InsightsIgnoreStore(tempRoot.resolve("issues-review-doc.insights-ignores.json"))
            val store = DeckDocumentStore(testDoc(), initialLoad = DeckLoadState.Loaded)
            val lint = DocumentDeckLintController(store = store, deckDir = tempRoot, ignoreStore = ignoreStore)
            val configStore = InsightsConfigStore(appPaths).apply {
                save(InsightsConfig(level = InsightsLevel.Structure))
            }
            val insightsController = StudioInsightsController(
                lintController = lint,
                appPaths = appPaths,
                configStore = configStore,
            )
            // Single-slide audit on slide index 1 (second slide)
            runBlocking {
                lint.lintSlideNow(1)
            }
            assertEquals(1, lint.lastAuditedSlideIndex)
            val slide2Insight = lint.issues.first {
                it.severity == LintSeverity.Insight && it.slideIndex == 1
            }
            lint.hideInsight(slide2Insight)
            runBlocking {
                lint.lintSlideNow(1)
            }
            // A re-check keeps the finding, but hidden.
            assertTrue(lint.issues.none { it.code == slide2Insight.code && it.slideIndex == 1 })
            assertTrue(lint.hiddenIssues.any { it.code == slide2Insight.code && it.slideIndex == 1 })

            setContent {
                CiacolaJewelTheme(isDark = true) {
                    InsightsSettingsPage(
                        controller = insightsController,
                        currentSlideIndexProvider = { 0 },
                    )
                }
            }
            waitForIdle()
            assertSettingsHasNoSuppressedSection()

            // Unhiding needs no re-check: the finding returns at once.
            assertTrue(lint.unhideInsight(lint.hiddenIssues.single()))
            assertTrue(ignoreStore.load().ignores.isEmpty())
            assertTrue(lint.issues.any { it.code == slide2Insight.code && it.slideIndex == 1 })
            assertEquals(1, lint.lastAuditedSlideIndex)
            insightsController.close()
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.assertSettingsHasNoSuppressedSection() {
        assertEquals(
            0,
            onAllNodesWithTag("ciacola-insights-suppressed-toggle", useUnmergedTree = true).fetchSemanticsNodes().size,
        )
        assertEquals(0, onAllNodesWithTag("ciacola-suppressed-list", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(
            0,
            onAllNodesWithText("Suppressed", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size,
        )
    }

    @Test
    fun `prepareIssueReviewPayload returns null for skipped slides instead of substituting another slide`() {
        val base = testDoc()
        val skippedDoc = base.copy(
            slides = base.slides.mapIndexed { idx, s -> if (idx == 1) s.copy(skipped = true) else s },
        )
        val skippedIssue = DocumentLintIssue(
            id = "i-skipped",
            severity = LintSeverity.Error,
            source = DocumentLintSource.StaticContrast,
            code = "MISSING_IMAGE",
            title = "Missing image",
            detail = "Missing image on skipped slide",
            slideIndex = 1,
            slideId = skippedDoc.slides[1].id,
        )
        assertNull(prepareIssueReviewPayload(skippedIssue, skippedDoc, activeThemeName = "dark"))
    }
}

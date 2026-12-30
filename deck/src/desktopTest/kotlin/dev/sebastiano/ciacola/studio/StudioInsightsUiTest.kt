package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.BeatSpec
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
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.insights.AveragedAnswer
import dev.sebastiano.ciacola.inspector.insights.InsightsConfig
import dev.sebastiano.ciacola.inspector.insights.InsightsCommandOutput
import dev.sebastiano.ciacola.inspector.insights.InsightsConfigStore
import dev.sebastiano.ciacola.inspector.insights.InsightsCredentialResolver
import dev.sebastiano.ciacola.inspector.insights.InsightsHttpTextResponse
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.insights.InsightsLogger
import dev.sebastiano.ciacola.inspector.insights.InsightsModelLister
import dev.sebastiano.ciacola.inspector.insights.InsightsTestConnectionState
import dev.sebastiano.ciacola.inspector.insights.InsightsVerdictCache
import dev.sebastiano.ciacola.inspector.insights.SlideInsightCheckIds
import dev.sebastiano.ciacola.inspector.insights.StudioInsightsController
import dev.sebastiano.ciacola.inspector.insights.SystemOneDecisionClient
import dev.sebastiano.ciacola.inspector.insights.SystemOneInsightsEvaluator
import dev.sebastiano.ciacola.inspector.insights.SystemOneQuestion
import dev.sebastiano.ciacola.inspector.insights.SystemOneRequest
import dev.sebastiano.ciacola.inspector.insights.SystemOneResponse
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.LintAuditScope
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.decorateInTheme
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import dev.sebastiano.ciacola.inspector.insights.InsightsProviderKind
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys

@OptIn(ExperimentalTestApi::class, ExperimentalPathApi::class)
class StudioInsightsUiTest {

    /**
     * Waits for the slide check the Issues dock starts when it opens. Its result changes the Issues
     * entry and moves the Insights options chevron, so a click on the chevron must not start while it
     * runs: the chevron could move between the click's press and its release.
     */
    private fun ComposeUiTest.waitForTheDockSlideCheck(lint: DocumentDeckLintController) {
        waitUntil(timeoutMillis = 10_000L) { lint.auditScope != LintAuditScope.None && !lint.isAuditing }
        waitForIdle()
    }

    private fun testPaths(root: Path): CiacolaAppPaths = CiacolaAppPaths(
        configDir = root.resolve("config"),
        cacheDir = root.resolve("cache"),
        logDir = root.resolve("logs"),
        dataDir = root.resolve("data"),
    )

    private fun sampleDeck(): DeckDocument = DeckDocument(
        id = "insights-ui-test",
        title = "Insights UI Test",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Slide 1",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "n-eyebrow",
                        frame = FrameSpec(x = 80.0, y = 40.0, w = 420.0, h = 44.0),
                        text = TextPayload(value = RichTextValue.Plain("01 / STEP 1"), style = "eyebrow"),
                    ),
                    NodeSpec(
                        id = "n-body",
                        frame = FrameSpec(x = 80.0, y = 140.0, w = 900.0, h = 120.0),
                        text = TextPayload(value = RichTextValue.Plain("Concrete technical point"), style = "body"),
                    ),
                ),
            ),
        ),
    )

    private class ScriptedDecisionClient(
        private val passCalibration: Boolean = true,
        private val throwError: Throwable? = null,
        private val gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null,
        private val failCheckIds: Set<String> = emptySet(),
    ) : SystemOneDecisionClient {
        private val battery = dev.sebastiano.ciacola.inspector.insights.SlideCalibrationBatteryLoader.loadBundled()

        override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse =
            error("Unused")

        override suspend fun askAveraged(
            config: InsightsConfig,
            state: JsonElement,
            questionId: String,
            question: SystemOneQuestion,
            samples: Int,
        ): AveragedAnswer {
            gate?.await()
            throwError?.let { throw it }
            val check = battery.checkById(questionId)
            val matchedCalItem = if (check != null) {
                battery.items.firstOrNull { item ->
                    item.checkId == questionId && item.toInput().toStateJson(check.inputKind) == state
                }
            } else {
                null
            }
            val prob = when {
                check != null && matchedCalItem != null -> {
                    val wantProblem = (matchedCalItem.expected == dev.sebastiano.ciacola.inspector.insights.Verdict.Fail) == passCalibration
                    val rawTrue = wantProblem == check.problemWhenTrue
                    if (rawTrue) 0.92 else 0.08
                }
                questionId in failCheckIds -> {
                    val problemWhenTrue = check?.problemWhenTrue ?: true
                    if (problemWhenTrue) 0.92 else 0.08
                }
                else -> 0.10
            }
            return AveragedAnswer.Noul(questionId, prob, List(samples) { prob }, listOf(config.model.ifBlank { "clef-flash" }))
        }

        override fun close() = Unit
    }

    @Test
    fun hectorIconMappingAndHiddenBadgeCountRespectInsightsState() = runComposeUiTest {
        assertEquals(AllIconsKeys.Ide.HectorOff, hectorIconFor(InsightsLevel.Off))
        assertEquals(AllIconsKeys.Ide.HectorSyntax, hectorIconFor(InsightsLevel.Structure))
        assertEquals(AllIconsKeys.Ide.HectorOn, hectorIconFor(InsightsLevel.All))
        assertEquals("5 · 2", formatIssuesBadge(5, 2))
        assertEquals("5 · 2 · 4", formatIssuesBadge(5, 2, insightCount = 4))

        var level by mutableStateOf(InsightsLevel.Off)
        var audited by mutableStateOf(true)
        var insightCount by mutableStateOf(4)

        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1200.dp, 60.dp)) {
                    StudioAppBar(
                        model = StudioAppBarModel(
                            breadcrumb = "Slide 1 of 10",
                            mode = StudioMode.Edit,
                            canUndo = false,
                            canRedo = false,
                            saveState = StudioSaveState.Saved,
                            themeOpen = false,
                            issuesOpen = false,
                            timelineOpen = false,
                            presenterOpen = false,
                            errorCount = 2,
                            warningCount = 3,
                            issuesAudited = audited,
                            insightsLevel = level,
                            insightCount = insightCount,
                        ),
                        actions = StudioAppBarActions(
                            onSelectMode = {},
                            onUndo = {},
                            onRedo = {},
                            onToggleTheme = {},
                            onToggleIssues = {},
                            onToggleTimeline = {},
                            onTogglePresenter = {},
                        ),
                        deckSwitcher = { Text("Foundation", Modifier.testTag("fake-deck")) },
                    )
                }
            }
        }
        waitForIdle()

        // HectorOff -> Insights segment hidden in Issues badge even when insightCount > 0 and audited.
        onNodeWithTag("ciacola-app-bar-insights-menu").assertIsDisplayed()
        onNodeWithTag("ciacola-app-bar-issues-errors", useUnmergedTree = true).assertTextEquals("2")
        onNodeWithTag("ciacola-app-bar-issues-warnings", useUnmergedTree = true).assertTextEquals("3")
        onNodeWithTag("ciacola-app-bar-issues-insights", useUnmergedTree = true).assertDoesNotExist()

        // Unchecked -> the badge shows the noun `Issues` and hides Insights even when Structure is selected.
        runOnIdle {
            level = InsightsLevel.Structure
            audited = false
        }
        waitForIdle()
        onNodeWithTag("ciacola-app-bar-issues-unchecked", useUnmergedTree = true).assertTextEquals("Issues")
        onNodeWithTag("ciacola-app-bar-issues-insights", useUnmergedTree = true).assertDoesNotExist()

        // Active + checked -> shows `· ⓘ 4` cleanly; stays inside 1200dp and 640dp narrow widths.
        runOnIdle { audited = true }
        waitForIdle()
        onNodeWithTag("ciacola-app-bar-issues-insights", useUnmergedTree = true).assertTextEquals("4")
        val bar = onNodeWithTag("ciacola-studio-app-bar").getBoundsInRoot()
        val hector = onNodeWithTag("ciacola-app-bar-insights-menu").getBoundsInRoot()
        val issues = onNodeWithTag("ciacola-app-bar-issues").getBoundsInRoot()
        assertTrue(issues.right <= hector.left + 1.dp, "the Insights options sit directly after the Issues badge ($hector vs $issues)")
        assertTrue(issues.right <= bar.right)
    }

    @Test
    fun appBar640dpKeepsHectorAndInsightsBadgeInsideBounds() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(640.dp, 60.dp)) {
                    StudioAppBar(
                        model = StudioAppBarModel(
                            breadcrumb = "Slide 3 of 45 · \u201CLive SkSL Shaders\u201D",
                            mode = StudioMode.Edit,
                            canUndo = false,
                            canRedo = false,
                            saveState = StudioSaveState.Saved,
                            themeOpen = false,
                            issuesOpen = false,
                            timelineOpen = true,
                            presenterOpen = false,
                            errorCount = 2,
                            warningCount = 7,
                            issuesAudited = true,
                            insightsLevel = InsightsLevel.All,
                            insightCount = 4,
                        ),
                        actions = StudioAppBarActions({}, {}, {}, {}, {}, {}, {}),
                        deckSwitcher = { Text("Shaders Quickie") },
                    )
                }
            }
        }
        waitForIdle()
        val bar = onNodeWithTag("ciacola-studio-app-bar").getBoundsInRoot()
        val mode = onNodeWithTag("ciacola-app-bar-mode").getBoundsInRoot()
        val hector = onNodeWithTag("ciacola-app-bar-insights-menu").getBoundsInRoot()
        val issues = onNodeWithTag("ciacola-app-bar-issues").getBoundsInRoot()
        // At 640dp Timeline may move into `⋯`; when it stays on the bar it sits after the Issues entry.
        val timeline = if (onAllNodesWithTag("ciacola-app-bar-timeline").fetchSemanticsNodes().isEmpty()) null
        else onNodeWithTag("ciacola-app-bar-timeline").getBoundsInRoot()
        val overflow = onNodeWithTag("ciacola-app-bar-overflow").getBoundsInRoot()
        assertTrue(hector.left >= mode.right, "Hector must not collide with mode control ($hector vs $mode)")
        assertTrue(issues.left >= mode.right, "Issues badge must not collide with mode control ($issues vs $mode)")
        assertTrue(hector.left >= issues.right - 1.dp, "the Insights options sit to the right of the Issues badge")
        if (timeline != null) assertTrue(timeline.left >= hector.right - 1.dp)
        assertTrue(overflow.right <= bar.right, "Overflow must remain unclipped at 640dp ($overflow vs $bar)")
        // Short of room, the badge shows the most severe kind's icon alone; its name still gives every count.
        onNodeWithTag("ciacola-app-bar-issues-errors-icon", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-app-bar-issues-insights", useUnmergedTree = true).assertDoesNotExist()
        val name = onNodeWithTag("ciacola-app-bar-issues").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        assertTrue("4 insights" in name, name)
    }

    @Test
    fun appBar1280dpAnd1380dpKeepPresenterAndInsightsBadgeUnclipped() = runComposeUiTest {
        var widthDp by mutableStateOf(1280)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(widthDp.dp, 60.dp)) {
                    StudioAppBar(
                        model = StudioAppBarModel(
                            breadcrumb = "Slide 3 of 45 · \u201CLive SkSL Shaders\u201D · Build Step 1 of 2",
                            mode = StudioMode.Edit,
                            canUndo = true,
                            canRedo = false,
                            saveState = StudioSaveState.Saved,
                            themeOpen = false,
                            issuesOpen = false,
                            timelineOpen = true,
                            presenterOpen = false,
                            errorCount = 2,
                            warningCount = 7,
                            issuesAudited = true,
                            insightsLevel = InsightsLevel.All,
                            insightCount = 4,
                        ),
                        actions = StudioAppBarActions({}, {}, {}, {}, {}, {}, {}),
                        deckSwitcher = { Text("Shaders Quickie") },
                    )
                }
            }
        }
        for (w in listOf(1280, 1380)) {
            runOnIdle { widthDp = w }
            waitForIdle()
            val bar = onNodeWithTag("ciacola-studio-app-bar").getBoundsInRoot()
            val mode = onNodeWithTag("ciacola-app-bar-mode").getBoundsInRoot()
            val hector = onNodeWithTag("ciacola-app-bar-insights-menu").getBoundsInRoot()
            val presenter = onNodeWithTag("ciacola-app-bar-presenter").getBoundsInRoot()
            assertTrue(hector.left >= mode.right, "Hector overlaps mode at ${w}dp ($hector vs $mode)")
            assertTrue(presenter.right <= bar.right, "Presenter clipped at ${w}dp ($presenter vs $bar)")
        }
    }

    @Test
    fun hectorPopupInteractionsLevelSelectionAndEscapeRestoreStageFocus() = runComposeUiTest {
        val temp = Files.createTempDirectory("ciacola-hector-popup-")
        try {
            val paths = testPaths(temp)
            val store = DeckDocumentStore(sampleDeck(), initialLoad = DeckLoadState.Loaded)
            val lint = DocumentDeckLintController(store)
            val controller = StudioInsightsController(lintController = lint, appPaths = paths)
            lateinit var workspace: StudioWorkspaceController
            val stageFocus = FocusRequester()

            // A shortcut host, as in a window: the App Bar's groups claim their keys through it.
            setKeymapContent {
                val scope = rememberCoroutineScope()
                val timeline = remember { DocumentTimelineController(store) }
                val element = remember { DocumentElementInspectorController(store) }
                val theme = remember { DocumentThemeInspectorController(store) }
                workspace = remember {
                    StudioWorkspaceController(store, timeline, element, theme, lint).apply {
                        insightsController = controller
                        onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } }
                    }
                }
                val shell = rememberStudioShellWindow(
                    workspace = workspace,
                    appBar = {
                        StudioAppBarHost(
                            workspace = workspace,
                            breadcrumb = "Slide 1 of 1",
                            presenterOpen = false,
                            onTogglePresenter = {},
                            insightsScope = scope,
                            deckSwitcher = {},
                        )
                    },
                    themeSheet = {},
                    insightsSheet = {
                        StudioInsightsSettingsDialog(
                            controller = controller,
                            scope = scope,
                            onClose = { workspace.closeInsightsSettings() },
                        )
                    },
                )
                CompositionLocalProvider(
                    LocalOverviewOpen provides false,
                    LocalPresentingFullscreen provides false,
                    LocalStudioSettingsDialogsDrawInline provides true,
                ) {
                    CiacolaJewelTheme(isDark = true) {
                        Box(Modifier.size(1200.dp, 720.dp)) {
                            shell.decorator.decorateInTheme(isDark = true) {
                                Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag("stage"))
                            }
                        }
                    }
                }
            }
            waitForIdle()
            runOnIdle { stageFocus.requestFocus() }
            waitForIdle()

            // Open Hector popup from keyboard and switch Off -> Structure -> All.
            onNodeWithTag("ciacola-app-bar-insights-menu").performClick()
            waitForIdle()
            onNodeWithTag("ciacola-hector-popup").assertIsDisplayed()
            // A pointer-opened popup owns keyboard focus straight away, so its first Esc closes it.
            onNodeWithTag("ciacola-hector-popup").assertIsFocused()
            onNodeWithTag("ciacola-hector-no-model-row").assertDoesNotExist()

            onNodeWithTag("ciacola-hector-level-structure", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(InsightsLevel.Structure, controller.level)
            onNodeWithTag("ciacola-hector-no-model-row").assertDoesNotExist()
            // Turning Insights on checks the deck in the background. While the popup is open, the
            // App Bar keeps its layout and the Issues entry keeps showing "Issues"; its result shows
            // once the popup closes. Wait for the check before the chevron is clicked again.
            waitUntil(timeoutMillis = 10_000) { lint.auditScope != LintAuditScope.None && !lint.isAuditing }
            waitForIdle()
            onNodeWithTag("ciacola-app-bar-issues-unchecked", useUnmergedTree = true).assertExists()

            onNodeWithTag("ciacola-hector-level-all", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(InsightsLevel.All, controller.level)
            onNodeWithTag("ciacola-hector-no-model-row").assertIsDisplayed()
            onNodeWithTag("ciacola-hector-inline-configure").assertIsDisplayed()
            val clipped = clippedTextOnScreen()
            assertTrue(clipped.isEmpty(), "Insights popup text drawn cut off:\n" + clipped.joinToString("\n"))

            // Esc closes the popup and restores focus to stage without closing the shell.
            onNodeWithTag("ciacola-hector-popup").performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            onNodeWithTag("ciacola-hector-popup").assertDoesNotExist()
            onNodeWithTag("stage").assertIsFocused()
            // Closed, the App Bar shows the check's result.
            onNodeWithTag("ciacola-app-bar-issues-unchecked", useUnmergedTree = true).assertDoesNotExist()

            // Reopen and click Show in Issues.
            onNodeWithTag("ciacola-app-bar-insights-menu").performClick()
            waitForIdle()
            onNodeWithTag("ciacola-hector-show-issues").performClick()
            waitForIdle()
            assertTrue(workspace.issuesDockOpen)
            onNodeWithTag("ciacola-hector-popup").assertDoesNotExist()

            // Keyboard: Tab reaches the Jewel segmented control, ←/← steps All -> Structure -> Off,
            // and Esc returns focus to stage cleanly.
            // The chevron is an item of the App Bar's actions group (#240).
            highlightAppBarItem(AppBarItem.InsightsOptions.label)
            onNodeWithTag("ciacola-app-bar-right").performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            onNodeWithTag("ciacola-hector-popup").assertIsDisplayed()
            onNodeWithTag("ciacola-hector-popup").assertIsFocused()
            onNodeWithTag("ciacola-hector-popup").performKeyInput { pressKey(Key.Tab) }
            waitForIdle()
            onNode(isFocused() and hasAnyAncestor(hasTestTag("ciacola-hector-level-control")))
                .performKeyInput { pressKey(Key.DirectionLeft) }
            waitForIdle()
            assertEquals(InsightsLevel.Structure, controller.level)
            onNode(isFocused() and hasAnyAncestor(hasTestTag("ciacola-hector-level-control")))
                .performKeyInput { pressKey(Key.DirectionLeft) }
            waitForIdle()
            assertEquals(InsightsLevel.Off, controller.level)
            onNodeWithTag("ciacola-hector-popup").performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            onNodeWithTag("ciacola-hector-popup").assertDoesNotExist()
            onNodeWithTag("stage").assertIsFocused()
            // The Issues entry keeps its counts while the popup is open; closed, it drops the insights.
            onNodeWithTag("ciacola-app-bar-issues-insights", useUnmergedTree = true).assertDoesNotExist()

            // Verify Check this slide via split button dropdown triggers check action.
            onNodeWithTag("ciacola-app-bar-insights-menu").performClick()
            waitForIdle()
            onNodeWithTag("Jewel.SplitButton.SecondaryAction", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("ciacola-hector-check-slide", useUnmergedTree = true).assertIsDisplayed().performClick()
            waitForIdle()
            onNodeWithTag("ciacola-hector-popup").assertDoesNotExist()
            onNodeWithTag("stage").assertIsFocused()
            // The slide check runs in the background and moves the chevron when it finishes.
            waitUntil(timeoutMillis = 10_000L) { !lint.isAuditing && !controller.isRunningCopyInsights }
            waitForIdle()

            // Reopen and click inline Configure… -> opens the Insights Settings dialog, which takes focus.
            onNodeWithTag("ciacola-app-bar-insights-menu").performClick()
            waitForIdle()
            onNodeWithTag("ciacola-hector-level-all", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("ciacola-hector-inline-configure").performClick()
            waitForIdle()
            assertTrue(workspace.insightsSettingsOpen)
            onNodeWithTag(StudioSettingsDialogTags.INSIGHTS).assertIsDisplayed()
            onNodeWithTag("ciacola-hector-popup").assertDoesNotExist()
            mainClock.advanceTimeBy(500)
            waitForIdle()
            onNode(isFocused() and hasAnyAncestor(hasTestTag(StudioSettingsDialogTags.INSIGHTS)), useUnmergedTree = true)
                .assertExists("a control in the dialog takes focus")

            // Esc outside a focused text field closes the Insights Settings dialog cleanly.
            onNodeWithTag(StudioSettingsDialogTags.INSIGHTS).performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            assertFalse(workspace.insightsSettingsOpen)
            onNodeWithTag(StudioSettingsDialogTags.INSIGHTS).assertDoesNotExist()

            // So does its Close button.
            runOnIdle { workspace.openInsightsSettings() }
            waitForIdle()
            onNodeWithTag(StudioSettingsDialogTags.INSIGHTS_CLOSE).performClick()
            waitForIdle()
            assertFalse(workspace.insightsSettingsOpen)
            onNodeWithTag(StudioSettingsDialogTags.INSIGHTS).assertDoesNotExist()

            // Esc with a text field focused still reaches the dialog and closes it.
            runOnIdle { workspace.openInsightsSettings() }
            waitForIdle()
            onNodeWithTag("ciacola-insights-model-field").performClick()
            waitForIdle()
            onNodeWithTag("ciacola-insights-model-field").performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            assertFalse(workspace.insightsSettingsOpen, "Esc in a focused field closes the dialog")

            controller.close()
            lint.close()
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun endpointDraftErrorFlagsOnlyUrlsTheClientWouldReject() {
        val provider = InsightsProviderKind.entries.first()
        assertNull(insightsEndpointDraftError(provider, ""))
        assertNull(insightsEndpointDraftError(provider, "http://127.0.0.1:8080/v1/systemone"))
        assertNull(insightsEndpointDraftError(provider, "https://api.example.com/v1"))
        assertNotNull(insightsEndpointDraftError(provider, "127.0.0.1:8080"))
        assertNotNull(insightsEndpointDraftError(provider, "ftp://example.com"))
        assertNotNull(insightsEndpointDraftError(provider, "https://"))
    }

    @Test
    fun settingsPageFlagsAnInvalidEndpointWhileTyping() = runComposeUiTest {
        val temp = Files.createTempDirectory("ciacola-settings-endpoint-")
        try {
            val paths = testPaths(temp)
            val store = DeckDocumentStore(sampleDeck(), initialLoad = DeckLoadState.Loaded)
            val lint = DocumentDeckLintController(store)
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                modelLister = InsightsModelLister(
                    credentialResolver = InsightsCredentialResolver(
                        env = { null },
                        commandRunner = { _, _ -> InsightsCommandOutput(0, "test-token", "") },
                    ),
                    transport = { _, _, _ -> InsightsHttpTextResponse(404, "") },
                ),
            )
            setContent {
                val scope = rememberCoroutineScope()
                CiacolaJewelTheme(isDark = false) {
                    Box(Modifier.size(440.dp, 680.dp)) {
                        InsightsSettingsPage(controller = controller, scope = scope)
                    }
                }
            }
            waitForIdle()

            // The error shows as the author types, before Test Connection is ever pressed (#221).
            onNodeWithTag("ciacola-insights-endpoint-field").performClick()
            onNodeWithTag("ciacola-insights-endpoint-field").performTextReplacement("127.0.0.1:8080")
            waitForIdle()
            onNodeWithTag("ciacola-insights-endpoint-error").assertExists()

            onNodeWithTag("ciacola-insights-endpoint-field").performTextReplacement("http://127.0.0.1:8080/v1")
            waitForIdle()
            onNodeWithTag("ciacola-insights-endpoint-error").assertDoesNotExist()
            lint.close()
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun settingsPagePersistsFieldsToInsightsJsonAndDisplaysTestConnectionResults() = runComposeUiTest {
        val temp = Files.createTempDirectory("ciacola-settings-ui-")
        try {
            val paths = testPaths(temp)
            val store = DeckDocumentStore(sampleDeck(), initialLoad = DeckLoadState.Loaded)
            val lint = DocumentDeckLintController(store)
            val tracker = AuthoringTextInputFocusTracker()
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = ScriptedDecisionClient(passCalibration = true),
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
                // Model listing never spawns `op` or touches the network in tests.
                modelLister = InsightsModelLister(
                    credentialResolver = InsightsCredentialResolver(
                        env = { null },
                        commandRunner = { _, _ -> InsightsCommandOutput(0, "test-token", "") },
                    ),
                    transport = { _, _, _ -> InsightsHttpTextResponse(404, "") },
                ),
            )

            setContent {
                val scope = rememberCoroutineScope()
                CompositionLocalProvider(LocalAuthoringTextInputTracker provides tracker) {
                    CiacolaJewelTheme(isDark = false) {
                        Box(Modifier.size(440.dp, 680.dp)) {
                            InsightsSettingsPage(controller = controller, scope = scope)
                        }
                    }
                }
            }
            waitForIdle()

            // Update fields and verify AuthoringTextInputFocusTracker tracks focus on text inputs.
            onNodeWithTag("ciacola-insights-endpoint-field").performClick()
            waitForIdle()
            assertTrue(tracker.hasFocusedTextInput)
            onNodeWithTag("ciacola-insights-endpoint-field")
                .performTextReplacement("http://127.0.0.1:8080/v1/systemone")
            onNodeWithTag("ciacola-insights-model-field").performClick()
            onNodeWithTag("ciacola-insights-model-field").performTextReplacement("clef-test")
            onNodeWithTag("ciacola-insights-apikey-field").performClick()
            onNodeWithTag("ciacola-insights-apikey-field").performTextReplacement("op://Dev/SystemOne/token")

            // Test Connection commits fields, writes insights.json, and renders inline success.
            onNodeWithTag("ciacola-insights-test-connection").performClick()
            waitUntil(timeoutMillis = 5_000) { controller.testConnectionState !is InsightsTestConnectionState.Testing }
            waitForIdle()

            onNodeWithTag("ciacola-insights-test-status")
                .assertTextEquals("Connected — checks are working")
            val reloaded = InsightsConfigStore(paths).load()
            assertEquals("http://127.0.0.1:8080/v1/systemone", reloaded.endpoint)
            assertEquals("clef-test", reloaded.model)
            assertEquals("op://Dev/SystemOne/token", reloaded.apiKey)

            // Expand Advanced -> reveals Samples, Clear Saved Results, and Show logs button.
            onNodeWithTag("ciacola-insights-advanced-body").assertDoesNotExist()
            onNodeWithTag("ciacola-insights-advanced-toggle").performClick()
            waitForIdle()
            onNodeWithTag("ciacola-insights-advanced-body").assertIsDisplayed()
            onNodeWithTag("ciacola-insights-samples-field").assertIsDisplayed()
            onNodeWithTag("ciacola-insights-clear-cache").performClick()
            waitForIdle()
            onNodeWithTag("ciacola-insights-cache-feedback")
                .assertTextEquals("There are no saved results to clear.")
            onNodeWithTag("ciacola-insights-show-logs").assertIsDisplayed()

            controller.close()
            lint.close()
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun presentModeSilentlyPausesAndResumesInsightsWorkWithoutBannerChrome() = runComposeUiTest {
        val temp = Files.createTempDirectory("ciacola-present-ui-")
        try {
            val paths = testPaths(temp)
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            val client = ScriptedDecisionClient(
                passCalibration = true,
                gate = gate,
                failCheckIds = setOf(SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER),
            )
            val store = DeckDocumentStore(
                sampleDeck().copy(
                    slides = listOf(
                        sampleDeck().slides.first().copy(
                            nodes = listOf(
                                NodeSpec(
                                    id = "n-filler",
                                    frame = FrameSpec(x = 80.0, y = 140.0, w = 900.0, h = 120.0),
                                    text = TextPayload(
                                        value = RichTextValue.Plain("Certainly! Here is filler."),
                                        style = "body",
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
                initialLoad = DeckLoadState.Loaded,
            )
            val lint = DocumentDeckLintController(store)
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = client,
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            controller.updateBackendSettings(
                provider = dev.sebastiano.ciacola.inspector.insights.InsightsProviderKind.Local,
                endpoint = dev.sebastiano.ciacola.inspector.insights.DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )
            controller.selectLevel(InsightsLevel.All)
            lateinit var workspace: StudioWorkspaceController

            setContent {
                val appScope = rememberCoroutineScope()
                val timeline = remember { DocumentTimelineController(store) }
                val element = remember { DocumentElementInspectorController(store) }
                val theme = remember { DocumentThemeInspectorController(store) }
                workspace = remember {
                    StudioWorkspaceController(store, timeline, element, theme, lint).apply {
                        insightsController = controller
                    }
                }
                StudioWorkspaceSyncEffects(
                    workspace = workspace,
                    activeSlideId = "s1",
                    activeBeatIndex = 0,
                    activeSceneIndex = 0,
                    lintResumeScope = appScope,
                )
                val shell = rememberStudioShellWindow(
                    workspace = workspace,
                    appBar = {
                        StudioAppBarHost(
                            workspace = workspace,
                            breadcrumb = "Slide 1 of 1",
                            presenterOpen = false,
                            onTogglePresenter = {},
                            insightsScope = appScope,
                            deckSwitcher = { Text("Foundation") },
                        )
                    },
                    themeSheet = {},
                    insightsSheet = {
                        StudioInsightsSettingsDialog(controller, appScope, onClose = { workspace.closeInsightsSettings() })
                    },
                )
                CompositionLocalProvider(
                    LocalOverviewOpen provides false,
                    LocalPresentingFullscreen provides false,
                    LocalStudioSettingsDialogsDrawInline provides true,
                ) {
                    CiacolaJewelTheme(isDark = true) {
                        Box(Modifier.size(1100.dp, 680.dp)) {
                            shell.decorator.decorateInTheme(isDark = true) {
                                Box(Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }
            waitForIdle()

            // Start Check Deck from Hector popup -> copy check waits on gate.
            onNodeWithTag("ciacola-app-bar-insights-menu").performClick()
            waitForIdle()
            onNodeWithTag("ciacola-hector-check-deck").performClick()
            waitForIdle()
            assertTrue(controller.isRunningCopyInsights)

            // Entering Present mode pauses Insights silently with zero error/status banner chrome.
            runOnIdle { workspace.switchMode(StudioMode.Present) }
            waitForIdle()
            assertTrue(controller.isPaused)
            assertFalse(controller.isRunningCopyInsights)
            assertEquals(null, controller.copyInsightsError)

            // Exiting Present mode after gate opens resumes cleanly and surfaces the insight count.
            gate.complete(Unit)
            runOnIdle { workspace.switchMode(StudioMode.Edit) }
            waitUntil(timeoutMillis = 5_000L) {
                !controller.isPaused && !controller.isRunningCopyInsights &&
                    lint.issues.any { it.code == SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER }
            }
            onNodeWithTag("ciacola-app-bar-issues-insights", useUnmergedTree = true).assertIsDisplayed()

            controller.close()
            lint.close()
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun failedCopyCheckSurfacesInHectorPopupIssuesBadgeAndIssuesPanel() = runComposeUiTest {
        val temp = Files.createTempDirectory("ciacola-copy-error-ui-")
        try {
            val paths = testPaths(temp)
            val cleanDoc = DeckDocument(
                id = "copy-error-ui-doc",
                title = "Copy Error UI",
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
                        title = "Slide 1",
                        background = Fill.Solid("background"),
                        beats = listOf(BeatSpec()),
                        nodes = listOf(
                            NodeSpec(
                                id = "n-body",
                                frame = FrameSpec(x = 120.0, y = 140.0, w = 900.0, h = 160.0),
                                text = TextPayload(
                                    value = RichTextValue.Plain("Concrete technical point."),
                                    color = "foreground",
                                    size = 32.0,
                                    style = "body",
                                ),
                            ),
                        ),
                    ),
                ),
            )
            val store = DeckDocumentStore(cleanDoc, initialLoad = DeckLoadState.Loaded)
            val lint = DocumentDeckLintController(store)
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = ScriptedDecisionClient(
                            passCalibration = true,
                            throwError = dev.sebastiano.ciacola.inspector.insights.SystemOneHttpException(
                                401,
                                "Unauthorized",
                            ),
                        ),
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            controller.updateBackendSettings(
                provider = dev.sebastiano.ciacola.inspector.insights.InsightsProviderKind.Local,
                endpoint = dev.sebastiano.ciacola.inspector.insights.DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )
            controller.selectLevel(InsightsLevel.All)
            lateinit var workspace: StudioWorkspaceController

            setContent {
                val scope = rememberCoroutineScope()
                val timeline = remember { DocumentTimelineController(store) }
                val element = remember { DocumentElementInspectorController(store) }
                val theme = remember { DocumentThemeInspectorController(store) }
                workspace = remember {
                    StudioWorkspaceController(store, timeline, element, theme, lint).apply {
                        insightsController = controller
                        issuesDockOpen = true
                    }
                }
                val shell = rememberStudioShellWindow(
                    workspace = workspace,
                    appBar = {
                        StudioAppBarHost(
                            workspace = workspace,
                            breadcrumb = "Slide 1 of 1",
                            presenterOpen = false,
                            onTogglePresenter = {},
                            insightsScope = scope,
                            deckSwitcher = { Text("Foundation") },
                        )
                    },
                    themeSheet = {},
                    insightsSheet = {
                        StudioInsightsSettingsDialog(
                            controller = controller,
                            scope = scope,
                            onClose = { workspace.closeInsightsSettings() },
                        )
                    },
                    issuesDock = {
                        val animatic = dev.bnorm.storyboard.easel.rememberAnimatic {
                            dev.sebastiano.ciacola.document.render.buildDocumentStoryboard(
                                dev.sebastiano.ciacola.document.RenderSession.forStill(store.document),
                            )
                        }
                        StudioIssuesDock(
                            workspace = workspace,
                            animatic = animatic,
                            scope = scope,
                        )
                    },
                )
                CompositionLocalProvider(
                    LocalOverviewOpen provides false,
                    LocalPresentingFullscreen provides false,
                    LocalStudioSettingsDialogsDrawInline provides true,
                ) {
                    CiacolaJewelTheme(isDark = true) {
                        Box(Modifier.size(1100.dp, 720.dp)) {
                            shell.decorator.decorateInTheme(isDark = true) {
                                Box(Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }
            waitForIdle()
            waitForTheDockSlideCheck(lint)

            // Trigger Check Deck from Hector popup -> copy check fails with HTTP 401.
            onNodeWithTag("ciacola-app-bar-insights-menu").performClick()
            waitForIdle()
            onNodeWithTag("ciacola-hector-check-deck").performClick()
            waitUntil(timeoutMillis = 5_000L) {
                !controller.isRunningCopyInsights && controller.copyInsightsError != null && !lint.isAuditing
            }
            waitForIdle()

            assertTrue(lint.issues.isEmpty(), "Expected no structural or copy issues, got: ${lint.issues}")
            // App Bar badge shows error indicator instead of a clean `0`.
            onNodeWithTag("ciacola-app-bar-issues-insights", useUnmergedTree = true).assertTextEquals("0!")

            // Issues panel shows the copy check failure inline and does not claim "No issues found".
            onNodeWithTag("ciacola-doc-lint-copy-error", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("ciacola-doc-lint-empty-title", useUnmergedTree = true)
                .assertTextEquals("Copy check did not complete")

            // Reopening Hector popup surfaces the concise error row with a working Configure… link.
            onNodeWithTag("ciacola-app-bar-insights-menu").performClick()
            waitForIdle()
            onNodeWithTag("ciacola-hector-copy-error-row", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("ciacola-hector-error-configure", useUnmergedTree = true).performClick()
            waitForIdle()
            assertTrue(workspace.insightsSettingsOpen)
            onNodeWithTag(StudioSettingsDialogTags.INSIGHTS).assertIsDisplayed()

            controller.close()
            lint.close()
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun issuesToolbarCancelStopsBothStructuralAuditAndCopyCheck() = runComposeUiTest {
        val temp = Files.createTempDirectory("ciacola-issues-cancel-ui-")
        try {
            val paths = testPaths(temp)
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            val store = DeckDocumentStore(
                sampleDeck().copy(
                    slides = listOf(
                        sampleDeck().slides.first().copy(
                            nodes = listOf(
                                NodeSpec(
                                    id = "n-filler",
                                    frame = FrameSpec(x = 80.0, y = 140.0, w = 900.0, h = 120.0),
                                    text = TextPayload(
                                        value = RichTextValue.Plain("Certainly! Here is filler."),
                                        style = "body",
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
                initialLoad = DeckLoadState.Loaded,
            )
            val lint = DocumentDeckLintController(store)
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = ScriptedDecisionClient(
                            passCalibration = true,
                            gate = gate,
                            failCheckIds = setOf(SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER),
                        ),
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            controller.updateBackendSettings(
                provider = dev.sebastiano.ciacola.inspector.insights.InsightsProviderKind.Local,
                endpoint = dev.sebastiano.ciacola.inspector.insights.DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )
            controller.selectLevel(InsightsLevel.All)
            lateinit var workspace: StudioWorkspaceController

            setContent {
                val scope = rememberCoroutineScope()
                val timeline = remember { DocumentTimelineController(store) }
                val element = remember { DocumentElementInspectorController(store) }
                val theme = remember { DocumentThemeInspectorController(store) }
                workspace = remember {
                    StudioWorkspaceController(store, timeline, element, theme, lint).apply {
                        insightsController = controller
                        issuesDockOpen = true
                    }
                }
                val animatic = dev.bnorm.storyboard.easel.rememberAnimatic {
                    dev.sebastiano.ciacola.document.render.buildDocumentStoryboard(
                        dev.sebastiano.ciacola.document.RenderSession.forStill(store.document),
                    )
                }
                val shell = rememberStudioShellWindow(
                    workspace = workspace,
                    appBar = {
                        StudioAppBarHost(
                            workspace = workspace,
                            breadcrumb = "Slide 1 of 1",
                            presenterOpen = false,
                            onTogglePresenter = {},
                            insightsScope = scope,
                            deckSwitcher = { Text("Foundation") },
                        )
                    },
                    themeSheet = {},
                    issuesDock = {
                        StudioIssuesDock(
                            workspace = workspace,
                            animatic = animatic,
                            scope = scope,
                        )
                    },
                )
                CompositionLocalProvider(
                    LocalOverviewOpen provides false,
                    LocalPresentingFullscreen provides false,
                    LocalStudioSettingsDialogsDrawInline provides true,
                ) {
                    CiacolaJewelTheme(isDark = true) {
                        Box(Modifier.size(1100.dp, 720.dp)) {
                            shell.decorator.decorateInTheme(isDark = true) {
                                Box(Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }
            waitForIdle()
            waitForTheDockSlideCheck(lint)

            // Start combined check from Hector popup -> copy check waits on gate.
            onNodeWithTag("ciacola-app-bar-insights-menu").performClick()
            waitForIdle()
            onNodeWithTag("ciacola-hector-check-deck").performClick()
            waitUntil(timeoutMillis = 5_000L) { controller.isRunningCopyInsights }
            waitForIdle()

            // Issues panel toolbar surfaces Cancel while copy check is active and stops it on click.
            onNodeWithTag("ciacola-doc-lint-audit-all", useUnmergedTree = true).assertIsDisplayed().performClick()
            waitUntil(timeoutMillis = 5_000L) { !controller.isRunningCopyInsights && !lint.isAuditing }
            gate.complete(Unit)
            waitForIdle()

            assertFalse(controller.isRunningCopyInsights)
            assertFalse(lint.isAuditing)
            assertTrue(
                lint.issues.none {
                    it.source == dev.sebastiano.ciacola.inspector.lint.DocumentLintSource.CopyInsight
                },
            )

            controller.close()
            lint.close()
        } finally {
            temp.deleteRecursively()
        }
    }
}

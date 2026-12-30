package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.bnorm.storyboard.text.Text
import dev.sebastiano.ciacola.DeckTextRendererProvider
import dev.sebastiano.ciacola.buildPdfExportStoryboard
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenCodeReloads
import dev.sebastiano.ciacola.document.SpecimenFailure
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.document.render.DefaultMagicTextV2Renderer
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Hot-reload status, problem banner, and specimen refresh in the Studio surfaces. */
@OptIn(ExperimentalTestApi::class)
class StudioHotReloadTest {

    @AfterTest
    fun reset() {
        SpecimenCodeReloads.resetForTesting()
    }

    @Test
    fun supervisorMovesThroughReloadStatesAndClearsStaleProblems() {
        var now = 1_000L
        val supervisor = HotReloadSupervisor(clock = { now })
        assertEquals(HotReloadStatus.Idle, supervisor.status)

        supervisor.onBuildStarted()
        assertEquals(HotReloadStatus.Reloading, supervisor.status)
        supervisor.onBuildFinished()
        assertEquals(HotReloadStatus.Idle, supervisor.status, "a build without a reload request changes nothing")

        supervisor.onBuildStarted()
        supervisor.onReloadRequested()
        supervisor.onBuildFinished()
        assertEquals(HotReloadStatus.Reloading, supervisor.status)
        now = 2_000L
        supervisor.onCodeReloaded()
        assertEquals(HotReloadStatus.Reloaded(atMillis = 2_000L, count = 1), supervisor.status)

        supervisor.onSpecimenFailed(SpecimenFailure("demo.card", 1, IllegalStateException("boom")))
        assertEquals(HotReloadProblem.Kind.Specimen, supervisor.problem?.kind)
        assertEquals("IllegalStateException", supervisor.problem?.exceptionType)
        assertTrue(supervisor.problem!!.source.startsWith("specimen demo.card"))

        supervisor.onReloadFailed("java.lang.UnsupportedOperationException: schema change", stackTrace = null)
        assertEquals(HotReloadStatus.Failed("java.lang.UnsupportedOperationException: schema change"), supervisor.status)
        assertEquals(HotReloadProblem.Kind.Reload, supervisor.problem?.kind)
        assertEquals("UnsupportedOperationException", supervisor.problem?.exceptionType)

        supervisor.onCodeReloaded()
        assertEquals(2, (supervisor.status as HotReloadStatus.Reloaded).count)
        assertNull(supervisor.problem, "new code replaces a failed reload")

        supervisor.onCompositionError(NoSuchMethodError("lambda\$0"))
        supervisor.onCodeReloaded()
        assertEquals(HotReloadProblem.Kind.Composition, supervisor.problem?.kind, "a stuck window needs Retry or Restart")
        supervisor.dismissProblem()
        assertNull(supervisor.problem)

        supervisor.onBuildFailed(":deck:compileKotlinDesktop", listOf("e: Unresolved reference"))
        assertEquals(HotReloadStatus.Failed("Build failed: :deck:compileKotlinDesktop"), supervisor.status)
        assertEquals("BuildFailure", supervisor.problem?.exceptionType)
    }

    @Test
    fun aDismissedCompositionErrorStaysClosedWhileItPersistsAndAChangedOneShowsAgain() = runComposeUiTest {
        val supervisor = HotReloadSupervisor()
        var error: Throwable? = IllegalStateException("first")
        val poller = CompositionErrorPoller(supervisor, currentError = { error }, recoverSpecimens = { false })
        mainClock.autoAdvance = false
        setContent {
            CiacolaJewelTheme(isDark = true) {
                HotReloadCompositionWatchdog(poller, pollMillis = 500L)
                Box(Modifier.size(900.dp, 300.dp)) {
                    // The same reads as the in-window decorator and the separate problem window.
                    supervisor.problem?.let { problem ->
                        HotReloadProblemBanner(problem, "", onRetry = {}, onRestart = {}, onDismiss = supervisor::dismissProblem)
                    }
                }
            }
        }
        fun banners() = onAllNodesWithTag(HotReloadUiTestTags.BANNER).fetchSemanticsNodes().size

        mainClock.advanceTimeBy(1_100L)
        onNodeWithText("Studio stopped updating: IllegalStateException").assertIsDisplayed()

        onNodeWithContentDescription("Dismiss").performClick()
        mainClock.advanceTimeBy(5_000L) // Ten polls with the same error still in the recomposer.
        assertEquals(0, banners(), "a dismissed error must not reopen the banner")
        assertNull(supervisor.problem, "nor the problem window, which reads the same problem")

        error = IllegalStateException("second")
        mainClock.advanceTimeBy(1_100L)
        assertEquals(1, banners(), "a changed error shows again")

        error = null
        mainClock.advanceTimeBy(600L)
        assertEquals(0, banners(), "the problem closes once its error clears")
    }

    @Test
    fun openingAndDismissingTheBannerKeepsTheStudioContentAlive() = runComposeUiTest {
        val supervisor = HotReloadSupervisor()
        var presenting by mutableStateOf(false)
        var creations = 0
        var disposals = 0
        setContent {
            CiacolaJewelTheme(isDark = true) {
                val window = rememberHotReloadProblemWindow(supervisor, { presenting }, onRetry = {}, onRestart = {})
                Box(Modifier.size(900.dp, 500.dp)) {
                    window.decorator.decorate {
                        val instance = remember { ++creations }
                        DisposableEffect(Unit) { onDispose { disposals++ } }
                        Text("Studio content $instance")
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithText("Studio content 1").assertIsDisplayed()

        supervisor.onBuildFailed(":deck:compileKotlinDesktop", listOf("e: Unresolved reference"))
        waitForIdle()
        onNodeWithTag(HotReloadUiTestTags.BANNER).assertIsDisplayed()
        presenting = true
        waitForIdle()
        assertEquals(0, onAllNodesWithTag(HotReloadUiTestTags.BANNER).fetchSemanticsNodes().size, "presenting hides it")
        presenting = false
        waitForIdle()
        onNodeWithContentDescription("Dismiss").performClick()
        waitForIdle()
        assertEquals(0, onAllNodesWithTag(HotReloadUiTestTags.BANNER).fetchSemanticsNodes().size)

        onNodeWithText("Studio content 1").assertIsDisplayed()
        assertEquals(1, creations, "the content keeps its remembered state")
        assertEquals(0, disposals, "the content is never disposed")
    }

    @Test
    fun retryShowsAnErrorAgainWhenItPersists() {
        val supervisor = HotReloadSupervisor()
        val error = IllegalStateException("stuck")
        val poller = CompositionErrorPoller(supervisor, currentError = { error }, recoverSpecimens = { false })
        repeat(2) { poller.poll() }
        assertEquals(HotReloadProblem.Kind.Composition, supervisor.problem?.kind)

        supervisor.dismissProblem()
        repeat(10) { poller.poll() }
        assertNull(supervisor.problem)

        supervisor.onRetry()
        assertNull(supervisor.problem, "Retry closes the problem while it runs")
        repeat(2) { poller.poll() }
        assertEquals(HotReloadProblem.Kind.Composition, supervisor.problem?.kind, "a Retry that did not help must say so")
    }

    @Test
    fun aFailedBuildDoesNotReplaceTheProblemOfAStuckWindow() {
        val supervisor = HotReloadSupervisor()
        var error: Throwable? = IllegalStateException("stuck")
        val poller = CompositionErrorPoller(supervisor, currentError = { error }, recoverSpecimens = { false })
        repeat(2) { poller.poll() }
        val stuck = supervisor.problem
        assertEquals(HotReloadProblem.Kind.Composition, stuck?.kind)

        // The author tries a fix, and it does not compile. The window is still stuck.
        fun failBuild() {
            supervisor.onBuildStarted()
            supervisor.onBuildFailed(":deck:compileKotlinDesktop", listOf("e: Unresolved reference"))
            supervisor.onBuildFinished()
            repeat(2) { poller.poll() }
        }
        failBuild()
        assertEquals(stuck, supervisor.problem, "only this problem has a window that offers Retry and Restart App")
        assertEquals(HotReloadStatus.Failed("Build failed: :deck:compileKotlinDesktop"), supervisor.status)

        // The build failure is not lost: it shows once the other problem is closed.
        supervisor.dismissProblem()
        assertEquals("BuildFailure", supervisor.problem?.exceptionType)
        supervisor.dismissProblem()
        assertNull(supervisor.problem)
        repeat(2) { poller.poll() }
        assertNull(supervisor.problem, "the dismissed error stays closed")

        // A failure that comes after the dismissal shows at once.
        failBuild()
        assertEquals("BuildFailure", supervisor.problem?.exceptionType)

        // The next build works and clears the error, so nothing is left to show.
        supervisor.onCodeReloaded()
        error = null
        repeat(2) { poller.poll() }
        assertNull(supervisor.problem)
    }

    @Test
    fun aCompositionErrorShowsOverABuildFailureAndGivesItBackWhenItClears() {
        val supervisor = HotReloadSupervisor()
        var error: Throwable? = null
        val poller = CompositionErrorPoller(supervisor, currentError = { error }, recoverSpecimens = { false })
        supervisor.onBuildFailed(":deck:compileKotlinDesktop", listOf("e: Unresolved reference"))
        error = IllegalStateException("stuck")
        repeat(2) { poller.poll() }
        assertEquals(HotReloadProblem.Kind.Composition, supervisor.problem?.kind)
        error = null
        poller.poll()
        assertEquals("BuildFailure", supervisor.problem?.exceptionType, "the build is still broken")

        // Once the code reloads, the covered failure is old and must not come back.
        error = IllegalStateException("stuck again")
        repeat(2) { poller.poll() }
        supervisor.onCodeReloaded()
        assertEquals(HotReloadProblem.Kind.Composition, supervisor.problem?.kind)
        error = null
        poller.poll()
        assertNull(supervisor.problem)
    }

    @Test
    fun aSpecimenFailureReportedAgainDoesNotReopenADismissedBanner() {
        val supervisor = HotReloadSupervisor()
        supervisor.onSpecimenFailed(SpecimenFailure("demo.card", 1, IllegalStateException("boom")))
        supervisor.dismissProblem()

        // The same specimen fails again for the same code, for example on another surface.
        supervisor.onSpecimenFailed(SpecimenFailure("demo.card", 1, IllegalStateException("boom")))
        assertNull(supervisor.problem)

        supervisor.onSpecimenFailed(SpecimenFailure("demo.other", 1, IllegalStateException("boom")))
        assertTrue(supervisor.problem!!.source.startsWith("specimen demo.other"), "another specimen still shows")
        supervisor.dismissProblem()

        supervisor.onCodeReloaded()
        supervisor.onSpecimenFailed(SpecimenFailure("demo.card", 2, IllegalStateException("boom")))
        assertTrue(supervisor.problem!!.source.startsWith("specimen demo.card"), "new code that fails again shows")
        supervisor.dismissProblem()

        supervisor.onRetry()
        supervisor.onSpecimenFailed(SpecimenFailure("demo.card", 2, IllegalStateException("boom")))
        assertTrue(supervisor.problem!!.source.startsWith("specimen demo.card"), "a failed Retry shows again")
    }

    @Test
    fun dismissLeavesTheStatusIndicatorOnTheLastReloadResult() {
        val supervisor = HotReloadSupervisor()
        supervisor.onReloadFailed("java.lang.IllegalStateException: boom", stackTrace = null)
        supervisor.dismissProblem()
        assertEquals("Reload failed", hotReloadStatusLabel(supervisor.status, 0L), "Dismiss hides the banner, not the result")
        assertNull(supervisor.problem)

        // A build that reloads nothing restores the old status and must not bring the banner back.
        supervisor.onBuildStarted()
        supervisor.onBuildFinished()
        assertEquals("Reload failed", hotReloadStatusLabel(supervisor.status, 0L))
        assertNull(supervisor.problem)

        supervisor.onCompositionError(IllegalStateException("stuck"))
        supervisor.dismissProblem()
        assertEquals("Reload failed", hotReloadStatusLabel(supervisor.status, 0L))
    }

    @Test
    fun statusLabelsAndTooltipsDescribeEachState() {
        assertEquals("Hot reload", hotReloadStatusLabel(HotReloadStatus.Idle, 0L))
        assertEquals("Reloading…", hotReloadStatusLabel(HotReloadStatus.Reloading, 0L))
        assertEquals("Reloaded 5 s ago", hotReloadStatusLabel(HotReloadStatus.Reloaded(1_000L, 1), 6_000L))
        assertEquals("Reloaded 2 min ago", hotReloadStatusLabel(HotReloadStatus.Reloaded(0L, 1), 125_000L))
        assertEquals("Reload failed", hotReloadStatusLabel(HotReloadStatus.Failed("x"), 0L))
        assertTrue(hotReloadStatusTooltip(HotReloadStatus.Idle).contains(":deck:reload"))
        assertEquals("Reload 3 of this run applied the changed code", hotReloadStatusTooltip(HotReloadStatus.Reloaded(0L, 3)))
        assertEquals("The last reload failed: boom", hotReloadStatusTooltip(HotReloadStatus.Failed("boom")))
    }

    @Test
    fun problemBannerShowsTypeSourceAndAnExpandableStackTraceWithRetryAndRestart() = runComposeUiTest {
        var retries = 0
        var restarts = 0
        var dismissals = 0
        val problem = HotReloadProblem(
            kind = HotReloadProblem.Kind.Specimen,
            exceptionType = "NoSuchMethodError",
            source = "specimen demo.card (DemoSpecimens.kt:42)",
            message = "lambda\$0",
            stackTrace = "java.lang.NoSuchMethodError: lambda\$0\n\tat DemoSpecimensKt.register(DemoSpecimens.kt:42)",
        )
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(900.dp, 400.dp)) {
                    HotReloadProblemBanner(
                        problem = problem,
                        restartDescription = "Restart App starts a fresh copy of Ciacola.",
                        onRetry = { retries++ },
                        onRestart = { restarts++ },
                        onDismiss = { dismissals++ },
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithText("Specimen failed: NoSuchMethodError").assertIsDisplayed()
        onNodeWithText("Source: specimen demo.card (DemoSpecimens.kt:42)").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag(HotReloadUiTestTags.STACK_TRACE).fetchSemanticsNodes().size)

        onNodeWithText("Show stack trace").performClick()
        waitForIdle()
        onNodeWithTag(HotReloadUiTestTags.STACK_TRACE).assertIsDisplayed()
        onNodeWithText("Copy stack trace").assertIsDisplayed()
        onNodeWithText("Hide stack trace").performClick()
        waitForIdle()
        assertEquals(0, onAllNodesWithTag(HotReloadUiTestTags.STACK_TRACE).fetchSemanticsNodes().size)

        onNodeWithText("Retry").performClick()
        onNodeWithText("Restart App").performClick()
        waitForIdle()
        assertEquals(1, retries)
        assertEquals(1, restarts)
        assertEquals(0, dismissals)
    }

    @Test
    fun appBarShowsTheStatusOnlyWhenAHotReloadRunPassesIt() = runComposeUiTest {
        val actions = StudioAppBarActions(
            onSelectMode = {},
            onUndo = {},
            onRedo = {},
            onToggleTheme = {},
            onToggleIssues = {},
            onToggleTimeline = {},
            onTogglePresenter = {},
        )
        val model = StudioAppBarModel(
            breadcrumb = "Slide 1 of 1",
            mode = StudioMode.Edit,
            canUndo = false,
            canRedo = false,
            saveState = StudioSaveState.Saved,
            themeOpen = false,
            issuesOpen = false,
            timelineOpen = false,
            presenterOpen = false,
            errorCount = 0,
            warningCount = 0,
        )
        var hotReloadRun by mutableStateOf(false)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1440.dp, 60.dp)) {
                    StudioAppBar(
                        model = model,
                        actions = actions,
                        deckSwitcher = { Text("Deck") },
                        hotReloadStatus = if (hotReloadRun) {
                            { HotReloadStatusIndicator(HotReloadStatus.Reloaded(0L, 1), clock = { 4_000L }) }
                        } else {
                            null
                        },
                    )
                }
            }
        }
        waitForIdle()
        assertEquals(0, onAllNodesWithTag(HotReloadUiTestTags.STATUS, useUnmergedTree = true).fetchSemanticsNodes().size)

        hotReloadRun = true
        waitForIdle()
        onNodeWithTag(HotReloadUiTestTags.STATUS, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Reloaded 4 s ago", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun refreshAfterHotReloadPublishesANewGenerationAndRebuildsTheRegistries() {
        val before = SpecimenCodeReloads.generation
        refreshSpecimensAfterHotReload()
        val after = SpecimenCodeReloads.generation
        assertEquals(before + 1, after)
        val declarations = AllDocumentDecks.allSpecimens.all
        assertTrue(declarations.isNotEmpty())
        assertTrue(declarations.all { it.codeGeneration == after }, "every rebuilt declaration carries the new generation")
    }

    @Test
    fun overviewThumbnailsAndStillStoryboardsRenderTheRebuiltSpecimen() {
        var staleCalls = 0
        val staleRegistry = deckSpecimens {
            specimen("demo.thumb") {
                content {
                    staleCalls++
                    Text("Stale thumbnail")
                }
            }
        }
        // A reload happened: the configs still hold the old registry, but the rebuilt one exists.
        SpecimenCodeReloads.beginReload()
        val freshRegistry = deckSpecimens {
            specimen("demo.thumb") {
                val extra = float("extra", 0.5f, 0f..1f)
                content { Text("Fresh thumbnail ${extra()}") }
            }
        }
        SpecimenCodeReloads.installFreshLookup { id -> freshRegistry.find(id) }
        SpecimenCodeReloads.publish()

        val doc = specimenDoc("demo.thumb")
        val config = DocumentRenderConfig(specimens = staleRegistry)
        val surfaces = listOf(
            "Overview" to buildPerThumbnailOverviewStoryboard(frozenDoc = doc, config = config),
            "Still (Presenter preview and export)" to buildPdfExportStoryboard(frozenDoc = doc, stillConfig = config),
        )
        for ((name, storyboard) in surfaces) {
            runComposeUiTest {
                setContent {
                    DeckTextRendererProvider(DefaultMagicTextV2Renderer) {
                        Box(Modifier.size(960.dp, 540.dp)) {
                            Easel(rememberAnimatic(initialIndex = Storyboard.Index(1, 0), storyboard = { storyboard }))
                        }
                    }
                }
                waitForIdle()
                onNodeWithText("Fresh thumbnail 0.5").assertIsDisplayed()
            }
            assertEquals(0, staleCalls, "$name must not call the old content lambda")
        }
    }

    private fun specimenDoc(ref: String) = DeckDocument(
        id = "hotreload-surfaces-$ref",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("canvas" to "#111827", "ink" to "#F8FAFC"))),
        slides = listOf(
            SlideSpec(id = "s1", title = "Slide 1", background = Fill.Solid("#111827")),
            SlideSpec(
                id = "s2",
                title = "Slide 2",
                background = Fill.Solid("#111827"),
                nodes = listOf(
                    NodeSpec(
                        id = "sp1",
                        frame = FrameSpec(x = 120.0, y = 120.0, w = 600.0, h = 300.0),
                        specimen = SpecimenPayload(ref = ref),
                    ),
                ),
            ),
        ),
    )
}

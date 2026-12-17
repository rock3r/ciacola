package dev.sebastiano.ciacola.review

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.studioKeyTestHost
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.decorateInTheme
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule

/** Review mode never opens on a bare slide, and `F3` enters and leaves it (#197). */
@OptIn(ExperimentalTestApi::class)
class ReviewModeEntryTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    @Test
    fun f3SwitchesToReviewModeAndBack() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        lateinit var workspace: StudioWorkspaceController
        var inspect = false
        val stageFocus = FocusRequester()
        setContent {
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = DocumentTimelineController(store = store, specimens = specimens),
                    elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                ).apply {
                    setReviewInspectMode = { inspect = it }
                    onToggleReviewInspect = ::toggleReviewMode
                }
            }
            Box(Modifier.size(800.dp, 500.dp).studioKeyTestHost(workspace)) {
                Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag("stage"))
            }
        }
        runOnIdle { stageFocus.requestFocus() }
        waitForIdle()

        onNodeWithTag("stage").performKeyInput { pressKey(Key.F3) }
        waitForIdle()
        assertEquals(StudioMode.Review, workspace.mode, "F3 in Edit enters Review mode, not a hidden inspect state")
        assertTrue(inspect, "Review mode turns click-to-comment on")

        onNodeWithTag("stage").performKeyInput { pressKey(Key.F3) }
        waitForIdle()
        assertEquals(StudioMode.Edit, workspace.mode, "F3 in Review goes back to Edit")
        assertFalse(inspect)
    }

    @Test
    fun theReviewModeHudShowsAHintInspectAndOpenPanel() = runComposeUiTest {
        val dir = Files.createTempDirectory("ciacola-review-mode-hud")
        val store = reviewStores.track(ReviewCommentStore(storyboardDir = dir.resolve(".storyboard"), workspaceRoot = dir))
        var reviewMode by mutableStateOf(false)
        lateinit var coordinator: ReviewStageCoordinator
        lateinit var window: SlideReviewWindow
        setContent {
            coordinator = rememberReviewStageCoordinator()
            val deck = remember { buildFoundationTestStoryboard(stageDecorator = coordinator.stageDecorator) }
            val animatic = rememberAnimatic(storyboard = { deck })
            window = rememberSlideReviewWindow(animatic = animatic, store = store, stageCoordinator = coordinator)
            // As in Studio: the App Bar owns the HUD, and Review mode brings back its own bar.
            CompositionLocalProvider(
                LocalReviewHudOwnedByAppBar provides true,
                LocalStudioReviewModeActive provides reviewMode,
            ) {
                window.decorator.decorateInTheme(isDark = true) {
                    Box(Modifier.size(1200.dp, 700.dp)) { Easel(animatic) }
                }
            }
        }
        fun hudCount() = onAllNodesWithTag("ciacola-review-mode-hud").fetchSemanticsNodes().size

        waitForIdle()
        assertEquals(0, hudCount(), "Edit mode with the App Bar shows no stage HUD")

        runOnIdle {
            reviewMode = true
            coordinator.inspectModeEnabled = true
        }
        waitUntil(conditionDescription = "Review mode HUD shown", timeoutMillis = 5_000) { hudCount() == 1 }
        onNodeWithTag("ciacola-review-mode-hint").assertIsDisplayed()
        onNodeWithTag("ciacola-review-mode-inspect").assertIsDisplayed()

        // Inspect off leaves Review mode on, and the hint says how to comment now.
        onNodeWithTag("ciacola-review-mode-inspect").performClick()
        waitForIdle()
        assertFalse(coordinator.inspectModeEnabled)
        onNodeWithTag("ciacola-review-mode-hint").assertIsDisplayed()
        onNodeWithTag("ciacola-review-mode-inspect").performClick()
        waitForIdle()
        assertTrue(coordinator.inspectModeEnabled)

        assertFalse(window.visible)
        onNodeWithTag("ciacola-review-mode-open-panel").performClick()
        waitForIdle()
        assertTrue(window.visible, "Open panel shows the Review panel")
    }

    /**
     * The Review mode HUD is one Tab stop (#240). With the HUD focused, the coordinator reports that a
     * stage overlay holds the keyboard, so Studio's focus return after a mode switch leaves it there.
     * A HUD that comes back with the mode starts again on Inspect.
     */
    @Test
    fun aTabFromTheStageReachesTheReviewModeHudAndStudioLeavesItThere() = runComposeUiTest {
        val dir = Files.createTempDirectory("ciacola-review-mode-hud-focus")
        val store = reviewStores.track(ReviewCommentStore(storyboardDir = dir.resolve(".storyboard"), workspaceRoot = dir))
        var reviewMode by mutableStateOf(true)
        lateinit var coordinator: ReviewStageCoordinator
        setContent {
            coordinator = rememberReviewStageCoordinator()
            val deck = remember { buildFoundationTestStoryboard(stageDecorator = coordinator.stageDecorator) }
            val animatic = rememberAnimatic(storyboard = { deck })
            val window = rememberSlideReviewWindow(animatic = animatic, store = store, stageCoordinator = coordinator)
            CompositionLocalProvider(
                LocalReviewHudOwnedByAppBar provides true,
                LocalStudioReviewModeActive provides reviewMode,
            ) {
                Box(Modifier.then(rememberStudioShortcutHost().resolverRootModifier)) {
                    window.decorator.decorateInTheme(isDark = true) {
                        Box(Modifier.size(1200.dp, 700.dp)) { Easel(animatic) }
                    }
                }
            }
        }
        val hud = "ciacola-review-mode-hud"
        fun highlighted() = onNodeWithTag(hud).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)
        fun focusStageAndTab() {
            runOnIdle { coordinator.stageFocusRequester.requestFocus() }
            waitForIdle()
            assertTrue(coordinator.stageHasFocus, "the review stage has the keyboard")
            onNodeWithTag("ciacola-review-stage").performKeyInput { pressKey(Key.Tab) }
            waitForIdle()
        }
        waitUntil(conditionDescription = "Review mode HUD shown", timeoutMillis = 5_000) {
            onAllNodesWithTag(hud).fetchSemanticsNodes().size == 1
        }

        focusStageAndTab()
        onNodeWithTag(hud).assertIsFocused()
        assertTrue(coordinator.stageOverlayHasFocus, "Studio reads that the HUD holds the keyboard and leaves it there")
        assertEquals("Inspect, 1 of 2", highlighted())
        onNodeWithTag(hud).performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals("Open panel, 2 of 2", highlighted())

        // Leave Review and come back: the HUD is new, and the first Tab lands on Inspect again.
        runOnIdle { reviewMode = false }
        waitForIdle()
        assertFalse(coordinator.stageOverlayHasFocus, "the HUD left with the mode, so no overlay holds the keyboard")
        runOnIdle { reviewMode = true }
        waitUntil(conditionDescription = "Review mode HUD back", timeoutMillis = 5_000) {
            onAllNodesWithTag(hud).fetchSemanticsNodes().size == 1
        }
        focusStageAndTab()
        onNodeWithTag(hud).assertIsFocused()
        assertEquals("Inspect, 1 of 2", highlighted())
    }
}

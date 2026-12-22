package dev.sebastiano.ciacola.qa

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.presenter.PresenterWindow
import dev.sebastiano.ciacola.rememberMainPresenterWindow
import dev.sebastiano.ciacola.rememberStoryShortcutBindings
import dev.sebastiano.ciacola.review.rememberReviewStageCoordinator
import dev.sebastiano.ciacola.studio.PrimaryModifierKey
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.shortcutTestHost
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Keeps the QA Studio application wired like the app, so real-window tests test what ships. The
 * source checks make both roots build their windows, keys and callbacks with the same functions. The
 * other tests press keys that only work when those functions bind them.
 */
@OptIn(ExperimentalTestApi::class)
class QaStudioWiringTest {

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }
    private val qaFolder = File(root, "deck/src/desktopTest/kotlin/dev/sebastiano/ciacola/qa")
    private val appRoot = code(File(root, "deck/src/desktopMain/kotlin/dev/sebastiano/ciacola/Main.kt"))
    private val qaRoot = code(File(qaFolder, "QaStudioApplication.kt"))
    private val qaWindows = code(File(qaFolder, "QaStudioWindows.kt"))
    private val qaSupport = code(File(qaFolder, "QaStudioStageSupport.kt"))

    private fun code(file: File): String =
        file.readLines().filterNot { it.startsWith("import ") || it.trimStart().startsWith("//") }.joinToString("\n")

    private fun String.calls(function: String): Boolean = Regex("""\b$function\(""").containsMatchIn(this)

    @Test
    fun bothRootsUseTheSharedWiring() {
        for (function in SHARED_WIRING) {
            assertTrue(appRoot.calls(function), "Main.kt must call $function")
            assertTrue(qaRoot.calls(function), "QaStudioApplication.kt must call $function, as Main.kt does")
        }
    }

    @Test
    fun neitherRootBuildsWhatTheSharedWiringOwns() {
        val sources = mapOf(
            "Main.kt" to appRoot,
            "QaStudioApplication.kt" to qaRoot,
            "QaStudioWindows.kt" to qaWindows,
            "QaStudioStageSupport.kt" to qaSupport,
        )
        val offenders = sources.flatMap { (name, source) ->
            OWNED_BY_SHARED_WIRING.filter { source.calls(it) }.map { "$name calls $it" }
        }
        assertEquals(emptyList(), offenders, "wire it once, in a function that both roots call")
    }

    @Test
    fun theQaRootSetsNoStudioCallbackOfItsOwn() {
        val assigned = Regex("""\b(?:studioWorkspace|ws|reviewStageCoordinator)\.(\w+)\s*=(?!=)""")
            .findAll(qaRoot).map { it.groupValues[1] }.toSet()
        // The app sets these two where it creates the workspace, so BindStudioRootCallbacks does not.
        assertEquals(setOf("isPresenterVisibleProvider", "onInspectorWidthPersisted"), assigned)
    }

    @Test
    fun everyQaWindowHasItsOwnShortcutHost() {
        val windows = Regex("""\b(?:Window|QaStoryWindow)\(""").findAll(qaWindows).count()
        val hosts = Regex("""\bStudioShortcutRoot\(rememberStudioShortcutHost\(keymap\)\)""").findAll(qaWindows).count()
        assertTrue(windows > 0, "precondition: the QA windows are in QaStudioWindows.kt")
        assertEquals(windows, hosts, "as in the app, every window dispatches its keys through the keymap")
    }

    private class Shown(val workspace: StudioWorkspaceController, val animatic: Animatic)

    /**
     * Shows one window's content over the shared wiring: the Presenter dashboard, or a stand-in for
     * the Story window. Never both: the dashboard takes back focus lost inside its own scene, and in
     * the app the two are separate windows.
     */
    private fun ComposeUiTest.showSharedWiring(presenter: Boolean): Shown {
        val store = createLoadedTestDeckStore()
        val timelineController = DocumentTimelineController(store = store)
        val elementController = DocumentElementInspectorController(store = store)
        val timelineWindow = DocumentTimelineWindow(controller = timelineController, initialDocked = true)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = timelineController,
            elementController = elementController,
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store),
        )
        workspace.timelineWindow = timelineWindow
        val keyboardController = DocumentKeyboardCaptureController()
        val textInputTracker = AuthoringTextInputFocusTracker()
        val storyboard = buildFoundationTestStoryboard()
        lateinit var animatic: Animatic
        lateinit var presenterWindow: PresenterWindow
        setContent {
            animatic = rememberAnimatic(storyboard = { storyboard })
            presenterWindow = rememberMainPresenterWindow(
                animatic = animatic,
                store = store,
                activeDeck = DeckEntry(id = "foundation", title = "Foundation"),
                currentPreset = DeckThemePreset.StageDark,
                studioWorkspace = workspace,
                elementController = elementController,
                reviewStageCoordinator = rememberReviewStageCoordinator(),
                keyboardController = keyboardController,
                textInputTracker = textInputTracker,
                timelineWindow = timelineWindow,
                presenterWindowProvider = { presenterWindow },
                previewStoryboardProvider = null,
                nextPreviewStoryboardProvider = null,
            )
            val storyKeys = rememberStoryShortcutBindings(workspace, presenterWindow, { animatic }, rememberCoroutineScope())
            if (presenter) {
                Box(Modifier.size(1120.dp, 680.dp).shortcutTestHost()) { presenterWindow.Content() }
            } else {
                Box(Modifier.size(100.dp, 40.dp).shortcutTestHost().then(storyKeys)) {
                    Box(Modifier.size(100.dp, 40.dp).testTag(STORY).focusable())
                }
            }
        }
        waitForIdle()
        return Shown(workspace, animatic)
    }

    @Test
    fun escInThePresenterWindowStopsPresenting() = runComposeUiTest {
        val workspace = showSharedWiring(presenter = true).workspace
        runOnIdle { workspace.switchMode(StudioMode.Present) }
        waitForIdle()

        onNodeWithTag(DASHBOARD).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()

        assertEquals(StudioMode.Edit, workspace.mode)
    }

    @Test
    fun theStoryWindowStepsSlidesInEditMode() = runComposeUiTest {
        val shown = showSharedWiring(presenter = false)
        assertTrue(shown.workspace.isStudioOpen, "precondition: the docked timeline opens Studio")
        onNodeWithTag(STORY).requestFocus()
        waitForIdle()

        onNodeWithTag(STORY).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.DirectionDown) } }
        waitForIdle()
        mainClock.advanceTimeBy(1_000)
        waitForIdle()

        assertEquals(1, shown.animatic.currentIndex.sceneIndex)
    }

    private companion object {
        const val STORY = "qa-wiring-story"
        const val DASHBOARD = "ciacola-presenter-dashboard"

        val SHARED_WIRING = listOf(
            "BindStudioRootCallbacks",
            "closeStudioAuthoringChrome",
            "isStudioTextInputActive",
            "rememberDirectEditStageDecorator",
            "rememberMainPresenterWindow",
            "rememberMainTimelineWindow",
            "rememberStoryShortcutBindings",
        )

        val OWNED_BY_SHARED_WIRING = listOf(
            "DocumentStageDirectEditOverlay",
            "presenterWindowCommandBindings",
            "rememberDocumentTimelineWindow",
            "rememberPresenterWindow",
            "studioStageBindings",
            "wireReviewAndWorkspaceCallbacks",
        )
    }
}

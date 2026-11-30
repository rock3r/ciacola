package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.KeyInjectionScope
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeysDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioCommandGate
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class StudioModeChordTest {
    @Test
    fun ctrlShiftModeChordsSwitchModesWithStageFocusOnLinuxKeymap() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        lateinit var workspace: StudioWorkspaceController
        val stageFocus = FocusRequester()

        setContent {
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = DocumentTimelineController(store = store, specimens = specimens),
                    elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                    keymap = StudioKeymap(isMac = false),
                )
            }
            Box(Modifier.size(800.dp, 500.dp).onPreviewKeyEvent { workspace.handleStudioPreviewKey(it) }) {
                Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag("stage"))
            }
        }
        runOnIdle { stageFocus.requestFocus() }
        waitForIdle()
        val stage = onNodeWithTag("stage")

        // Super (Meta) must not act as the primary modifier on Linux.
        stage.performKeyInput { chord(Key.MetaLeft, Key.R) }
        waitForIdle()
        assertEquals(StudioMode.Edit, workspace.mode)

        stage.performKeyInput { chord(Key.CtrlLeft, Key.R) }
        waitForIdle()
        assertEquals(StudioMode.Review, workspace.mode)

        stage.performKeyInput { chord(Key.CtrlLeft, Key.P) }
        waitForIdle()
        assertEquals(StudioMode.Present, workspace.mode)

        // While Ctrl+Shift+E is held, the View menu's accelerator echo of that press must not run again.
        stage.performKeyInput {
            keyDown(Key.CtrlLeft)
            keyDown(Key.ShiftLeft)
            keyDown(Key.E)
        }
        waitForIdle()
        assertEquals(StudioMode.Edit, workspace.mode)
        var echoed = false
        runOnIdle {
            workspace.runCommand(StudioActions.EditMode, StudioCommandGate.Origin.Menu) { echoed = true }
        }
        assertEquals(false, echoed)
        stage.performKeyInput {
            keyUp(Key.E)
            keyUp(Key.ShiftLeft)
            keyUp(Key.CtrlLeft)
        }
        waitForIdle()

        // Once the key is released, a real menu click runs even straight away.
        var clicked = false
        runOnIdle {
            workspace.runCommand(StudioActions.EditMode, StudioCommandGate.Origin.Menu) { clicked = true }
        }
        assertEquals(true, clicked)

        // Presenter readiness labels read their keys from the keymap.
        assertEquals(listOf("Review Inspect (F3)"), runOnIdle { workspace.openAuthoringToolLabels(true) }.takeLast(1))
    }

    @Test
    fun aCapturedKeyboardSpecimenReleasesStudioShortcuts() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        val capture = DocumentKeyboardCaptureController()
        lateinit var workspace: StudioWorkspaceController
        val stageFocus = FocusRequester()
        setContent {
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = DocumentTimelineController(store = store, specimens = specimens),
                    elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                    keyboardController = capture,
                    keymap = StudioKeymap(isMac = false),
                )
            }
            Box(Modifier.size(800.dp, 500.dp).onPreviewKeyEvent { workspace.handleStudioPreviewKey(it) }) {
                Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag("stage"))
            }
        }
        runOnIdle { stageFocus.requestFocus() }
        waitForIdle()
        assertEquals(false, workspace.isKeyboardCapturedBySpecimen)

        // While a specimen holds capture, the menu bar drops its accelerators and the window's key
        // handler yields every key, so a Studio chord does nothing.
        runOnIdle { capture.enterInteractive("s1", "keys") }
        assertEquals(true, workspace.isKeyboardCapturedBySpecimen)
        onNodeWithTag("stage").performKeyInput { chord(Key.CtrlLeft, Key.R) }
        waitForIdle()
        assertEquals(StudioMode.Edit, workspace.mode)

        runOnIdle { capture.exitInteractive() }
        assertEquals(false, workspace.isKeyboardCapturedBySpecimen)
        onNodeWithTag("stage").performKeyInput { chord(Key.CtrlLeft, Key.R) }
        waitForIdle()
        assertEquals(StudioMode.Review, workspace.mode)
    }

    @Test
    fun f1AndCtrlSlashOpenKeyboardShortcutsOnceEvenWithAMenuEcho() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        lateinit var workspace: StudioWorkspaceController
        val stageFocus = FocusRequester()
        setContent {
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = DocumentTimelineController(store = store, specimens = specimens),
                    elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                    keymap = StudioKeymap(isMac = false),
                )
            }
            Box(Modifier.size(800.dp, 500.dp).onPreviewKeyEvent { workspace.handleStudioPreviewKey(it) }) {
                Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag("stage"))
            }
        }
        runOnIdle { stageFocus.requestFocus() }
        waitForIdle()
        val stage = onNodeWithTag("stage")

        stage.performKeyInput { pressKey(Key.F1) }
        waitForIdle()
        assertEquals(true, workspace.shortcutsDialogOpen)

        runOnIdle { workspace.shortcutsDialogOpen = false }
        stage.performKeyInput {
            keyDown(Key.CtrlLeft)
            keyDown(Key.Slash)
        }
        waitForIdle()
        assertEquals(true, workspace.shortcutsDialogOpen)
        // The Help menu's accelerator echo of that held press is dropped by the command gate.
        runOnIdle { workspace.shortcutsDialogOpen = false }
        var echoed = false
        runOnIdle {
            workspace.runCommand(StudioActions.KeyboardShortcuts, StudioCommandGate.Origin.Menu) { echoed = true }
        }
        assertEquals(false, echoed)
        stage.performKeyInput {
            keyUp(Key.Slash)
            keyUp(Key.CtrlLeft)
        }
        waitForIdle()
        var clicked = false
        runOnIdle {
            workspace.runCommand(StudioActions.KeyboardShortcuts, StudioCommandGate.Origin.Menu) { clicked = true }
        }
        assertEquals(true, clicked, "A real Help menu click after the key is released runs")
    }

    @Test
    fun spaceOnTheStageNoLongerAdvancesInEditButStillDoesInPresent() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        lateinit var workspace: StudioWorkspaceController
        val stageFocus = FocusRequester()
        var advances = 0
        setContent {
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = DocumentTimelineController(store = store, specimens = specimens),
                    elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                    keymap = StudioKeymap(isMac = false),
                ).apply { isStageFocusedProvider = { true } }
            }
            // The bubble handler stands in for the stage's slide navigation, which advances on Space.
            Box(
                Modifier.size(800.dp, 500.dp)
                    .onPreviewKeyEvent { workspace.handleStudioPreviewKey(it) }
                    .onKeyEvent { ev ->
                        if (ev.key == Key.Spacebar && ev.type == KeyEventType.KeyDown) advances++
                        false
                    },
            ) {
                Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag("stage"))
            }
        }
        runOnIdle { stageFocus.requestFocus() }
        waitForIdle()
        val stage = onNodeWithTag("stage")

        assertEquals(StudioMode.Edit, workspace.mode)
        stage.performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        assertEquals(0, advances, "Space in Edit mode must not advance the slide")

        runOnIdle { workspace.switchMode(StudioMode.Present) }
        runOnIdle { stageFocus.requestFocus() }
        waitForIdle()
        stage.performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        assertEquals(1, advances, "Space in Present mode still advances")
    }

    @Test
    fun menuBarAcceleratorsNeverHardWireMeta() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile }
        val offenders = root.walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" && !it.name.startsWith(".") }
            .filter { it.isFile && it.extension == "kt" && "/src/" in it.path && "Test" !in it.path }
            .filter { file -> Regex("""KeyShortcut\([^)]*meta = true""").containsMatchIn(file.readText()) }
            .map { it.relativeTo(root).path }
            .toList()
        assertTrue(offenders.isEmpty(), "Build menu accelerators from StudioKeymap instead: $offenders")
    }

    private fun KeyInjectionScope.chord(modifier: Key, key: Key) {
        withKeysDown(listOf(modifier, Key.ShiftLeft)) { pressKey(key) }
    }
}

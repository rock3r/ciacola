package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.jewel.ui.component.Text

/**
 * The inspector has one state and three ways to change it (#205): an App Bar toggle button, the
 * `⌥⌘I` / `Ctrl+Alt+I` keymap shortcut, and a plain `⋯` command that is never drawn selected.
 * Short on room, the save state never becomes a disabled `⋯` row: a state that needs attention stays on
 * the bar as an icon, and the quiet "Saved" state leaves the bar.
 */
@OptIn(ExperimentalTestApi::class)
class StudioInspectorToggleTest {

    private fun model(inspectorVisible: Boolean, saveState: StudioSaveState = StudioSaveState.Saved) = StudioAppBarModel(
        breadcrumb = "Slide 3 of 45 · “Live SkSL Shaders” · Build Step 1 of 2",
        mode = StudioMode.Edit,
        canUndo = true,
        canRedo = true,
        saveState = saveState,
        themeOpen = false,
        issuesOpen = false,
        timelineOpen = true,
        presenterOpen = false,
        errorCount = 12,
        warningCount = 34,
        inspectorVisible = inspectorVisible,
        insightsLevel = InsightsLevel.Structure,
        insightCount = 5,
    )

    /** An App Bar whose inspector state lives in the test, like the Studio shell wires it. */
    private fun ComposeUiTest.showAppBar(
        widthDp: Int,
        initiallyVisible: Boolean = true,
        saveState: StudioSaveState = StudioSaveState.Saved,
    ): () -> Boolean {
        var visible by mutableStateOf(initiallyVisible)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(widthDp.dp).height(60.dp)) {
                    StudioAppBar(
                        model = model(visible, saveState),
                        actions = StudioAppBarActions(
                            {}, {}, {}, {}, {}, {}, {},
                            onToggleOverview = {},
                            onToggleInspector = { visible = !visible },
                        ),
                        deckSwitcher = { Text("Ciacola Foundation ▾") },
                    )
                }
            }
        }
        waitForIdle()
        return { visible }
    }

    /** The `⋯` row that holds [tag]: the node Jewel marks selectable. */
    private fun ComposeUiTest.overflowRow(tag: String) = onNode(
        hasAnyDescendant(hasTestTag(tag)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected),
        useUnmergedTree = true,
    )

    @Test
    fun theAppBarToggleButtonShowsAndHidesTheInspector() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        val visible = showAppBar(1_400)
        val button = onNodeWithTag("ciacola-app-bar-inspector")
        button.assertIsOn()

        button.performClick()
        waitForIdle()
        assertFalse(visible(), "the toggle hides the inspector")
        button.assertIsOff()

        button.performClick()
        waitForIdle()
        assertTrue(visible(), "the toggle shows it again")
        button.assertIsOn()
    }

    @Test
    fun theOverflowInspectorItemIsAPlainCommandNeverDrawnSelected() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        val visible = showAppBar(1_400, initiallyVisible = true)
        onNodeWithTag("ciacola-app-bar-overflow").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-overflow-toggle-inspector", useUnmergedTree = true).assertTextEquals("Hide Inspector")
        overflowRow("ciacola-overflow-toggle-inspector").assertIsNotSelected()

        onNodeWithTag("ciacola-overflow-toggle-inspector", useUnmergedTree = true).performClick()
        waitForIdle()
        assertFalse(visible())

        onNodeWithTag("ciacola-app-bar-overflow").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-overflow-toggle-inspector", useUnmergedTree = true).assertTextEquals("Show Inspector")
        overflowRow("ciacola-overflow-toggle-inspector").assertIsNotSelected()
    }

    @Test
    fun aNarrowBarKeepsASaveStateThatNeedsAttentionAsAnIcon() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        showAppBar(640, saveState = StudioSaveState.Failed)
        val saveState = onAllNodesWithTag("ciacola-app-bar-save-state").fetchSemanticsNodes().single()
        assertEquals(
            listOf("Save state: Save failed"),
            saveState.config[SemanticsProperties.ContentDescription],
            "the icon keeps the save state readable",
        )
        assertTrue(saveState.boundsInRoot.width <= with(density) { 32.dp.toPx() }, "icon-only at 640dp: ${saveState.boundsInRoot}")
        assertNoSaveStateMenuRow()
    }

    @Test
    fun aNarrowBarKeepsTheSavedStateAsAQuietIconWithoutAMenuRow() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        showAppBar(820, saveState = StudioSaveState.Saved)
        val saveState = onAllNodesWithTag("ciacola-app-bar-save-state").fetchSemanticsNodes().single()
        assertTrue(saveState.boundsInRoot.width <= with(density) { 32.dp.toPx() }, "icon-only at 820dp: ${saveState.boundsInRoot}")
        assertNoSaveStateMenuRow()
    }

    private fun ComposeUiTest.assertNoSaveStateMenuRow() {
        onNodeWithTag("ciacola-app-bar-overflow").performClick()
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("ciacola-overflow-savestate", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun ctrlAltIShowsAndHidesTheInspectorThroughTheKeymap() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        val tracker = AuthoringTextInputFocusTracker()
        lateinit var workspace: StudioWorkspaceController
        setContent {
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = DocumentTimelineController(store = store, specimens = specimens),
                    elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                    isTextInputActiveProvider = { tracker.hasFocusedTextInput },
                    keymap = StudioKeymap(isMac = false),
                )
            }
            var text by remember { mutableStateOf("x = 12") }
            CompositionLocalProvider(LocalAuthoringTextInputTracker provides tracker) {
                Column(Modifier.size(800.dp, 500.dp).studioKeyTestHost(workspace)) {
                    Box(Modifier.size(600.dp, 300.dp).focusable().testTag("stage"))
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.trackAuthoringTextInputFocus().testTag("field"),
                    )
                }
            }
        }
        waitForIdle()
        fun pressCtrlAltI(tag: String) {
            onNodeWithTag(tag).performKeyInput { withKeyDown(Key.CtrlLeft) { withKeyDown(Key.AltLeft) { pressKey(Key.I) } } }
            waitForIdle()
        }

        onNodeWithTag("stage").requestFocus()
        waitForIdle()
        val initial = workspace.isInspectorVisible
        pressCtrlAltI("stage")
        assertEquals(!initial, workspace.isInspectorVisible, "Ctrl+Alt+I toggles the inspector")
        pressCtrlAltI("stage")
        assertEquals(initial, workspace.isInspectorVisible, "Ctrl+Alt+I toggles it back")

        // Like every View command, it yields to a focused text field.
        onNodeWithTag("field").requestFocus()
        waitForIdle()
        pressCtrlAltI("field")
        assertEquals(initial, workspace.isInspectorVisible, "a focused text field keeps Ctrl+Alt+I")
    }
}

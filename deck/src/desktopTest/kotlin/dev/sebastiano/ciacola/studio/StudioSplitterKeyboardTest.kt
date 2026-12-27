package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.unit.height
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DEFAULT_LAYER_COLUMN_WIDTH_DP
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.timeline.MAX_LAYER_COLUMN_WIDTH_DP
import dev.sebastiano.ciacola.timeline.MIN_LAYER_COLUMN_WIDTH_DP
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.STUDIO_SPLITTER_KEY_STEP_DP
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioFocusRegionTracker
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/**
 * Keyboard and accessibility support for Studio's splitters (#200). As in IntelliJ, a splitter never
 * takes focus. The panel that has focus moves its splitter with the Resize Panel keys, which save
 * the size like a drag. Each splitter is a slider for assistive technology, with a name and a value.
 */
@OptIn(ExperimentalTestApi::class)
class StudioSplitterKeyboardTest {
    private val stage = "fake-stage"
    private val inspectorSplitter = "ciacola-studio-inspector-splitter"
    private val dockSplitter = "ciacola-studio-horizontal-splitter"
    private val layerSplitter = "ciacola-layer-column-splitter"
    private val issuesSplitter = "ciacola-issues-dock-splitter"

    private class Studio(
        val workspace: StudioWorkspaceController,
        val timeline: DocumentTimelineWindow,
        val store: DeckDocumentStore,
        val savedInspectorWidths: List<Float>,
        val savedSplits: List<Float>,
    )

    /** The Story window: a stage, the docked timeline with its tracks collapsed, the inspector and the Issues dock. */
    private fun ComposeUiTest.showStudio(): Studio {
        val document = loadFoundationTestDocument()
        val store = createLoadedTestDeckStore(document)
        val stageFocus = FocusRequester()
        val storyboard = buildDocumentStoryboard(session = RenderSession.forStill(document), config = DocumentRenderConfig())
        val savedWidths = mutableListOf<Float>()
        val savedSplits = mutableListOf<Float>()
        lateinit var workspace: StudioWorkspaceController
        lateinit var timelineWindow: DocumentTimelineWindow
        setContent {
            val animatic = rememberAnimatic(storyboard = { storyboard })
            val scope = rememberCoroutineScope()
            val specimens = AllDocumentDecks.foundation.specimens
            val timelineController = remember { DocumentTimelineController(store = store, specimens = specimens) }
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = timelineController,
                    elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                    initialInspectorWidthDp = DEFAULT_STUDIO_INSPECTOR_WIDTH_DP,
                ).also { it.onInspectorWidthPersisted = { width -> savedWidths += width } }
            }
            timelineWindow = rememberDocumentTimelineWindow(
                controller = timelineController,
                trailingPane = { StudioUnifiedInspectorPane(workspace = workspace, animatic = animatic, scope = scope) },
                initialDocked = true,
                initialExpanded = false,
            )
            timelineWindow.onSplitFractionChanged = { savedSplits += it }
            timelineWindow.suppressFocusRecoveryProvider = { workspace.chromeHasFocus }
            workspace.timelineWindow = timelineWindow
            CompositionLocalProvider(
                LocalStudioFocusRegionTracker provides workspace.focusRegions,
                LocalAuthoringTextInputTracker provides remember { AuthoringTextInputFocusTracker() },
            ) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(1_400.dp, 900.dp).studioKeyTestHost(workspace)) {
                        StudioShell(
                            workspace = workspace,
                            appBar = {},
                            themeSheet = {},
                            issuesDock = { StudioIssuesDock(workspace, animatic, scope) },
                        ) {
                            timelineWindow.decorator.decorate {
                                Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag(stage))
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle {
            workspace.onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } }
            stageFocus.requestFocus()
        }
        waitForIdle()
        return Studio(workspace, timelineWindow, store, savedWidths, savedSplits)
    }

    private fun ComposeUiTest.settle() {
        mainClock.advanceTimeBy(500)
        waitForIdle()
    }

    /** Presses [action]'s first keystroke from the workspace keymap, with its modifiers. */
    private fun ComposeUiTest.press(workspace: StudioWorkspaceController, action: JewelAction) {
        val stroke = assertNotNull(workspace.keymap.strokeFor(action), "${action.id} has a key")
        val held = buildList {
            if (stroke.meta) add(Key.MetaLeft)
            if (stroke.ctrl) add(Key.CtrlLeft)
            if (stroke.alt) add(Key.AltLeft)
            if (stroke.shift) add(Key.ShiftLeft)
        }
        onRoot().performKeyInput {
            fun down(index: Int) {
                if (index == held.size) pressKey(stroke.key) else withKeyDown(held[index]) { down(index + 1) }
            }
            down(0)
        }
        settle()
    }

    private fun ComposeUiTest.config(tag: String): SemanticsConfiguration =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config

    private fun ComposeUiTest.range(tag: String): ProgressBarRangeInfo =
        assertNotNull(config(tag).getOrNull(SemanticsProperties.ProgressBarRangeInfo), "$tag reports a value")

    /** The splitter is a slider for assistive technology, never a focus target. */
    private fun ComposeUiTest.assertSplitterSemantics(tag: String, name: String) {
        val config = config(tag)
        assertEquals(listOf(name), config.getOrNull(SemanticsProperties.ContentDescription), "$tag name")
        assertNotNull(config.getOrNull(SemanticsActions.SetProgress), "$tag can be set, so it reads as a slider")
        assertNotNull(config.getOrNull(SemanticsProperties.StateDescription), "$tag reads its value")
        assertNull(config.getOrNull(SemanticsProperties.Focused), "$tag is not a focus target, as in IntelliJ")
    }

    @Test
    fun `the Resize Panel keys move the inspector divider from inside the inspector, within its limits, and save it`() =
        runComposeUiTest {
            val studio = showStudio()
            val workspace = studio.workspace
            // Opened with its key, the inspector takes focus (#513).
            press(workspace, StudioActions.Inspector)
            press(workspace, StudioActions.Inspector)
            assertTrue(workspace.isInspectorVisible)
            assertEquals(DEFAULT_STUDIO_INSPECTOR_WIDTH_DP, workspace.inspectorWidthDp)

            // The inspector is on the right: moving its divider left widens it.
            press(workspace, StudioActions.ResizePanelLeft)
            assertEquals(DEFAULT_STUDIO_INSPECTOR_WIDTH_DP + STUDIO_SPLITTER_KEY_STEP_DP, workspace.inspectorWidthDp)
            press(workspace, StudioActions.ResizePanelRight)
            press(workspace, StudioActions.ResizePanelRight)
            assertEquals(DEFAULT_STUDIO_INSPECTOR_WIDTH_DP - STUDIO_SPLITTER_KEY_STEP_DP, workspace.inspectorWidthDp)
            assertEquals(workspace.inspectorWidthDp, studio.savedInspectorWidths.last(), "saved like a drag")

            press(workspace, StudioActions.ResizePanelToMinimum)
            assertEquals(MIN_STUDIO_INSPECTOR_WIDTH_DP, workspace.inspectorWidthDp)
            press(workspace, StudioActions.ResizePanelRight)
            assertEquals(MIN_STUDIO_INSPECTOR_WIDTH_DP, workspace.inspectorWidthDp, "clamped at the minimum")
            press(workspace, StudioActions.ResizePanelToMaximum)
            assertEquals(MAX_STUDIO_INSPECTOR_WIDTH_DP, workspace.inspectorWidthDp)
            press(workspace, StudioActions.ResizePanelLeft)
            assertEquals(MAX_STUDIO_INSPECTOR_WIDTH_DP, workspace.inspectorWidthDp, "clamped at the maximum")
            assertEquals(MAX_STUDIO_INSPECTOR_WIDTH_DP, studio.savedInspectorWidths.last())
            // The layout is not part of the deck: neither a drag nor a key records an undo step.
            assertFalse(studio.store.canUndo)
        }

    @Test
    fun `the Resize Panel keys leave the inspector alone while the stage has focus`() = runComposeUiTest {
        val workspace = showStudio().workspace
        press(workspace, StudioActions.ResizePanelLeft)
        press(workspace, StudioActions.ResizePanelToMaximum)
        assertEquals(DEFAULT_STUDIO_INSPECTOR_WIDTH_DP, workspace.inspectorWidthDp)
    }

    @Test
    fun `the inspector divider is the Inspector width slider and is not a Tab stop`() = runComposeUiTest {
        val studio = showStudio()
        val workspace = studio.workspace
        assertSplitterSemantics(inspectorSplitter, "Inspector width")
        assertEquals(
            ProgressBarRangeInfo(DEFAULT_STUDIO_INSPECTOR_WIDTH_DP, MIN_STUDIO_INSPECTOR_WIDTH_DP..MAX_STUDIO_INSPECTOR_WIDTH_DP),
            range(inspectorSplitter),
        )
        assertEquals("388 dp", config(inspectorSplitter).getOrNull(SemanticsProperties.StateDescription))

        // A screen reader sets the value directly; it is clamped and saved like a drag.
        onNodeWithTag(inspectorSplitter, useUnmergedTree = true).performSemanticsAction(SemanticsActions.SetProgress) { it(400f) }
        settle()
        assertEquals(400f, workspace.inspectorWidthDp)
        assertEquals(400f, studio.savedInspectorWidths.last())
        assertEquals("400 dp", config(inspectorSplitter).getOrNull(SemanticsProperties.StateDescription))
        onNodeWithTag(inspectorSplitter, useUnmergedTree = true).performSemanticsAction(SemanticsActions.SetProgress) { it(9_000f) }
        settle()
        assertEquals(MAX_STUDIO_INSPECTOR_WIDTH_DP, workspace.inspectorWidthDp)

        // Tab walks the window without stopping at the divider.
        repeat(40) {
            onRoot().performKeyInput { pressKey(Key.Tab) }
            waitForIdle()
            assertNull(
                onNodeWithTag(inspectorSplitter, useUnmergedTree = true).fetchSemanticsNode().config
                    .getOrNull(SemanticsProperties.Focused),
                "the divider never takes focus",
            )
        }
    }

    @Test
    fun `the Resize Panel keys move the timeline dock and the layer column from inside the timeline`() = runComposeUiTest {
        val studio = showStudio()
        val workspace = studio.workspace
        val timeline = studio.timeline
        press(workspace, StudioActions.Timeline)
        assertTrue(timeline.timelineExpanded)
        // The focus anywhere in the timeline panel, as after a click in it. The panel is not a Tab stop
        // and has no focus action, so the test presses its top-left corner, outside its controls.
        onNodeWithTag("ciacola-doc-timeline-panel", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(1f, 1f))
            press()
            release()
        }
        settle()
        val start = timeline.splitFraction
        assertSplitterSemantics(dockSplitter, "Timeline height")
        assertSplitterSemantics(layerSplitter, "Layer column width")

        // Up makes the dock taller, so the stage's share gets smaller.
        press(workspace, StudioActions.ResizePanelUp)
        assertTrue(timeline.splitFraction < start, "Up grows the timeline: ${timeline.splitFraction} vs $start")
        assertEquals(timeline.splitFraction, studio.savedSplits.last(), "saved like a drag")
        press(workspace, StudioActions.ResizePanelDown)
        assertEquals(start, timeline.splitFraction, 0.0001f)

        // Home makes the dock as small as it goes (the stage's largest share), End as large.
        press(workspace, StudioActions.ResizePanelToMinimum)
        assertEquals(0.82f, timeline.splitFraction)
        press(workspace, StudioActions.ResizePanelDown)
        assertEquals(0.82f, timeline.splitFraction, "clamped")
        press(workspace, StudioActions.ResizePanelToMaximum)
        assertEquals(0.28f, timeline.splitFraction)
        assertEquals(0.28f, studio.savedSplits.last())
        val dockRange = range(dockSplitter)
        assertEquals(0.72f, dockRange.current, 0.0001f)
        assertEquals("72 %", config(dockSplitter).getOrNull(SemanticsProperties.StateDescription))

        // Left / Right move the layer column splitter.
        val viewport = workspace.timelineController.viewport
        assertEquals(DEFAULT_LAYER_COLUMN_WIDTH_DP, viewport.layerColumnWidthDp)
        press(workspace, StudioActions.ResizePanelRight)
        assertEquals(DEFAULT_LAYER_COLUMN_WIDTH_DP + STUDIO_SPLITTER_KEY_STEP_DP, viewport.layerColumnWidthDp)
        press(workspace, StudioActions.ResizePanelLeft)
        assertEquals(DEFAULT_LAYER_COLUMN_WIDTH_DP, viewport.layerColumnWidthDp)
        repeat(10) { press(workspace, StudioActions.ResizePanelLeft) }
        assertEquals(MIN_LAYER_COLUMN_WIDTH_DP, viewport.layerColumnWidthDp, "clamped at the minimum")
        repeat(20) { press(workspace, StudioActions.ResizePanelRight) }
        assertEquals(MAX_LAYER_COLUMN_WIDTH_DP, viewport.layerColumnWidthDp, "clamped at the maximum")
        assertEquals("420 dp", config(layerSplitter).getOrNull(SemanticsProperties.StateDescription))
        assertFalse(studio.store.canUndo)
    }

    @Test
    fun `the Resize Panel keys move the Issues dock from inside it`() = runComposeUiTest {
        val workspace = showStudio().workspace
        // Opened with its key, the Issues dock takes focus (#513).
        press(workspace, StudioActions.Issues)
        assertTrue(workspace.issuesDockOpen)
        assertSplitterSemantics(issuesSplitter, "Issues height")
        assertEquals(ProgressBarRangeInfo(DEFAULT_ISSUES_DOCK_HEIGHT_DP, MIN_ISSUES_DOCK_HEIGHT_DP..MAX_ISSUES_DOCK_HEIGHT_DP), range(issuesSplitter))

        press(workspace, StudioActions.ResizePanelUp)
        assertEquals(DEFAULT_ISSUES_DOCK_HEIGHT_DP + STUDIO_SPLITTER_KEY_STEP_DP, range(issuesSplitter).current)
        press(workspace, StudioActions.ResizePanelDown)
        assertEquals(DEFAULT_ISSUES_DOCK_HEIGHT_DP, range(issuesSplitter).current)
        press(workspace, StudioActions.ResizePanelToMinimum)
        assertEquals(MIN_ISSUES_DOCK_HEIGHT_DP, range(issuesSplitter).current)
        press(workspace, StudioActions.ResizePanelDown)
        assertEquals(MIN_ISSUES_DOCK_HEIGHT_DP, range(issuesSplitter).current, "clamped at the minimum")
        press(workspace, StudioActions.ResizePanelToMaximum)
        assertEquals(MAX_ISSUES_DOCK_HEIGHT_DP, range(issuesSplitter).current)
        assertEquals("560 dp", config(issuesSplitter).getOrNull(SemanticsProperties.StateDescription))
    }

    /** Drags the splitter [tag] by [past], far past its limit, and back in small steps to where it was pressed. */
    private fun ComposeUiTest.dragPastLimitAndBack(tag: String, past: Offset, size: () -> Float) {
        val start = size()
        val splitter = onNodeWithTag(tag, useUnmergedTree = true)
        splitter.performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(past / 10f) }
        }
        waitForIdle()
        val limit = size()
        assertTrue(abs(limit - start) > 0.01f, "$tag moved: $limit from $start")
        splitter.performMouseInput { moveBy(-past / 10f) }
        waitForIdle()
        assertEquals(limit, size(), "$tag waits at its limit until the pointer is back at it")
        repeat(9) {
            splitter.performMouseInput { moveBy(-past / 10f) }
            waitForIdle()
        }
        splitter.performMouseInput { release() }
        settle()
        assertEquals(start, size(), abs(start) * 0.01f, "$tag is back under the pointer")
    }

    @Test
    fun `the inspector divider dragged past its limit waits there until the pointer is back`() = runComposeUiTest {
        val studio = showStudio()
        dragPastLimitAndBack(inspectorSplitter, Offset(-600f, 0f)) { studio.workspace.inspectorWidthDp }
        assertEquals(studio.workspace.inspectorWidthDp, studio.savedInspectorWidths.last())
    }

    @Test
    fun `the timeline divider dragged past its limit waits there until the pointer is back`() = runComposeUiTest {
        val studio = showStudio()
        press(studio.workspace, StudioActions.Timeline)
        dragPastLimitAndBack(dockSplitter, Offset(0f, -600f)) { studio.timeline.splitFraction }
    }

    @Test
    fun `the layer column divider dragged past its limit waits there until the pointer is back`() = runComposeUiTest {
        val workspace = showStudio().workspace
        press(workspace, StudioActions.Timeline)
        dragPastLimitAndBack(layerSplitter, Offset(600f, 0f)) { workspace.timelineController.viewport.layerColumnWidthDp }
    }

    @Test
    fun `the Issues divider dragged past its limit waits there until the pointer is back`() = runComposeUiTest {
        press(showStudio().workspace, StudioActions.Issues)
        dragPastLimitAndBack(issuesSplitter, Offset(0f, -600f)) { range(issuesSplitter).current }
    }

    @Test
    fun `Up and Down from inside the inspector move the divider above Speaker Notes and save it`() = runComposeUiTest {
        val workspace = showStudio().workspace
        press(workspace, StudioActions.Inspector)
        press(workspace, StudioActions.Inspector)
        val notes = onNodeWithTag(StudioInspectorPaneTags.NOTES_PANE, useUnmergedTree = true)
        val start = notes.getBoundsInRoot().height
        val startFraction = workspace.speakerNotesSplitFraction

        press(workspace, StudioActions.ResizePanelUp)
        val taller = notes.getBoundsInRoot().height
        assertEquals(start.value + STUDIO_SPLITTER_KEY_STEP_DP, taller.value, 1f)
        // Saved like a drag, once the divider rests.
        mainClock.advanceTimeBy(SPEAKER_NOTES_SPLIT_PERSIST_DEBOUNCE_MS + 100)
        waitForIdle()
        assertTrue(workspace.speakerNotesSplitFraction < startFraction, "saved: ${workspace.speakerNotesSplitFraction}")

        press(workspace, StudioActions.ResizePanelDown)
        assertEquals(start.value, notes.getBoundsInRoot().height.value, 1f)
    }
}

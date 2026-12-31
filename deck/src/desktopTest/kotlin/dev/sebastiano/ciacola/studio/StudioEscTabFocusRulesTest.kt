package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.KeyInjectionScope
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineSelection
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import dev.sebastiano.ciacola.ui.shortcut.KeyboardShortcutsPanel
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioFocusRegionTracker
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.StudioShortcutReference
import dev.sebastiano.ciacola.ui.shortcut.escapeClearsQueryFirst
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.ui.component.TextField

/**
 * The Esc, Tab and focus rule of the Story window (#513, [StudioEscapeChain]): Space and K play with
 * the tracks collapsed, panels opened from the keyboard take focus and give it back to the stage,
 * Tab leaves multi-line fields, and Esc clears a filter before it closes its dialog. The Esc chain's
 * order is in [StudioEscapeHierarchyTest].
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class StudioEscTabFocusRulesTest {
    private val stage = "fake-stage"
    private val textField = "fake-text-field"

    private class Studio(
        val workspace: StudioWorkspaceController,
        val textInputs: AuthoringTextInputFocusTracker,
        val slideSurfaceFocus: FocusRequester,
    )

    /**
     * The Story window with a docked timeline whose tracks are collapsed, a Deck Theme dialog (drawn
     * inline, as there is no window to own it) and an Issues dock. With [dockedIssues], Issues opens as the docked tab under the stage (with its header tab
     * strip and Collapse button), as in Edit mode, instead of the standalone dock. With [slideSurface],
     * the stage sits in a focus target without focus semantics, as in the app: the slide surface.
     */
    private fun ComposeUiTest.showStudio(dockedIssues: Boolean = false, slideSurface: Boolean = false): Studio {
        val slideSurfaceFocus = FocusRequester()
        val document = loadFoundationTestDocument()
        val store = createLoadedTestDeckStore(document)
        val stageFocus = FocusRequester()
        var stageFocused = false
        val storyboard = buildDocumentStoryboard(session = RenderSession.forStill(document), config = DocumentRenderConfig())
        lateinit var workspace: StudioWorkspaceController
        // The Story window's text-input tracker; as in the app, Studio's undo keys read it.
        val textInputs = AuthoringTextInputFocusTracker()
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
                    initialInspectorWidthDp = 388f,
                    isTextInputActiveProvider = { textInputs.hasFocusedTextInput },
                )
            }
            val timelineWindow = rememberDocumentTimelineWindow(
                controller = timelineController,
                trailingPane = { StudioUnifiedInspectorPane(workspace = workspace, animatic = animatic, scope = scope) },
                initialDocked = true,
                initialExpanded = false,
                bottomDockHeaderLeading = if (dockedIssues) {
                    {
                        StudioBottomDockTabStrip(
                            issuesActive = workspace.issuesDockOpen,
                            errorCount = 0,
                            warningCount = 0,
                            onSelectTimeline = { workspace.issuesDockOpen = false },
                            onSelectIssues = { workspace.issuesDockOpen = true },
                        )
                    }
                } else {
                    null
                },
                bottomDockHeaderTrailing = if (dockedIssues && workspace.issuesDockOpen) {
                    { StudioBottomIssuesDockHeaderTrailing(workspace) }
                } else {
                    null
                },
                alternateBottomContent = if (dockedIssues && workspace.issuesDockOpen) {
                    { StudioBottomIssuesDockBody(workspace, animatic, scope) }
                } else {
                    null
                },
            )
            // As in the app: the timeline's focus recovery leaves Studio chrome (the App Bar, docks) alone.
            timelineWindow.suppressFocusRecoveryProvider = { workspace.chromeHasFocus }
            workspace.timelineWindow = timelineWindow
            CompositionLocalProvider(
                LocalStudioFocusRegionTracker provides workspace.focusRegions,
                LocalAuthoringTextInputTracker provides textInputs,
                LocalStudioSettingsDialogsDrawInline provides true,
            ) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(1_400.dp, 900.dp).studioKeyTestHost(workspace)) {
                        StudioShell(
                            workspace = workspace,
                            appBar = {},
                            themeSheet = { StudioDeckThemeDialog(workspace, onPickDeckFileToCopyThemes = null) },
                            issuesDock = if (dockedIssues) null else ({ StudioIssuesDock(workspace, animatic, scope) }),
                        ) {
                            timelineWindow.decorator.decorate {
                                val surface = if (slideSurface) {
                                    Modifier.focusRequester(slideSurfaceFocus).focusTarget()
                                } else {
                                    Modifier
                                }
                                Column(Modifier.fillMaxSize().then(surface)) {
                                    Box(
                                        Modifier.size(600.dp, 300.dp).focusRequester(stageFocus)
                                            .onFocusChanged { stageFocused = it.isFocused }.focusable().testTag(stage),
                                    )
                                    TextField(
                                        rememberTextFieldState(),
                                        Modifier.trackAuthoringTextInputFocus().testTag(textField),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle {
            workspace.isStageFocusedProvider = { stageFocused }
            workspace.onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } }
            stageFocus.requestFocus()
        }
        waitForIdle()
        return Studio(workspace, textInputs, slideSurfaceFocus)
    }

    private fun ComposeUiTest.focusedNode(): SemanticsNode? =
        onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()

    /** The test tags of the focused node and its ancestors, nearest first. */
    private fun ComposeUiTest.focusedTags(): List<String> =
        generateSequence(focusedNode()) { it.parent }.mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }.toList()

    private fun ComposeUiTest.press(block: KeyInjectionScope.() -> Unit) {
        onRoot().performKeyInput(block)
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
        press {
            fun down(index: Int) {
                if (index == held.size) pressKey(stroke.key) else withKeyDown(held[index]) { down(index + 1) }
            }
            down(0)
        }
    }

    @Test
    fun `Space and K play and pause with the tracks collapsed, and type into a focused text field`() = runComposeUiTest {
        val workspace = showStudio().workspace
        val timeline = workspace.timelineController
        assertFalse(workspace.isTimelineTracksOpen, "precondition: the tracks are collapsed")
        mainClock.autoAdvance = false

        onRoot().performKeyInput { pressKey(Key.Spacebar) }
        runOnIdle { assertTrue(timeline.isPlaying, "Space plays with the tracks collapsed") }
        onRoot().performKeyInput { pressKey(Key.Spacebar) }
        runOnIdle { assertFalse(timeline.isPlaying, "Space pauses") }
        onRoot().performKeyInput { pressKey(Key.K) }
        runOnIdle { assertTrue(timeline.isPlaying, "K plays with the tracks collapsed") }
        onRoot().performKeyInput { pressKey(Key.K) }
        runOnIdle { assertFalse(timeline.isPlaying, "K pauses") }

        mainClock.autoAdvance = true
        onNodeWithTag(textField).performClick()
        waitForIdle()
        onNodeWithTag(textField).performTextInput("a")
        onNodeWithTag(textField).performKeyInput { pressKey(Key.Spacebar); pressKey(Key.K) }
        waitForIdle()
        assertFalse(timeline.isPlaying, "Space and K type into a focused text field")
    }

    @Test
    fun `the Issues dock opened with its key takes focus, and Esc or the key closes it and focuses the stage`() =
        runComposeUiTest {
            val workspace = showStudio().workspace
            press(workspace, StudioActions.Issues)
            assertTrue(workspace.issuesDockOpen)
            assertTrue("ciacola-issues-dock" in focusedTags(), "the dock takes focus: ${focusedTags()}")

            press { pressKey(Key.Escape) }
            assertFalse(workspace.issuesDockOpen, "Esc closes the focused dock")
            assertEquals(stage, focusedTags().firstOrNull(), "the stage gets the keyboard back")

            press(workspace, StudioActions.Issues)
            assertTrue("ciacola-issues-dock" in focusedTags())
            press(workspace, StudioActions.Issues)
            assertFalse(workspace.issuesDockOpen)
            assertEquals(stage, focusedTags().firstOrNull(), "a toggle that closes the dock focuses the stage")
        }

    @Test
    fun `the Deck Theme dialog takes focus when it opens, and Esc gives the stage the keyboard back`() = runComposeUiTest {
        val workspace = showStudio().workspace
        press(workspace, StudioActions.DeckTheme)
        assertTrue(workspace.themeSheetOpen)
        assertTrue(StudioSettingsDialogTags.DECK_THEME in focusedTags(), "the dialog takes focus: ${focusedTags()}")
        press { pressKey(Key.Escape) }
        assertFalse(workspace.themeSheetOpen)
        assertEquals(stage, focusedTags().firstOrNull())

        // Opened any other way (the App Bar button, the menu), it takes focus too.
        runOnIdle { workspace.themeSheetOpen = true }
        mainClock.advanceTimeBy(500)
        waitForIdle()
        assertTrue(StudioSettingsDialogTags.DECK_THEME in focusedTags(), "the dialog takes focus: ${focusedTags()}")
    }

    @Test
    fun `a held Esc that closes a theme colour's picker keeps the Deck Theme dialog open`() = runComposeUiTest {
        val workspace = showStudio().workspace
        press(workspace, StudioActions.DeckTheme)
        onNodeWithTag("ciacola-doc-theme-color-swatch-accent", useUnmergedTree = true).performScrollTo().performClick()
        waitForIdle()

        // One physical press, held: each event goes to the picker while it is open, then to the dialog.
        val picker = "design-color-accent-popover"
        fun pickerIsOpen() = onAllNodesWithTag(picker, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        assertTrue(pickerIsOpen(), "precondition: the picker is open")
        for (type in List(4) { KeyEventType.KeyDown } + KeyEventType.KeyUp) {
            if (!pickerIsOpen() && !workspace.themeSheetOpen) break
            onNodeWithTag(if (pickerIsOpen()) picker else StudioSettingsDialogTags.DECK_THEME, useUnmergedTree = true)
                .performKeyPress(KeyEvent(Key.Escape, type))
            waitForIdle()
        }
        assertFalse(pickerIsOpen(), "Esc closes the picker")
        assertTrue(workspace.themeSheetOpen, "and the held key does not close the dialog under it")
    }

    @Test
    fun `the Deck Theme dialog closes with its Close button and its own key, and gives the stage the keyboard back`() =
        runComposeUiTest {
            val workspace = showStudio().workspace
            press(workspace, StudioActions.DeckTheme)
            // The button's click action, so no pointer stays over the window to show a tooltip.
            onNodeWithTag(StudioSettingsDialogTags.DECK_THEME_CLOSE).performSemanticsAction(SemanticsActions.OnClick)
            mainClock.advanceTimeBy(500)
            waitForIdle()
            assertFalse(workspace.themeSheetOpen, "the Close button closes the dialog")
            assertEquals(stage, focusedTags().firstOrNull(), "the stage gets the keyboard back")

            press(workspace, StudioActions.DeckTheme)
            assertTrue(workspace.themeSheetOpen)
            press(workspace, StudioActions.DeckTheme)
            assertFalse(workspace.themeSheetOpen, "the Deck Theme key closes the dialog it opened")
            assertEquals(stage, focusedTags().firstOrNull())
        }

    /** The slide surface around the stage takes the keyboard, as it does when it appears. The stage gets it back. */
    private fun ComposeUiTest.focusSlideSurface(studio: Studio) {
        runOnIdle {
            studio.slideSurfaceFocus.requestFocus()
            assertFalse(studio.workspace.isStageFocusedProvider(), "precondition: the stage lost the keyboard")
        }
        mainClock.advanceTimeBy(500)
        waitForIdle()
        assertEquals(stage, focusedTags().firstOrNull(), "the stage gets the keyboard back")
    }

    @Test
    fun `Esc in the Deck Theme dialog focuses the stage when the slide surface had the keyboard`() = runComposeUiTest {
        val studio = showStudio(slideSurface = true)
        focusSlideSurface(studio)
        press(studio.workspace, StudioActions.DeckTheme)
        assertTrue(StudioSettingsDialogTags.DECK_THEME in focusedTags(), "the dialog takes focus: ${focusedTags()}")
        press { pressKey(Key.Escape) }
        assertFalse(studio.workspace.themeSheetOpen)
        assertEquals(stage, focusedTags().firstOrNull(), "the stage gets the keyboard")
    }

    /**
     * This Studio draws no Insights dialog, so the Story window keeps its focus while the dialog is
     * open, as it does under a real modal window.
     */
    private fun ComposeUiTest.openAndCloseInsightsSettings(workspace: StudioWorkspaceController) {
        runOnIdle { workspace.openInsightsSettings() }
        waitForIdle()
        runOnIdle { workspace.closeInsightsSettings() }
        mainClock.advanceTimeBy(500)
        waitForIdle()
    }

    @Test
    fun `closing Insights Settings focuses the stage when the slide surface had the keyboard`() = runComposeUiTest {
        val studio = showStudio(slideSurface = true)
        focusSlideSurface(studio)
        openAndCloseInsightsSettings(studio.workspace)
        assertEquals(stage, focusedTags().firstOrNull(), "the stage gets the keyboard")
    }

    @Test
    fun `closing Insights Settings leaves the keyboard in the text field that had it`() = runComposeUiTest {
        val workspace = showStudio(slideSurface = true).workspace
        onNodeWithTag(textField).performClick()
        waitForIdle()
        assertTrue(textField in focusedTags(), "precondition: the text field has focus: ${focusedTags()}")
        openAndCloseInsightsSettings(workspace)
        assertTrue(textField in focusedTags(), "the text field keeps the keyboard: ${focusedTags()}")
    }

    @Test
    fun `Esc still works in the Story window after the Deck Theme dialog closes`() = runComposeUiTest {
        val workspace = showStudio().workspace
        press(workspace, StudioActions.DeckTheme)
        press { pressKey(Key.Escape) }
        assertFalse(workspace.themeSheetOpen)

        press(workspace, StudioActions.Issues)
        assertTrue("ciacola-issues-dock" in focusedTags(), "the Issues dock takes focus: ${focusedTags()}")
        press { pressKey(Key.Escape) }
        assertFalse(workspace.issuesDockOpen, "the next Esc reaches the Story window and closes the focused dock")
        assertEquals(stage, focusedTags().firstOrNull())
    }

    /**
     * The text in the editable field tagged [tag]. Number fields are covered in
     * [StudioSettingsDialogFieldEscTest]: the Deck Theme dialog has none.
     */
    private fun ComposeUiTest.fieldText(tag: String): String =
        onNode(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    /**
     * Types [draft] into the field tagged [tag] in the open Deck Theme dialog, then presses Esc. The
     * field reverts to its old text and gives up focus; the dialog keeps it, so the next [closeKey]
     * closes the dialog.
     */
    private fun ComposeUiTest.escRevertsFieldThenClosesDialog(
        workspace: StudioWorkspaceController,
        tag: String,
        draft: String,
        closeKey: () -> Unit,
    ) {
        val field = onNode(hasTestTag(tag), useUnmergedTree = true)
        field.performScrollTo().performClick()
        mainClock.advanceTimeBy(200)
        waitForIdle()
        val before = fieldText(tag)
        field.performTextReplacement(draft)
        waitForIdle()
        assertEquals(draft, fieldText(tag), "precondition: the draft is in the field")

        press { pressKey(Key.Escape) }
        assertEquals(before, fieldText(tag), "Esc reverts the field")
        assertTrue(workspace.themeSheetOpen, "the first Esc only leaves the field")
        assertTrue(tag !in focusedTags(), "Esc leaves the field: ${focusedTags()}")

        closeKey()
        assertFalse(workspace.themeSheetOpen, "the next key closes the dialog")
        assertEquals(stage, focusedTags().firstOrNull(), "the stage gets the keyboard back")
    }

    @Test
    fun `Esc in a colour field of the Deck Theme dialog reverts it, and the next Esc closes the dialog`() =
        runComposeUiTest {
            val workspace = showStudio().workspace
            press(workspace, StudioActions.DeckTheme)
            escRevertsFieldThenClosesDialog(workspace, "ciacola-doc-theme-color-accent", "#123456") {
                press { pressKey(Key.Escape) }
            }
        }

    @Test
    fun `Esc in a colour field of the Deck Theme dialog reverts it, and the Deck Theme key then closes the dialog`() =
        runComposeUiTest {
            val workspace = showStudio().workspace
            press(workspace, StudioActions.DeckTheme)
            escRevertsFieldThenClosesDialog(workspace, "ciacola-doc-theme-color-accent", "#123456") {
                press(workspace, StudioActions.DeckTheme)
            }
        }

    @Test
    fun `Undo and Redo in the Deck Theme dialog work while a text field in the Studio window keeps its focus`() =
        runComposeUiTest {
            val studio = showStudio()
            val workspace = studio.workspace
            val store = workspace.store
            press(workspace, StudioActions.DeckTheme)
            assertTrue(workspace.themeSheetOpen)
            // The dialog opened from the View menu while a Studio text field had focus. A real modal
            // dialog leaves that field focused, so the Studio window's tracker still counts it.
            runOnIdle { studio.textInputs.onFocusAcquired() }
            assertTrue(runOnIdle { workspace.isTextInputActiveProvider() })
            onNodeWithTag("ciacola-doc-theme-tab-typography").performClick()
            waitForIdle()
            val before = runOnIdle { workspace.themeController.currentThemeSpec().typography }
            onNodeWithText("Italic").performScrollTo().performClick()
            mainClock.advanceTimeBy(500)
            waitForIdle()
            val edited = runOnIdle { workspace.themeController.currentThemeSpec().typography }
            assertTrue(edited != before, "precondition: the edit lands in the deck")
            assertTrue(runOnIdle { store.canUndo })

            press(workspace, StudioActions.Undo)
            assertEquals(before, runOnIdle { workspace.themeController.currentThemeSpec().typography }, "Undo reverts the edit")
            press(workspace, StudioActions.Redo)
            assertEquals(edited, runOnIdle { workspace.themeController.currentThemeSpec().typography }, "Redo applies it again")
            assertTrue(workspace.themeSheetOpen, "Undo and Redo keep the dialog open")
        }

    @Test
    fun `Undo in a focused colour field of the Deck Theme dialog undoes the typing, not the deck`() = runComposeUiTest {
        val workspace = showStudio().workspace
        val store = workspace.store
        press(workspace, StudioActions.DeckTheme)
        // One deck edit to undo, so a wrong Undo would show.
        onNodeWithTag("ciacola-doc-theme-tab-typography").performClick()
        waitForIdle()
        onNodeWithText("Italic").performScrollTo().performClick()
        mainClock.advanceTimeBy(500)
        waitForIdle()
        val history = runOnIdle { store.undoHistoryLabels() }
        val typography = runOnIdle { workspace.themeController.currentThemeSpec().typography }
        onNodeWithTag("ciacola-doc-theme-tab-colors").performClick()
        waitForIdle()

        val tag = "ciacola-doc-theme-color-accent"
        val field = onNode(hasTestTag(tag), useUnmergedTree = true)
        field.performScrollTo().performClick()
        waitForIdle()
        assertTrue(tag in focusedTags(), "precondition: the colour field has focus: ${focusedTags()}")
        press(workspace, StudioActions.Undo)
        assertEquals(history, runOnIdle { store.undoHistoryLabels() }, "Undo in the field leaves the deck's undo stack alone")
        assertEquals(typography, runOnIdle { workspace.themeController.currentThemeSpec().typography })
        assertTrue(tag in focusedTags(), "the field keeps focus: ${focusedTags()}")
    }

    @Test
    fun `an edit in the Deck Theme dialog lands in the deck as one undo step, and Undo in the dialog reverts it`() =
        runComposeUiTest {
            val workspace = showStudio().workspace
            val store = workspace.store
            val before = runOnIdle { store.undoHistoryLabels() }
            press(workspace, StudioActions.DeckTheme)
            onNodeWithTag("ciacola-doc-theme-tab-typography").performClick()
            waitForIdle()
            val italicBefore = runOnIdle { workspace.themeController.currentThemeSpec().typography }
            onNodeWithText("Italic").performScrollTo().performClick()
            mainClock.advanceTimeBy(500)
            waitForIdle()
            val after = runOnIdle { store.undoHistoryLabels() }
            assertEquals(before.size + 1, after.size, "one edit is one undo step: $before -> $after")
            assertTrue(runOnIdle { workspace.themeController.currentThemeSpec().typography } != italicBefore, "the edit lands in the deck")

            press(workspace, StudioActions.Undo)
            assertTrue(workspace.themeSheetOpen, "Undo keeps the dialog open")
            assertEquals(before, runOnIdle { store.undoHistoryLabels() }, "Undo in the dialog reverts the one step")
            assertEquals(italicBefore, runOnIdle { workspace.themeController.currentThemeSpec().typography })
        }

    @Test
    fun `the Inspector opened with its key takes focus past its divider, and closing it focuses the stage`() =
        runComposeUiTest {
            val workspace = showStudio().workspace
            assertTrue(workspace.isInspectorVisible, "precondition: the inspector shows")
            press(workspace, StudioActions.Inspector)
            assertFalse(workspace.isInspectorVisible)
            assertEquals(stage, focusedTags().firstOrNull())
            press { pressKey(Key.Tab) }
            assertFalse(
                "ciacola-studio-inspector-splitter" in focusedTags(),
                "the first Tab after a toggle is not the divider: ${focusedTags()}",
            )

            runOnIdle { workspace.onRestoreStageFocus?.invoke() }
            waitForIdle()
            press(workspace, StudioActions.Inspector)
            assertTrue(workspace.isInspectorVisible)
            val tags = focusedTags()
            assertTrue("ciacola-studio-unified-inspector" in tags, "the inspector takes focus: $tags")
            assertFalse("ciacola-studio-inspector-splitter" in tags, "not at its divider: $tags")

            press(workspace, StudioActions.Inspector)
            assertFalse(workspace.isInspectorVisible)
            assertEquals(stage, focusedTags().firstOrNull(), "closing the inspector focuses the stage")
        }

    private fun notesStore() = DeckDocumentStore(
        DeckDocument(id = "notes", slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(notes = "Hello"))))),
        initialLoad = DeckLoadState.Loaded,
    )

    @Test
    fun `Tab leaves Speaker Notes, the tab-character key types a tab, and Esc saves and leaves to the stage`() =
        runComposeUiTest {
            val store = notesStore()
            val stageFocus = FocusRequester()
            var left by mutableStateOf(0)
            setKeymapContent {
                CompositionLocalProvider(LocalAuthoringTextInputTracker provides remember { AuthoringTextInputFocusTracker() }) {
                    CiacolaJewelTheme(isDark = true) {
                        Column(Modifier.size(360.dp, 400.dp)) {
                            Box(Modifier.size(20.dp).focusRequester(stageFocus).focusable().testTag(stage))
                            StudioSpeakerNotesPanel(
                                store = store,
                                slideId = "s1",
                                beatIndex = 0,
                                modifier = Modifier.size(360.dp, 200.dp),
                                onLeave = {
                                    left++
                                    stageFocus.requestFocus()
                                },
                            )
                            Box(Modifier.size(20.dp).focusable().testTag("after"))
                        }
                    }
                }
            }
            waitForIdle()
            val field = onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true)
            field.performClick()
            waitForIdle()
            field.performKeyInput { pressKey(Key.MoveEnd) }

            val stroke = assertNotNull(StudioKeymap.Default.strokeFor(StudioActions.InsertTabCharacter))
            field.performKeyInput { withKeyDown(if (stroke.alt) Key.AltLeft else Key.CtrlLeft) { pressKey(Key.Tab) } }
            waitForIdle()
            field.performTextInput("there")
            waitForIdle()
            assertEquals("Hello\tthere", notesText(), "the tab-character key types a tab")

            field.performKeyInput { pressKey(Key.Tab) }
            waitForIdle()
            assertEquals("Hello\tthere", notesText(), "Tab types nothing")
            assertEquals("after", focusedTags().firstOrNull(), "Tab moves on to the next control")

            onNodeWithTag("after").performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
            waitForIdle()
            assertTrue(SpeakerNotesPanelTags.FIELD in focusedTags(), "Shift+Tab comes back: ${focusedTags()}")

            field.performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            assertEquals(1, left, "Esc leaves the notes")
            assertEquals(stage, focusedTags().firstOrNull(), "for the stage")
            assertEquals("Hello\tthere", store.document.slides.single().beats.single().notes, "and saves them first")
        }

    private fun ComposeUiTest.notesText(): String =
        onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.EditableText].let(AnnotatedString::text)

    @Test
    fun `in Keyboard Shortcuts, the first Esc clears the search and the next one closes it`() = runComposeUiTest {
        var open by mutableStateOf(true)
        lateinit var query: TextFieldState
        setKeymapContent {
            query = rememberTextFieldState()
            val latch = remember { EscapeHoldLatch() }
            if (open) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(560.dp, 640.dp).onPreviewKeyEvent { escapeClearsQueryFirst(it, query, latch) { open = false } }) {
                        KeyboardShortcutsPanel(StudioShortcutReference.rows(), queryState = query)
                    }
                }
            }
        }
        waitForIdle()
        val search = onNodeWithTag("ciacola-shortcuts-search", useUnmergedTree = true)
        search.performTextInput("play")
        waitForIdle()
        assertEquals("play", query.text.toString())

        search.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals("", query.text.toString(), "the first Esc clears the search")
        assertTrue(open, "and keeps the dialog open")

        search.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertFalse(open, "Esc with no search text closes the dialog")
    }

    @Test
    fun `in Keyboard Shortcuts, a held Esc clears the search and keeps the dialog open`() = runComposeUiTest {
        var open by mutableStateOf(true)
        lateinit var query: TextFieldState
        setKeymapContent {
            query = rememberTextFieldState()
            val latch = remember { EscapeHoldLatch() }
            if (open) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(560.dp, 640.dp).onPreviewKeyEvent { escapeClearsQueryFirst(it, query, latch) { open = false } }) {
                        KeyboardShortcutsPanel(StudioShortcutReference.rows(), queryState = query)
                    }
                }
            }
        }
        waitForIdle()
        val search = onNodeWithTag("ciacola-shortcuts-search", useUnmergedTree = true)
        search.performTextInput("play")
        waitForIdle()
        fun escape(type: KeyEventType) {
            search.performKeyPress(KeyEvent(Key.Escape, type))
            waitForIdle()
        }

        // One physical press: the key-down, the auto-repeats while it is held, then the key-up.
        escape(KeyEventType.KeyDown)
        repeat(3) { escape(KeyEventType.KeyDown) }
        assertEquals("", query.text.toString(), "the held Esc clears the search")
        assertTrue(open, "and its repeats do not close the dialog")
        escape(KeyEventType.KeyUp)
        assertTrue(open, "nor does its key-up")

        // With no search text, the dialog closes on the key-up, so no repeat reaches the window below.
        escape(KeyEventType.KeyDown)
        repeat(3) { escape(KeyEventType.KeyDown) }
        assertTrue(open, "a held Esc with no search text waits for its key-up")
        escape(KeyEventType.KeyUp)
        assertFalse(open, "and closes the dialog on it")
    }

    @Test
    fun `Esc closes the docked Issues tab from its header, the Issues tab or the Collapse button`() = runComposeUiTest {
        val workspace = showStudio(dockedIssues = true).workspace
        for (header in listOf("ciacola-bottom-dock-tabs", "ciacola-issues-dock-close")) {
            runOnIdle { workspace.issuesDockOpen = true }
            waitForIdle()
            onNodeWithTag(header, useUnmergedTree = true).requestFocus()
            waitForIdle()
            assertTrue(header in focusedTags(), "precondition: $header has focus: ${focusedTags()}")
            assertTrue(workspace.issuesDockHasFocus, "focus on $header is focus in the Issues dock")

            press { pressKey(Key.Escape) }
            assertFalse(workspace.issuesDockOpen, "Esc with $header focused closes Issues")
            assertEquals(stage, focusedTags().firstOrNull(), "and the stage gets the keyboard back")
        }
    }

    @Test
    fun `a held Esc closes the focused docked Issues tab and keeps the selection`() = runComposeUiTest {
        val workspace = showStudio(dockedIssues = true).workspace
        val slide = workspace.store.document.slides.first()
        val timeline = workspace.timelineController
        val element = workspace.elementController
        val selections: List<Triple<String, () -> Unit, () -> Boolean>> = listOf(
            Triple(
                "build step",
                { timeline.selectBeatHeader(slide.id, beatIndex = 0) },
                { timeline.selection is DocumentTimelineSelection.BeatHeader },
            ),
            Triple(
                "stage element",
                { element.selectNode(slide.nodes.first().id) },
                { element.selectedNodeId == slide.nodes.first().id },
            ),
        )
        for ((selected, select, isSelected) in selections) {
            for (focused in listOf("ciacola-bottom-dock-tabs", "ciacola-issues-dock-close", "ciacola-issues-dock")) {
                runOnIdle {
                    select()
                    workspace.issuesDockOpen = true
                    if (focused == "ciacola-issues-dock") workspace.pendingPanelFocus = StudioPanel.Issues
                }
                mainClock.advanceTimeBy(500)
                waitForIdle()
                if (focused != "ciacola-issues-dock") onNodeWithTag(focused, useUnmergedTree = true).requestFocus()
                waitForIdle()
                assertTrue(focused in focusedTags(), "precondition: $focused has focus: ${focusedTags()}")
                assertTrue(isSelected(), "precondition: the $selected is selected")

                // One physical press, held: the key-down, the auto-repeats, then the key-up.
                escape(KeyEventType.KeyDown)
                assertFalse(workspace.issuesDockOpen, "Esc with $focused focused closes Issues before it clears the $selected")
                repeat(3) { escape(KeyEventType.KeyDown) }
                assertTrue(isSelected(), "with $focused focused, the held Esc keeps the $selected")
                escape(KeyEventType.KeyUp)
            }
        }
    }

    @Test
    fun `a held Esc in the Layers list clears the selection and keeps the open loop timeline`() = runComposeUiTest {
        val workspace = showStudio().workspace
        val timeline = workspace.timelineController
        val element = workspace.elementController
        val node = workspace.store.document.slides.first().nodes.first()
        val loop = timeline.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first()
        runOnIdle {
            timeline.enterLoopSubComp(loop.loopId)
            element.selectNode(node.id)
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-layers-list", useUnmergedTree = true).requestFocus()
        waitForIdle()
        assertTrue("ciacola-doc-layers-list" in focusedTags(), "precondition: the Layers list has focus: ${focusedTags()}")
        assertEquals(node.id, element.selectedNodeId, "precondition: an element is selected")
        assertEquals(loop.loopId, timeline.activeSubCompLoopId, "precondition: a loop timeline is open")

        // One physical press, held: the key-down, the auto-repeats, then the key-up.
        escape(KeyEventType.KeyDown)
        assertEquals(null, element.selectedNodeId, "Esc clears the selected element first")
        repeat(3) { escape(KeyEventType.KeyDown) }
        assertEquals(loop.loopId, timeline.activeSubCompLoopId, "the held Esc keeps the loop timeline open")
        escape(KeyEventType.KeyUp)

        escape(KeyEventType.KeyDown)
        assertEquals(null, timeline.activeSubCompLoopId, "a second press leaves the loop timeline")
        escape(KeyEventType.KeyUp)
    }

    /**
     * Sends one `Esc` event of a held press. It does not advance the test clock, as real auto-repeats
     * come a few frames apart. The `OnceUntilRelease` and [EscapeHoldLatch] repeat latches expire
     * after 1.2 s of wall-clock time, not test-clock time, and advancing the clock renders the
     * Studio for that long. When the run is slow, a repeat would then arrive after the latch
     * expired and count as a new press.
     */
    private fun ComposeUiTest.escape(type: KeyEventType) {
        onRoot().performKeyPress(KeyEvent(Key.Escape, type))
        waitForIdle()
    }

    @Test
    fun `Esc in the Deck Theme dialog closes only the dialog, and the Issues dock below stays open`() = runComposeUiTest {
        val workspace = showStudio().workspace
        press(workspace, StudioActions.Issues)
        press(workspace, StudioActions.DeckTheme)
        assertTrue(workspace.themeSheetOpen && workspace.issuesDockOpen, "precondition: both surfaces are open")
        assertTrue(StudioSettingsDialogTags.DECK_THEME in focusedTags(), "the dialog has focus: ${focusedTags()}")

        // One physical press, held: the key-down, the auto-repeats, then the key-up.
        escape(KeyEventType.KeyDown)
        repeat(3) { escape(KeyEventType.KeyDown) }
        escape(KeyEventType.KeyUp)
        assertFalse(workspace.themeSheetOpen, "Esc closes the dialog")
        assertTrue(workspace.issuesDockOpen, "a held Esc closes the dialog only, never the dock below it")
    }
}

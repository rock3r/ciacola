@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.setContent
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorWindow
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintWindow
import dev.sebastiano.ciacola.theme.ReducedMotionMode
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import java.awt.event.InputEvent
import javax.swing.JCheckBoxMenuItem
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import javax.swing.JRadioButtonMenuItem
import javax.swing.KeyStroke
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.ExperimentalJewelApi

/**
 * The Studio menu bar, read from a real [JMenuBar]: one item per command, no key written into a
 * title, the Edit menu's element commands enabled only when they have something to act on, a key
 * press that runs its command once, and a menu click that runs however soon it follows the key.
 */
@OptIn(ExperimentalTestApi::class)
class StudioMenuShortcutsTest {

    private val actions = StudioMenuActions(
        onOpenDeck = {},
        onExportPdf = {},
        onExportVideo = {},
        onExportSlideImage = {},
        isExporting = false,
        reducedMotion = false,
        onToggleReducedMotion = {},
        ambientLoopsPaused = false,
        onToggleAmbientLoopsPaused = {},
    )

    private val sections = StudioMenuSections(
        stageWindowItems = {},
        deckItems = {},
        showItems = {},
        timelineItems = {},
        reviewItems = {},
        themeItems = {},
        linterItems = {},
        insightsSettingsItem = {},
        inspectorTabItems = {},
    )

    private fun workspace(): StudioWorkspaceController {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
    }

    /** Every item of [menu] and its submenus, with the path of menus that leads to it. */
    private fun items(menu: JMenu, path: String = menu.text): List<Pair<String, JMenuItem>> =
        (0 until menu.itemCount).mapNotNull { menu.getItem(it) }.flatMap { item ->
            if (item is JMenu) items(item, "$path ▸ ${item.text}") else listOf("$path ▸ ${item.text}" to item)
        }

    private fun JMenuBar.menu(title: String): JMenu = (0 until menuCount).map { getMenu(it) }.single { it.text == title }

    private fun JMenuBar.item(menu: String, title: String): JMenuItem =
        items(menu(menu)).single { it.first.endsWith("▸ $title") }.second

    @Test
    fun everyCommandHasOneItemAndNoTitleCarriesItsKey() = runComposeUiTest {
        val ws = workspace()
        ws.onTogglePresenter = {}
        ws.onToggleReviewInspect = {}
        ws.onToggleReviewPanel = {}
        val bar = JMenuBar()
        setContent {
            ws.timelineWindow = rememberDocumentTimelineWindow(controller = ws.timelineController, initialDocked = true)
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { StudioMenus(ws, actions, sections) }
                onDispose { composition.dispose() }
            }
        }
        waitForIdle()
        val all = (0 until bar.menuCount).flatMap { items(bar.getMenu(it)) }
        val titles = all.map { it.second.text }
        val keyInTitle = Regex("""\((F\d+|[⌘⇧⌥⌃].*|Ctrl.*|[A-Z.])\)$""")
        assertTrue(titles.none { keyInTitle.containsMatchIn(it) }, "No title writes its key: $titles")
        val repeated = titles.groupBy { it }.filterValues { it.size > 1 }.keys
        assertTrue(repeated.isEmpty(), "Each command has one menu item: $repeated in $titles")

        // One View item per panel, named as in the App Bar, each with its keymap accelerator.
        val view = items(bar.menu("View")).map { it.second.text }
        for (panel in listOf(
            StudioActions.Timeline,
            StudioActions.DetachedTimeline,
            StudioActions.DeckTheme,
            StudioActions.Issues,
            StudioActions.PresenterView,
            StudioActions.SwitchReviewEdit,
            StudioActions.ReviewPanel,
        )) {
            assertTrue(panel.title in view, "View lists ${panel.title}: $view")
            assertNotNull(bar.item("View", panel.title).accelerator, "${panel.title} shows its key as an accelerator")
        }
        val addTransition = bar.item("Edit", StudioActions.AddTransition.title)
        assertNotNull(addTransition.accelerator, "Add Transition… shows its key")
        assertTrue(addTransition.isEnabled, "the first slide has a slide after it")
        runOnIdle { addTransition.doClick() }
        waitForIdle()
        assertEquals(StudioInspectorTab.Animate, ws.activeTab, "Add Transition… opens the Animate tab")
        assertNotNull(ws.timelineController.transitionPickerRequest, "and asks the transition's Type picker to open")
    }

    @Test
    fun reviewModeAndTheF3SwitchHaveNamesThatSayWhatEachDoes() = runComposeUiTest {
        val ws = workspace()
        ws.onToggleReviewInspect = ws::toggleReviewMode
        val bar = JMenuBar()
        setContent {
            ws.timelineWindow = rememberDocumentTimelineWindow(controller = ws.timelineController, initialDocked = true)
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { StudioMenus(ws, actions, sections) }
                onDispose { composition.dispose() }
            }
        }
        waitForIdle()
        val view = items(bar.menu("View")).map { it.second.text }
        assertTrue("Toggle Review Mode" !in view, "The old name is gone: $view")
        assertEquals("Switch Between Review and Edit", StudioActions.SwitchReviewEdit.title)

        // View ▸ Review Mode is one of the three mode radios and only switches to Review.
        val reviewMode = bar.item("View", StudioActions.ReviewMode.title)
        assertTrue(reviewMode is JRadioButtonMenuItem, "Review Mode is a mode radio")
        // The F3 item is a command with no tick of its own, and its key comes from the registry.
        val switch = bar.item("View", StudioActions.SwitchReviewEdit.title)
        assertFalse(switch is JCheckBoxMenuItem || switch is JRadioButtonMenuItem, "the F3 item is a plain command")
        val f3 = assertNotNull(ws.keymap.strokeFor(StudioActions.SwitchReviewEdit))
        assertEquals(f3.key.nativeKeyCode, switch.accelerator?.keyCode, "the F3 item shows its registry key")

        assertEquals(StudioMode.Edit, ws.mode)
        runOnIdle { switch.doClick() }
        waitForIdle()
        assertEquals(StudioMode.Review, ws.mode, "the F3 item switches to Review")
        runOnIdle { reviewMode.doClick() }
        waitForIdle()
        assertEquals(StudioMode.Review, ws.mode, "Review Mode keeps Review")
        runOnIdle { switch.doClick() }
        waitForIdle()
        assertEquals(StudioMode.Edit, ws.mode, "the F3 item switches back to Edit")
    }

    @Test
    fun editItemsFollowTheSelectionAndShowKeysOnlyWhileTheStageOwnsThem() = runComposeUiTest {
        val ws = workspace()
        var stageFocused = false
        ws.isStageFocusedProvider = { stageFocused }
        val bar = JMenuBar()
        setContent {
            ws.timelineWindow = rememberDocumentTimelineWindow(controller = ws.timelineController, initialDocked = true)
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { StudioMenus(ws, actions, sections) }
                onDispose { composition.dispose() }
            }
        }
        waitForIdle()
        val selectionItems = listOf("Cut", "Copy", "Duplicate", "Delete")
        for (title in selectionItems) assertFalse(bar.item("Edit", title).isEnabled, "$title is off with nothing selected")
        val arrange = bar.menu("Edit").let { edit -> (0 until edit.itemCount).mapNotNull { edit.getItem(it) }.single { it.text == "Arrange" } }
        assertFalse(arrange.isEnabled, "Arrange is off with nothing selected")
        assertTrue(bar.item("Edit", "Select All").isEnabled, "Select All needs no selection")

        val slide = assertNotNull(ws.elementController.activeSlide())
        runOnIdle { ws.elementController.selectNode(slide.nodes.first().id) }
        waitForIdle()
        for (title in selectionItems) {
            assertTrue(bar.item("Edit", title).isEnabled, "$title is on with a selection")
            assertNull(bar.item("Edit", title).accelerator, "$title leaves its key alone while the stage has no focus")
        }

        runOnIdle {
            stageFocused = true
            ws.elementController.selectNode(slide.nodes.last().id)
        }
        waitForIdle()
        for (title in selectionItems) assertNotNull(bar.item("Edit", title).accelerator, "$title shows its key while the stage owns it")
        assertTrue(bar.item("Edit", "Bring to Front").isEnabled || bar.item("Edit", "Send to Back").isEnabled)
    }

    @Test
    fun cutDuplicateAndDeleteAreOffWhileTheStageShowsNothingThatIsSelected() = runComposeUiTest {
        val ws = workspace()
        val element = ws.elementController
        val slide = ws.store.document.slides.first { it.nodes.size > 1 && it.beats.size > 1 && it.reprise == null }
        val late = slide.nodes.last().id
        val shown = slide.nodes.first().id
        ws.store.edit("Enter late") { doc ->
            fun NodeSpec.withBuilds(builds: List<Build>) = copy(builds = builds)
            doc.copy(
                slides = doc.slides.map { s ->
                    if (s.id != slide.id) return@map s
                    s.copy(
                        nodes = s.nodes.map {
                            when (it.id) {
                                late -> it.withBuilds(listOf(Build.Enter(beat = 1, effect = "dissolve")))
                                shown -> it.withBuilds(emptyList())
                                else -> it
                            }
                        },
                    )
                },
            )
        }
        element.selectLocation(slide.id, 0)
        element.selectNode(late)
        val bar = menuBar(ws)
        val edits = listOf("Cut", "Duplicate", "Delete")
        for (title in edits) assertFalse(bar.item("Edit", title).isEnabled, "$title is off: the element enters on the next step")

        runOnIdle { element.selectNodes(setOf(late, shown), primaryId = late) }
        waitForIdle()
        for (title in edits) assertTrue(bar.item("Edit", title).isEnabled, "$title is on: one of the two shows")

        runOnIdle {
            element.selectNode(late)
            element.selectLocation(slide.id, 1)
        }
        waitForIdle()
        for (title in edits) assertTrue(bar.item("Edit", title).isEnabled, "$title is on: this step shows it")
    }

    /** Puts the menu bar of [ws] in a real [JMenuBar]. */
    private fun ComposeUiTest.menuBar(ws: StudioWorkspaceController): JMenuBar {
        val bar = JMenuBar()
        setContent {
            ws.timelineWindow = rememberDocumentTimelineWindow(controller = ws.timelineController, initialDocked = true)
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { StudioMenus(ws, actions, sections) }
                onDispose { composition.dispose() }
            }
        }
        waitForIdle()
        return bar
    }

    @Test
    fun slideItemsLeaveTheirKeysToACapturedKeyboardSpecimen() = runComposeUiTest {
        val ws = workspace()
        val capture = DocumentKeyboardCaptureController()
        ws.keyboardController = capture
        val bar = menuBar(ws)
        val withKeys = StudioActions.SlideOperations.filter { ws.keymap.strokeFor(it) != null }.map { it.title }
        assertTrue(StudioActions.DuplicateSlide.title in withKeys, "Duplicate Slide has a key: $withKeys")
        for (title in withKeys) assertNotNull(bar.item("Edit", title).accelerator, "$title shows its key")

        runOnIdle { capture.enterInteractive("s1", "keys") }
        waitForIdle()
        for (title in withKeys) assertNull(bar.item("Edit", title).accelerator, "$title leaves its key to the specimen")
        assertTrue(bar.item("Edit", StudioActions.DuplicateSlide.title).isEnabled, "the item still works with a click")

        runOnIdle { capture.exitInteractive() }
        waitForIdle()
        for (title in withKeys) assertNotNull(bar.item("Edit", title).accelerator, "$title shows its key again")
    }

    @Test
    fun moveSlideItemsAreOffWhereTheSlideCannotMove() = runComposeUiTest {
        val ws = workspace()
        val playing = ws.store.document.slides.filterNot { it.skipped }
        assertTrue(playing.size >= 3, "the deck has a first, a middle and a last slide")
        ws.timelineController.updatePresentedLocation(playing.first().id, sceneIndex = 0, beatIndex = 0)
        val bar = menuBar(ws)
        fun assertMoves(slideId: String, up: Boolean, down: Boolean) {
            assertEquals(slideId, ws.presentedSlideId)
            assertEquals(up, bar.item("Edit", StudioActions.MoveSlideUp.title).isEnabled, "Move Slide Up on $slideId")
            assertEquals(down, bar.item("Edit", StudioActions.MoveSlideDown.title).isEnabled, "Move Slide Down on $slideId")
        }
        assertMoves(playing.first().id, up = false, down = true)

        runOnIdle { ws.timelineController.updatePresentedLocation(playing[1].id, sceneIndex = 1, beatIndex = 0) }
        waitForIdle()
        assertMoves(playing[1].id, up = true, down = true)

        runOnIdle { ws.timelineController.updatePresentedLocation(playing.last().id, sceneIndex = playing.lastIndex, beatIndex = 0) }
        waitForIdle()
        assertMoves(playing.last().id, up = true, down = false)
    }

    @Test
    fun aKeyPressRunsOnceAndAMenuClickRightAfterItRuns() = runComposeUiTest {
        val ws = workspace()
        ws.isStageFocusedProvider = { true }
        val bar = JMenuBar()
        val stageFocus = FocusRequester()
        setContent {
            ws.timelineWindow = rememberDocumentTimelineWindow(controller = ws.timelineController, initialDocked = true)
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { StudioMenus(ws, actions, sections) }
                onDispose { composition.dispose() }
            }
            Box(
                Modifier.size(600.dp, 400.dp).studioKeyTestHost(ws).focusRequester(stageFocus).focusable().testTag("stage"),
            )
        }
        waitForIdle()
        val slide = assertNotNull(ws.elementController.activeSlide())
        runOnIdle {
            ws.elementController.selectNode(slide.nodes.first().id)
            stageFocus.requestFocus()
        }
        waitForIdle()
        val before = assertNotNull(ws.elementController.activeSlide()).nodes.size

        // The stage's key binding takes the press and duplicates once.
        onNodeWithTag("stage").performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.D) } }
        waitForIdle()
        assertEquals(before + 1, assertNotNull(ws.elementController.activeSlide()).nodes.size, "one press duplicates once")

        // A click on Edit ▸ Duplicate straight after the key, with no wait, is a new command and runs.
        runOnIdle { bar.item("Edit", "Duplicate").doClick() }
        waitForIdle()
        assertEquals(before + 2, assertNotNull(ws.elementController.activeSlide()).nodes.size, "a menu click right after runs")

        // And a key press straight after the click runs too.
        onNodeWithTag("stage").performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.D) } }
        waitForIdle()
        assertEquals(before + 3, assertNotNull(ws.elementController.activeSlide()).nodes.size)
    }

    @Test
    fun theThemeAndLinterMenusLeaveTheirPanelAndLoopTogglesToView() = runComposeUiTest {
        val ws = workspace()
        var loopToggles = 0
        var motionMode = ReducedMotionMode.System
        val menuActions = StudioMenuActions(
            onOpenDeck = {},
            onExportPdf = {},
            onExportVideo = {},
            onExportSlideImage = {},
            isExporting = false,
            reducedMotion = false,
            onToggleReducedMotion = {},
            ambientLoopsPaused = false,
            onToggleAmbientLoopsPaused = { loopToggles++ },
        )
        val lintWindow = DocumentDeckLintWindow(controller = ws.lintController)
        val themeWindow = DocumentThemeInspectorWindow(controller = ws.themeController, onSelectMotionMode = { motionMode = it })
        val realSections = StudioMenuSections(
            stageWindowItems = {},
            deckItems = {},
            showItems = {},
            timelineItems = {},
            reviewItems = {},
            themeItems = { with(themeWindow) { Menu() } },
            linterItems = { with(lintWindow) { Menu() } },
            insightsSettingsItem = {},
            inspectorTabItems = {},
        )
        val bar = JMenuBar()
        setContent {
            ws.timelineWindow = rememberDocumentTimelineWindow(controller = ws.timelineController, initialDocked = true)
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { StudioMenus(ws, menuActions, realSections) }
                onDispose { composition.dispose() }
            }
        }
        waitForIdle()
        val all = (0 until bar.menuCount).flatMap { items(bar.getMenu(it)) }
        val titles = all.map { it.second.text }
        val repeated = titles.groupBy { it }.filterValues { it.size > 1 }.keys
        assertTrue(repeated.isEmpty(), "Each command has one menu item, with the Theme and Check for Issues menus in: $repeated in $titles")

        // The Check for Issues menu keeps its checks; showing the panel is View ▸ Issues.
        val linter = all.filter { it.first.startsWith("Deck ▸ Check for Issues ▸ ") }.map { it.second.text }
        assertTrue(linter.isNotEmpty() && linter.none { "Linter" in it || "Issues" in it }, "Check for Issues lists only its checks: $linter")
        val issues = bar.item("View", StudioActions.Issues.title)
        val issuesKey = assertNotNull(ws.keymap.strokeFor(StudioActions.Issues), "Issues has a registry key")
        var modifiers = 0
        if (issuesKey.ctrl) modifiers = modifiers or InputEvent.CTRL_DOWN_MASK
        if (issuesKey.meta) modifiers = modifiers or InputEvent.META_DOWN_MASK
        if (issuesKey.alt) modifiers = modifiers or InputEvent.ALT_DOWN_MASK
        if (issuesKey.shift) modifiers = modifiers or InputEvent.SHIFT_DOWN_MASK
        val expected = KeyStroke.getKeyStroke(issuesKey.key.nativeKeyCode, modifiers)
        assertEquals(expected, issues.accelerator, "View ▸ Issues shows the registry key")
        assertTrue(issues.isEnabled)
        assertFalse(ws.issuesDockOpen)
        runOnIdle { issues.doClick() }
        waitForIdle()
        assertTrue(ws.issuesDockOpen, "View ▸ Issues opens the Issues panel")

        // Pause Ambient Loops is only in View, with the registry action's title.
        val loops = all.filter { it.second.text == StudioActions.PauseAmbientLoops.title }
        assertEquals(listOf("View ▸ ${StudioActions.PauseAmbientLoops.title}"), loops.map { it.first })
        runOnIdle { loops.single().second.doClick() }
        waitForIdle()
        assertEquals(1, loopToggles, "View ▸ Pause Ambient Loops runs its action once")

        // The motion setting stays in Theme ▸ Motion, named apart from View ▸ Reduced Motion.
        val motion = all.filter { it.first.startsWith("Deck ▸ Theme ▸ Motion ▸ ") }.map { it.second.text }
        assertEquals(listOf("Follow System (Full)", "Always Full Motion", "Always Reduced Motion"), motion)
        runOnIdle { bar.item("Deck", "Always Reduced Motion").doClick() }
        waitForIdle()
        assertEquals(ReducedMotionMode.Reduced, motionMode)
    }
}

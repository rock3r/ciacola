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
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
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
 * title, the Edit menu's element commands enabled only when they have something to act on, and an
 * accelerator that runs once when the stage's key binding sees the same press.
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
            StudioActions.ReviewInspect,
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
    fun aMenuAcceleratorAndTheStageBindingRunOncePerPress() = runComposeUiTest {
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

        // The macOS menu bar runs the accelerator, and the window's key binding sees the same press.
        runOnIdle { bar.item("Edit", "Duplicate").doClick() }
        onNodeWithTag("stage").performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.D) } }
        waitForIdle()
        assertEquals(before + 1, assertNotNull(ws.elementController.activeSlide()).nodes.size, "one press duplicates once")

        // A later press is a new command.
        mainClock.advanceTimeBy(1_000)
        Thread.sleep(300)
        onNodeWithTag("stage").performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.D) } }
        waitForIdle()
        assertEquals(before + 2, assertNotNull(ws.elementController.activeSlide()).nodes.size)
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
        assertTrue(repeated.isEmpty(), "Each command has one menu item, with the Theme and Linter menus in: $repeated in $titles")

        // The Linter menu keeps its checks; showing the panel is View ▸ Issues.
        val linter = all.filter { it.first.startsWith("Deck ▸ Linter ▸ ") }.map { it.second.text }
        assertTrue(linter.isNotEmpty() && linter.none { "Linter" in it || "Issues" in it }, "Linter lists only its checks: $linter")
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

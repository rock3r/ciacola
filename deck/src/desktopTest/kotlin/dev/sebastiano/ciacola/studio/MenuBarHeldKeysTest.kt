package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.setContent
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioKeyPresses
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioCommandGate
import dev.sebastiano.ciacola.ui.shortcut.StudioKeyPresses
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.StudioShortcutRoot
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import java.awt.event.InputEvent
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.ExperimentalJewelApi

/**
 * The menu bar takes a key that no Compose content handled. While a slide leaves the stage nothing in
 * the window has the focus, so a repeat of the held key can go straight to the menu bar.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalJewelApi::class)
class MenuBarHeldKeysTest {
    private var now = 10_000L
    private var currentEvent: java.awt.event.KeyEvent? = null
    private val store = createLoadedTestDeckStore()
    private val workspace = StudioWorkspaceController(
        store = store,
        timelineController = DocumentTimelineController(store = store),
        elementController = DocumentElementInspectorController(store = store),
        themeController = DocumentThemeInspectorController(store = store),
        lintController = DocumentDeckLintController(store = store),
        keymap = StudioKeymap(isMac = false),
        keyPresses = StudioKeyPresses { now },
        commandGate = StudioCommandGate(currentEvent = { currentEvent }),
    )
    private val bar = JMenuBar()
    private var fullscreen = false
    private val slideCount: Int get() = store.document.slides.size

    @Test
    fun aRepeatThatOnlyTheMenuBarSeesDoesNotDeleteAnotherSlide() = runComposeUiTest {
        showStudio()
        val before = slideCount
        val delete = item(StudioActions.DeleteSlide.title)
        assertTrue(before >= 4, "the deck has slides to delete")

        keyInWindow(KeyEventType.KeyDown, Key.Backspace, shift = true)
        assertEquals(before - 1, slideCount)
        keyInMenuBar(delete, Key.Backspace, shift = true)
        assertEquals(before - 1, slideCount, "the repeat belongs to the press that deleted a slide")
        keyInWindow(KeyEventType.KeyUp, Key.Backspace, shift = true)

        keyInMenuBar(delete, Key.Backspace, shift = true)
        assertEquals(before - 2, slideCount, "a new press that only the menu bar sees works")
        keyInWindow(KeyEventType.KeyDown, Key.Backspace, shift = true)
        assertEquals(before - 2, slideCount, "its repeats do nothing in the window either")
        keyInWindow(KeyEventType.KeyUp, Key.Backspace, shift = true)

        keyInWindow(KeyEventType.KeyDown, Key.Backspace, shift = true)
        runOnIdle { delete.doClick() }
        assertEquals(before - 4, slideCount, "a click on the item always works")
    }

    @Test
    fun aHeldFullscreenKeyChangesTheWindowOnce() = runComposeUiTest {
        showStudio()
        val item = item("Fullscreen")
        fun hold() {
            repeat(4) {
                // The menu bar sees a key only when the window did not take it.
                if (!keyInWindow(KeyEventType.KeyDown, Key.P, alt = true)) keyInMenuBar(item, Key.P, alt = true)
            }
            keyInWindow(KeyEventType.KeyUp, Key.P, alt = true)
        }
        hold()
        assertEquals(true, fullscreen, "a held key goes full screen and stays there")
        hold()
        assertEquals(false, fullscreen, "the next press goes back")
    }

    private fun ComposeUiTest.showStudio() {
        val actions = StudioMenuActions(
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
        val sections = StudioMenuSections(
            stageWindowItems = {
                Item("Fullscreen") {
                    workspace.runCommand(StudioActions.Fullscreen, StudioCommandGate.Origin.Menu) { fullscreen = !fullscreen }
                }
            },
            deckItems = {},
            showItems = {},
            timelineItems = {},
            reviewItems = {},
            themeItems = {},
            linterItems = {},
            insightsSettingsItem = {},
            inspectorTabItems = {},
        )
        workspace.showSlide(store.document.slides.first().id)
        setContent {
            workspace.timelineWindow = rememberDocumentTimelineWindow(controller = workspace.timelineController, initialDocked = true)
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { StudioMenus(workspace, actions, sections) }
                onDispose { composition.dispose() }
            }
            CompositionLocalProvider(LocalStudioKeyPresses provides workspace.keyPresses) {
                StudioShortcutRoot(rememberStudioShortcutHost(workspace.keymap), Modifier.size(200.dp)) {
                    Box(Modifier.studioCommandBindings(workspace).size(100.dp).testTag("window").focusable())
                }
            }
        }
        onNodeWithTag("window").requestFocus()
        waitForIdle()
    }

    private fun ComposeUiTest.keyInWindow(type: KeyEventType, key: Key, shift: Boolean = false, alt: Boolean = false): Boolean {
        now += 60
        val event = KeyEvent(key, type, isCtrlPressed = true, isShiftPressed = shift, isAltPressed = alt)
        return onNodeWithTag("window").performKeyPress(event).also { waitForIdle() }
    }

    /** Swing clicks [item] while it dispatches the key-down of its accelerator. */
    private fun ComposeUiTest.keyInMenuBar(item: JMenuItem, key: Key, shift: Boolean = false, alt: Boolean = false) {
        now += 60
        val modifiers = InputEvent.CTRL_DOWN_MASK or
            (if (shift) InputEvent.SHIFT_DOWN_MASK else 0) or
            (if (alt) InputEvent.ALT_DOWN_MASK else 0)
        currentEvent = java.awt.event.KeyEvent(
            JPanel(),
            java.awt.event.KeyEvent.KEY_PRESSED,
            now,
            modifiers,
            key.nativeKeyCode,
            java.awt.event.KeyEvent.CHAR_UNDEFINED,
            java.awt.event.KeyEvent.KEY_LOCATION_STANDARD,
        )
        runOnIdle { item.doClick() }
        currentEvent = null
        waitForIdle()
    }

    private fun item(title: String): JMenuItem {
        fun items(menu: JMenu): List<JMenuItem> = (0 until menu.itemCount).mapNotNull { menu.getItem(it) }
            .flatMap { if (it is JMenu) items(it) else listOf(it) }
        return (0 until bar.menuCount).flatMap { items(bar.getMenu(it)) }.single { it.text == title }
    }
}

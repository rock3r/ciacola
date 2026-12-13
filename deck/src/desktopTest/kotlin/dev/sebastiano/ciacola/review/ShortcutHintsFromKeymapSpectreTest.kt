package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.qa.defaultSpectreCaptureDir
import dev.sebastiano.ciacola.qa.qaAutomatorRule
import dev.sebastiano.ciacola.qa.runOnEdt
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelWindow
import dev.sebastiano.ciacola.ui.decorateInTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import java.awt.Rectangle
import java.awt.Window
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import javax.swing.JMenu
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import org.junit.Rule

/**
 * Shortcut hints read from the keymap in real windows: the Review HUD's timeline toggle tooltip shows
 * the Timeline binding, not the clicker's F5, and the Timeline window's menu writes no key into a title.
 */
@OptIn(ExperimentalJewelApi::class)
class ShortcutHintsFromKeymapSpectreTest {

    @get:Rule
    val automatorRule = qaAutomatorRule()

    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    @Test
    fun hudTooltipAndTimelineMenuShowTheKeymapBindings(): Unit = runSpectreTest {
        val automator = automatorRule.automator
        val keymap = StudioKeymap.Default
        val timelineKey = assertNotNull(keymap.shortcutText(StudioActions.Timeline))
        val detachedKey = assertNotNull(keymap.shortcutText(StudioActions.DetachedTimeline))
        val previousFlag = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        val dir = Files.createTempDirectory("ciacola-shortcut-hints")
        val reviewStore = reviewStores.track(ReviewCommentStore(storyboardDir = dir.resolve(".storyboard"), workspaceRoot = dir))
        val windowRef = AtomicReference<ComposeWindow?>()
        val exitRef = AtomicReference<(() -> Unit)?>()
        thread(name = "shortcut-hints-from-keymap", isDaemon = true) {
            application(exitProcessOnExit = false) {
                exitRef.set(::exitApplication)
                CiacolaJewelWindow(
                    onCloseRequest = ::exitApplication,
                    state = rememberWindowState(position = WindowPosition(80.dp, 60.dp), size = DpSize(960.dp, 600.dp)),
                    title = "Shortcut hints",
                ) {
                    windowRef.set(window)
                    val deckStore = remember { createLoadedTestDeckStore() }
                    val timelineController = remember { DocumentTimelineController(deckStore) }
                    val timelineWindow = rememberDocumentTimelineWindow(controller = timelineController)
                    MenuBar { Menu("Window") { with(timelineWindow) { Menu() } } }

                    val coordinator = rememberReviewStageCoordinator()
                    val deck = remember {
                        buildFoundationTestStoryboard(stageDecorator = coordinator.stageDecorator)
                    }
                    val animatic = rememberAnimatic(storyboard = { deck })
                    val review = rememberSlideReviewWindow(
                        animatic = animatic,
                        store = reviewStore,
                        stageCoordinator = coordinator,
                        onToggleTimeline = {},
                    )
                    review.decorator.decorateInTheme(isDark = true) {
                        Box(Modifier.fillMaxSize()) { Easel(animatic) }
                    }
                }
            }
        }
        try {
            automator.waitUntil(description = "window shown", timeout = 15.seconds) { windowRef.get()?.isShowing == true }
            val window = checkNotNull(windowRef.get())

            // The Review HUD's timeline toggle: description, then the keymap's binding in info text.
            val toggle = automator.waitForNode(tag = "ciacola-hud-toggle-timeline", timeout = 15.seconds)
            automator.moveTo(toggle)
            val shortcut = automator.waitForNode(tag = "ciacola-tooltip-shortcut", timeout = 10.seconds)
            assertEquals(timelineKey, shortcut.text, "HUD timeline tooltip shortcut")
            assertEquals(
                "Toggle Timeline",
                automator.findOneByTestTag("ciacola-tooltip-description")?.text,
                "HUD timeline tooltip description",
            )
            delay(400)
            capture(automator, window, "review-hud-timeline-tooltip.png")
            automator.moveTo(window.x + window.width / 2, window.y + window.height - 40)
            delay(300)

            // The Timeline window's items in the Window menu, read from the live Swing menu bar. Docking
            // and detaching are View ▸ Timeline Tracks and View ▸ Detached Timeline now (#512), so the
            // timeline's own menu has no duplicate of them and no key written into a title.
            val labels = runOnEdt {
                val menu = window.jMenuBar.getMenu(0) as JMenu
                (0 until menu.itemCount).mapNotNull { menu.getItem(it)?.text }
            }
            assertTrue("Zoom Timeline to Fit" in labels, "Window menu: $labels")
            assertTrue(labels.none { it.endsWith(")") }, "No item writes a key into its title: $labels")
            assertTrue(labels.none { timelineKey in it || detachedKey in it }, "Window menu: $labels")
            runOnEdt { (window.jMenuBar.getMenu(0) as JMenu).doClick(0) }
            delay(600)
            capture(automator, window, "timeline-window-menu.png")
            runOnEdt { (window.jMenuBar.getMenu(0) as JMenu).isPopupMenuVisible = false }
        } finally {
            exitRef.get()?.invoke()
            JewelFlags.useCustomPopupRenderer = previousFlag
        }
    }

    private fun runSpectreTest(block: suspend () -> Unit) =
        dev.sebastiano.spectre.testing.runSpectreTest(timeout = 120.seconds) { block() }

    /** Saves the screen under the window (and its popups) when `CIACOLA_SPECTRE_CAPTURE_DIR` is set. */
    private suspend fun capture(automator: dev.sebastiano.spectre.core.ComposeAutomator, window: Window, name: String) {
        val dir = defaultSpectreCaptureDir() ?: return
        automator.waitForIdle()
        val bounds = runOnEdt { Rectangle(window.bounds) }
        ImageIO.write(automator.screenshot(bounds), "png", File(dir, name))
    }
}

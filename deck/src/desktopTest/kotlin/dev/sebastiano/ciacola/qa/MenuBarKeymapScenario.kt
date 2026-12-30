package dev.sebastiano.ciacola.qa

import androidx.compose.ui.input.key.nativeKeyCode
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.core.RobotDriver
import java.awt.Frame
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.JCheckBoxMenuItem
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.KeyStroke
import javax.swing.MenuElement
import javax.swing.MenuSelectionManager
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke

/**
 * The scenario of [MenuBarKeymapSpectreTest]. It runs in its own JVM and starts the real application
 * (`main`) with the menu bar drawn in the Story window, so the test reads and opens the real menus.
 * It drives the app with Spectre's synthetic input only, so it never takes the screen or the keyboard.
 *
 * It checks that each command has one menu item in the whole menu bar (the Theme and Check for Issues menus
 * included), that View ▸ Issues shows the key from the keymap registry, and that each key of Issues
 * and the menu item each open and close the Issues panel once, also when the click comes straight
 * after the key. It checks the name of the `F3` command and saves the open menus as images in both
 * deck themes.
 *
 * Arguments: the folder for the menu images. The JVM exits with 0 when every check passes. Otherwise
 * it prints the failure and exits with 1.
 */
object MenuBarKeymapScenario {

    @JvmStatic
    fun main(args: Array<String>) {
        val failure = runCatching {
            runBlocking { withTimeout(200.seconds) { MenuBarKeymapRun(File(args[0])).run() } }
        }.exceptionOrNull()
        if (failure == null) {
            println(PASSED)
            exitProcess(0)
        }
        failure.printStackTrace(System.out)
        exitProcess(1)
    }

    const val PASSED: String = "menu-bar-keymap-scenario: passed"
}

private class MenuBarKeymapRun(private val shots: File) {

    private val automator = ComposeAutomator.inProcess(robotDriver = RobotDriver.synthetic())
    private val keymap = StudioKeymap.Default

    suspend fun run() {
        thread(name = "ciacola-main", isDaemon = true) { dev.sebastiano.ciacola.main(emptyArray()) }
        checkNotNull(waitForTag("ciacola-app-bar-mode", timeoutMs = 60_000)) { "Studio did not open" }
        SwingUtilities.invokeAndWait {
            Window.getWindows().forEach { it.isAutoRequestFocus = false }
            storyWindow().setBounds(0, 30, 1500, 1000)
        }
        delay(1500)
        waitForTag("ciacola-warmup-pause", timeoutMs = 3_000)?.let { automator.click(it) }
        val bar = checkNotNull(waitFor(10_000) { onEdt { (storyWindow() as? JFrame)?.jMenuBar?.takeIf { it.menuCount > 0 } } }) {
            "The Story window has no menu bar"
        }

        // The menus as the author sees them, in the dark and the light deck theme.
        for (theme in listOf("dark", "light")) {
            onEdt { checkNotNull(item(bar, "Deck", "Theme", theme)) { "Deck ▸ Theme ▸ $theme" }.doClick(0) }
            delay(1_500)
            log("theme $theme, story bounds ${onEdt { storyWindow().bounds }}")
            menuShot(bar, "view-$theme", "View")
            menuShot(bar, "deck-linter-$theme", "Deck", "Check for Issues")
            menuShot(bar, "deck-theme-motion-$theme", "Deck", "Theme", "Motion")
        }

        // One item per command in the whole bar, and no title that writes its key.
        val all = onEdt { leaves(bar) }
        all.forEach { (path, menuItem) -> log("menu $path ${menuItem.accelerator ?: ""}") }
        val repeated = all.map { it.second.text }.groupBy { it }.filterValues { it.size > 1 }.keys
        assertTrue(repeated.isEmpty(), "Each command has one menu item: $repeated")
        val keyInTitle = Regex("""\((F\d+|[⌘⇧⌥⌃].*|Ctrl.*)\)$""")
        assertTrue(all.none { keyInTitle.containsMatchIn(it.second.text) }, "No title writes its key")
        val linter = all.filter { it.first.startsWith("Deck ▸ Check for Issues ▸ ") }.map { it.second.text }
        assertTrue(linter.isNotEmpty() && linter.none { "Linter" in it || "Issues" in it }, "Check for Issues lists only its checks: $linter")
        assertEquals(
            listOf("View ▸ ${StudioActions.PauseAmbientLoops.title}"),
            all.filter { it.second.text == StudioActions.PauseAmbientLoops.title }.map { it.first },
            "Pause Ambient Loops is only in View",
        )
        val issuesItem = onEdt { checkNotNull(item(bar, "View", StudioActions.Issues.title)) }
        val issuesStroke = checkNotNull(keymap.strokeFor(StudioActions.Issues))
        assertEquals(issuesStroke.toAwtKeyStroke(), onEdt { issuesItem.accelerator }, "View ▸ Issues shows the registry key")

        // Every key of Issues, pressed on the stage, opens and closes the panel once.
        focusStage()
        val strokes = keymap.keymap.shortcutsFor(StudioActions.Issues.id).filter { it.second == null }.map { it.first }
        log("Issues keys: ${strokes.map { it.displayText() }}")
        assertTrue(strokes.isNotEmpty(), "Issues has keys")
        for (stroke in strokes) {
            assertFalse(issuesShown(), "the Issues panel starts closed")
            pressKey(stroke)
            assertTrue(waitUntil { issuesShown() }, "${stroke.displayText()} opens the Issues panel")
            shot("issues-open-${stroke.key.nativeKeyCode}")
            delay(500)
            assertTrue(issuesShown(), "${stroke.displayText()} opens it once, so it stays open")
            focusStage()
            pressKey(stroke)
            assertTrue(waitUntil { !issuesShown() }, "${stroke.displayText()} closes the Issues panel")
        }

        // The menu item does the same, and the item's tick follows the panel.
        onEdt { issuesItem.doClick(0) }
        assertTrue(waitUntil { issuesShown() }, "View ▸ Issues opens the Issues panel")
        assertTrue(waitUntil { onEdt { issuesItem.isSelected } }, "View ▸ Issues is ticked while the panel is open")
        onEdt { issuesItem.doClick(0) }
        assertTrue(waitUntil { !issuesShown() }, "View ▸ Issues closes the Issues panel")

        // A menu click straight after the key runs, with no wait in between.
        val firstStroke = strokes.first()
        focusStage()
        pressKey(firstStroke)
        onEdt { issuesItem.doClick(0) }
        delay(500)
        assertFalse(issuesShown(), "${firstStroke.displayText()} opens Issues, and the click straight after closes it")
        assertFalse(onEdt { issuesItem.isSelected }, "View ▸ Issues is not ticked once the click closed the panel")

        // The F3 command is named for what it does, apart from View ▸ Review Mode, and is not a toggle.
        val switchItem = onEdt { checkNotNull(item(bar, "View", StudioActions.SwitchReviewEdit.title)) }
        assertFalse(switchItem is JCheckBoxMenuItem, "Switch Between Review and Edit has no tick")
        assertEquals(
            keymap.strokeFor(StudioActions.SwitchReviewEdit)?.toAwtKeyStroke(),
            onEdt { switchItem.accelerator },
            "Switch Between Review and Edit shows the registry key",
        )
        assertTrue(all.none { it.second.text == "Toggle Review Mode" }, "The old name is gone")

        // View ▸ Pause Ambient Loops flips once per click.
        val loops = onEdt { checkNotNull(item(bar, "View", StudioActions.PauseAmbientLoops.title)) }
        val before = onEdt { loops.isSelected }
        onEdt { loops.doClick(0) }
        assertTrue(waitUntil { onEdt { loops.isSelected } != before }, "Pause Ambient Loops flips")
        onEdt { loops.doClick(0) }
        assertTrue(waitUntil { onEdt { loops.isSelected } == before }, "Pause Ambient Loops flips back")
    }

    private fun log(text: String) = println("SMOKE $text")

    private fun storyWindow(): Window = Window.getWindows()
        .filter { it.isShowing && it is Frame && it.title.endsWith(" - Story") }
        .maxBy { it.width * it.height }

    private suspend fun <T> onEdt(block: () -> T): T = runOnEdt(block)

    /** Every leaf item of [bar], with the path of menus that leads to it. */
    private fun leaves(bar: JMenuBar): List<Pair<String, JMenuItem>> {
        fun walk(menu: JMenu, path: String): List<Pair<String, JMenuItem>> =
            (0 until menu.itemCount).mapNotNull { menu.getItem(it) }.flatMap { child ->
                if (child is JMenu) walk(child, "$path ▸ ${child.text}") else listOf("$path ▸ ${child.text}" to child)
            }
        return (0 until bar.menuCount).mapNotNull { bar.getMenu(it) }.flatMap { walk(it, it.text) }
    }

    private fun menu(bar: JMenuBar, vararg path: String): JMenu? {
        var current: JMenu = (0 until bar.menuCount).mapNotNull { bar.getMenu(it) }.firstOrNull { it.text == path.first() } ?: return null
        for (title in path.drop(1)) {
            current = (0 until current.itemCount).mapNotNull { current.getItem(it) as? JMenu }.firstOrNull { it.text == title } ?: return null
        }
        return current
    }

    private fun item(bar: JMenuBar, vararg path: String): JMenuItem? {
        val parent = menu(bar, *path.dropLast(1).toTypedArray()) ?: return null
        return (0 until parent.itemCount).mapNotNull { parent.getItem(it) }.firstOrNull { it.text == path.last() }
    }

    /** Opens the menus of [path] in the menu bar, saves the bar and the open menus as one image, and closes them. */
    private suspend fun menuShot(bar: JMenuBar, name: String, vararg path: String) {
        onEdt {
            val chain = mutableListOf<MenuElement>(bar)
            for (index in path.indices) {
                val menu = checkNotNull(menu(bar, *path.copyOfRange(0, index + 1))) { "No menu ${path.joinToString(" ▸ ")}" }
                chain += menu
                chain += menu.popupMenu
            }
            MenuSelectionManager.defaultManager().selectedPath = chain.toTypedArray()
            chain.filterIsInstance<JMenu>().forEach { it.isPopupMenuVisible = true }
        }
        delay(400)
        val image = onEdt {
            val popups = MenuSelectionManager.defaultManager().selectedPath.filterIsInstance<JPopupMenu>().filter { it.isShowing }
            val parts: List<JComponent> = listOf<JComponent>(bar) + popups
            val rects = parts.map { Rectangle(it.locationOnScreen, it.size) }
            val area = rects.reduce(Rectangle::union)
            val scale = 2
            BufferedImage(area.width * scale, area.height * scale, BufferedImage.TYPE_INT_ARGB).also { out ->
                val g = out.createGraphics()
                g.scale(scale.toDouble(), scale.toDouble())
                parts.zip(rects).forEach { (part, rect) ->
                    val pg = g.create(rect.x - area.x, rect.y - area.y, rect.width, rect.height) as Graphics2D
                    part.printAll(pg)
                    pg.dispose()
                }
                g.dispose()
            }
        }
        onEdt { MenuSelectionManager.defaultManager().clearSelectedPath() }
        delay(200)
        shots.mkdirs()
        ImageIO.write(image, "png", File(shots, "menu-$name.png"))
    }

    private suspend fun shot(name: String) {
        val window = storyWindow() as? androidx.compose.ui.awt.ComposeWindow ?: return
        shots.mkdirs()
        ImageIO.write(screenshot(window), "png", File(shots, "window-$name.png"))
    }

    private fun issuesShown(): Boolean {
        automator.refreshWindows()
        return runCatching { automator.findByTestTag("ciacola-issues-dock") }.getOrDefault(emptyList()).isNotEmpty()
    }

    private fun node(tag: String): AutomatorNode? = runCatching { automator.findOneByTestTag(tag) }.getOrNull()

    private suspend fun waitForTag(tag: String, timeoutMs: Long): AutomatorNode? = waitFor(timeoutMs) {
        automator.refreshWindows()
        node(tag)
    }

    private suspend fun <T : Any> waitFor(timeoutMs: Long, probe: suspend () -> T?): T? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            probe()?.let { return it }
            delay(100)
        }
        return null
    }

    private suspend fun waitUntil(timeoutMs: Long = 5_000, condition: suspend () -> Boolean): Boolean =
        waitFor(timeoutMs) { true.takeIf { condition() } } == true

    /** Gives the stage the keyboard without selecting an element. */
    private suspend fun focusStage() {
        val stage = checkNotNull(waitForTag("ciacola-review-stage", timeoutMs = 5_000))
        automator.focusWindow(stage)
        automator.click(stage)
        delay(200)
        automator.pressKey(KeyEvent.VK_ESCAPE, 0)
        delay(300)
    }

    private suspend fun pressKey(stroke: JewelKeyStroke) = automator.pressKey(stroke.key.nativeKeyCode, stroke.awtModifiers())
}

private fun JewelKeyStroke.awtModifiers(): Int {
    var modifiers = 0
    if (ctrl) modifiers = modifiers or InputEvent.CTRL_DOWN_MASK
    if (meta) modifiers = modifiers or InputEvent.META_DOWN_MASK
    if (alt) modifiers = modifiers or InputEvent.ALT_DOWN_MASK
    if (shift) modifiers = modifiers or InputEvent.SHIFT_DOWN_MASK
    return modifiers
}

private fun JewelKeyStroke.toAwtKeyStroke(): KeyStroke = KeyStroke.getKeyStroke(key.nativeKeyCode, awtModifiers())

package dev.sebastiano.ciacola.qa

import androidx.compose.ui.input.key.nativeKeyCode
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.core.RobotDriver
import java.awt.Component
import java.awt.Container
import java.awt.Dialog
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.skiko.toBufferedImage

/**
 * The scenario of [StudioPolishSpectreTest]. It runs in its own JVM, starts the real application on a
 * throwaway deck with a missing image and an undeclared theme font, and drives it with synthetic input
 * only. It checks four Studio details in a real window:
 *
 * - the missing-image placeholder shows its label and file name inside the image frame;
 * - Insert ▸ Text starts in-place editing, so typing replaces the placeholder text;
 * - the Keyboard Shortcuts dialog opens over the Story window and stays on the screen, also at the
 *   window's minimum size;
 * - in that dialog, Tab reaches the shortcut list, and the arrow keys scroll it.
 *
 * Argument: the folder for screenshots and crops. The scenario saves every capture before it reports
 * the checks that failed, so a run on an older build still records the state before a fix. The JVM
 * exits with 0 when every check passes.
 */
object StudioPolishScenario {

    @JvmStatic
    fun main(args: Array<String>) {
        val failure = runCatching {
            runBlocking { withTimeout(200.seconds) { StudioPolishRun(File(args[0])).run() } }
        }.exceptionOrNull()
        if (failure == null) {
            println(PASSED)
            exitProcess(0)
        }
        failure.printStackTrace(System.out)
        exitProcess(1)
    }

    const val PASSED: String = "studio-polish-scenario: passed"
    const val DECK_ID: String = "polish-missing"
    const val MISSING_IMAGE: String = "does-not-exist.png"
    const val IMAGE_NODE: String = "polish-missing-image"
}

private class StudioPolishRun(private val shots: File) {

    private val automator = ComposeAutomator.inProcess(robotDriver = RobotDriver.synthetic())
    private val failures = mutableListOf<String>()

    suspend fun run() {
        thread(name = "ciacola-main", isDaemon = true) { dev.sebastiano.ciacola.main(emptyArray()) }
        checkNotNull(waitForTag("ciacola-app-bar-mode", timeoutMs = 60_000)) { "Studio did not open" }
        SwingUtilities.invokeAndWait {
            Window.getWindows().forEach { it.isAutoRequestFocus = false }
            storyWindow().setBounds(0, 30, 1500, 1000)
        }
        delay(1500)
        waitForTag("ciacola-warmup-pause", timeoutMs = 3_000)?.let { automator.click(it) }
        delay(500)

        missingImagePlaceholder()
        insertTextStartsEditing()
        shortcutsDialog()

        check(failures.isEmpty()) { "Failed checks:\n" + failures.joinToString("\n") }
    }

    /** Item 5: the label and the file name of the placeholder fit inside the image frame. */
    private suspend fun missingImagePlaceholder() {
        val frame = checkNotNull(waitForTag("doc-node-${StudioPolishScenario.IMAGE_NODE}", timeoutMs = 10_000)) {
            "The missing image node is not on the stage"
        }
        val frameBounds = frame.boundsInAwtWindow
        saveCrop("05-missing-image-placeholder", storyWindow(), frameBounds.grownBy(24))
        val texts = allTexts(frame)
        log("placeholder texts: $texts, frame $frameBounds")
        val name = findText(frame) { it == StudioPolishScenario.MISSING_IMAGE }
        expect(name != null, "the placeholder shows the file name on its own line: $texts")
        if (name != null) {
            val nameBounds = name.boundsInAwtWindow
            expect(frameBounds.contains(nameBounds), "the file name ($nameBounds) is inside the frame ($frameBounds)")
        }
    }

    /** Item 10: Insert ▸ Text starts in-place editing with the placeholder selected. */
    private suspend fun insertTextStartsEditing() {
        val insert = checkNotNull(waitForTag("ciacola-app-bar-insert", timeoutMs = 5_000)) { "No Insert button" }
        automator.focusWindow(insert)
        automator.click(insert)
        // The menu is a native popup that the automator does not read: pick its first item, Text, with the keys.
        val menu = checkNotNull(waitForPopup(timeoutMs = 3_000)) { "The Insert menu did not open" }
        delay(300)
        clickFirstMenuItem(menu)
        delay(800)
        val editor = waitForTag("ciacola-doc-inline-text-field", timeoutMs = 3_000)
        log("after Insert ▸ Text: New text shown=${findTextAnywhere { it == "New text" } != null}, editor=${editor != null} focused=${editor?.isFocused}")
        expect(editor != null, "Insert ▸ Text opens the in-place text editor")
        typeOnStory("Hello")
        delay(600)
        saveCrop("10-insert-text-typed", storyWindow(), editor?.boundsInAwtWindow?.grownBy(160) ?: storyWindow().stageArea())
        pressKeyOnStory(KeyEvent.VK_ESCAPE)
        delay(600)
        val hello = findTextAnywhere { it == "Hello" }
        log("after typing and Esc: Hello shown=${hello != null}, editor open=${node("ciacola-doc-inline-text-field") != null}")
        expect(hello != null, "typing right after Insert ▸ Text replaces the placeholder")
        expect(node("ciacola-doc-inline-text-field") == null, "Esc leaves in-place editing")
        // Back to a stage with nothing selected, for the next steps.
        pressKeyOnStory(KeyEvent.VK_ESCAPE)
        delay(300)
    }

    /** Items 7 and 9: the dialog opens over its owner and stays on screen; Tab reaches the list. */
    private suspend fun shortcutsDialog() {
        SwingUtilities.invokeAndWait { storyWindow().setBounds(200, 200, 640, 420) }
        delay(1_200)
        focusStage()
        pressOnStory(StudioActions.KeyboardShortcuts)
        val dialog = checkNotNull(waitForDialog("Keyboard Shortcuts", timeoutMs = 5_000)) { "The shortcuts dialog did not open" }
        delay(800)
        val story = storyWindow()
        val owner = story.bounds
        val bounds = dialog.bounds
        val screen = usableScreenBounds(story)
        log("story $owner, dialog $bounds, screen $screen")
        saveComposite("07-shortcuts-dialog-640x420", listOf(story, dialog))
        expect(screen.contains(bounds), "the dialog ($bounds) stays on the screen ($screen)")
        expect(owner.contains(bounds), "the dialog ($bounds) fits inside its 640×420 owner ($owner)")
        expect(
            abs(bounds.centerX - owner.centerX) <= 2 && abs(bounds.centerY - owner.centerY) <= 2,
            "the dialog ($bounds) is centred on its owner ($owner)",
        )

        // Item 9: Tab from the search field reaches the list of shortcuts.
        val walk = mutableListOf<String>()
        var listFocused = false
        repeat(3) {
            if (listFocused) return@repeat
            pressKeyOn(dialog, KeyEvent.VK_TAB)
            delay(300)
            automator.refreshWindows()
            val list = node("ciacola-shortcuts-list")
            walk += focusedDescription()
            listFocused = list?.isFocused == true
        }
        log("shortcuts tab walk: $walk")
        expect(listFocused, "Tab from the search field reaches the shortcut list: $walk")
        val firstBefore = firstVisibleRow()
        repeat(30) {
            pressKeyOn(dialog, KeyEvent.VK_DOWN)
            delay(40)
        }
        delay(500)
        val firstAfter = firstVisibleRow()
        log("first visible row before $firstBefore, after 30 × Down $firstAfter")
        saveComposite("09-shortcuts-list-after-arrows", listOf(story, dialog))
        expect(firstBefore != firstAfter, "the arrow keys scroll the list ($firstBefore → $firstAfter)")
        pressKeyOn(dialog, KeyEvent.VK_ESCAPE)
        delay(600)
    }

    private fun expect(ok: Boolean, what: String) {
        log("${if (ok) "ok" else "FAILED"}: $what")
        if (!ok) failures += what
    }

    private fun log(text: String) = println("POLISH $text")

    private fun storyWindow(): Window = Window.getWindows()
        .filter { it.isShowing && it is Frame && it.title.endsWith(" - Story") }
        .maxBy { it.width * it.height }

    private suspend fun waitForDialog(title: String, timeoutMs: Long): Window? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            Window.getWindows().firstOrNull { it.isShowing && it is Dialog && it.title == title }?.let { return it }
            delay(100)
        }
        return null
    }

    /** A showing popup: a dialog without a title, other than the app's own dialogs. */
    private suspend fun waitForPopup(timeoutMs: Long): Window? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            Window.getWindows().firstOrNull { it.isShowing && it is Dialog && it.title.isNullOrEmpty() }?.let { return it }
            delay(100)
        }
        return null
    }

    private fun usableScreenBounds(window: Window): Rectangle {
        val config = window.graphicsConfiguration
            ?: GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
        val insets = Toolkit.getDefaultToolkit().getScreenInsets(config)
        val screen = config.bounds
        return Rectangle(
            screen.x + insets.left,
            screen.y + insets.top,
            screen.width - insets.left - insets.right,
            screen.height - insets.top - insets.bottom,
        )
    }

    private fun Window.stageArea(): Rectangle = Rectangle(0, 0, width, height)

    private fun Rectangle.grownBy(px: Int): Rectangle = Rectangle(x - px, y - px, width + 2 * px, height + 2 * px)

    private fun node(tag: String): AutomatorNode? = runCatching { automator.findOneByTestTag(tag) }.getOrNull()

    private suspend fun waitForTag(tag: String, timeoutMs: Long): AutomatorNode? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            automator.refreshWindows()
            node(tag)?.let { return it }
            delay(100)
        }
        return null
    }

    private fun allTexts(n: AutomatorNode): List<String> = n.texts + n.children.flatMap(::allTexts)

    private fun findText(n: AutomatorNode, accept: (String) -> Boolean): AutomatorNode? {
        if (n.texts.any(accept)) return n
        return n.children.firstNotNullOfOrNull { findText(it, accept) }
    }

    private fun findTextAnywhere(accept: (String) -> Boolean): AutomatorNode? {
        automator.refreshWindows()
        return runCatching { automator.findByTestTag("ciacola-review-stage") }.getOrDefault(emptyList())
            .firstNotNullOfOrNull { findText(it, accept) }
    }

    private fun focusedDescription(): String {
        val roots = runCatching { automator.findByTestTag("ciacola-shortcuts-search") + automator.findByTestTag("ciacola-shortcuts-list") }
            .getOrDefault(emptyList())
        val focused = roots.firstOrNull { it.isFocused }
        return focused?.testTag ?: "(other)"
    }

    private fun firstVisibleRow(): String? {
        automator.refreshWindows()
        val list = node("ciacola-shortcuts-list") ?: return null
        val listBounds = list.boundsInAwtWindow
        return runCatching { automator.findByTestTag("ciacola-shortcuts-row") }.getOrDefault(emptyList())
            .filter { it.boundsInAwtWindow.y >= listBounds.y }
            .minByOrNull { it.boundsInAwtWindow.y }
            ?.let { allTexts(it).joinToString(" ") }
    }

    /** Gives the stage the keyboard without selecting an element. */
    private suspend fun focusStage() {
        val stage = checkNotNull(waitForTag("ciacola-review-stage", timeoutMs = 5_000))
        automator.focusWindow(stage)
        automator.click(stage)
        delay(200)
        pressKeyOnStory(KeyEvent.VK_ESCAPE)
        delay(200)
    }

    private fun pressOnStory(action: JewelAction) {
        val stroke = checkNotNull(StudioKeymap.Default.strokeFor(action)) { "${action.id} has no key binding" }
        var modifiers = 0
        if (stroke.ctrl) modifiers = modifiers or InputEvent.CTRL_DOWN_MASK
        if (stroke.meta) modifiers = modifiers or InputEvent.META_DOWN_MASK
        if (stroke.alt) modifiers = modifiers or InputEvent.ALT_DOWN_MASK
        if (stroke.shift) modifiers = modifiers or InputEvent.SHIFT_DOWN_MASK
        pressKeyOn(storyWindow(), stroke.key.nativeKeyCode, modifiers)
    }

    /** Clicks the first item of a native popup menu with synthetic mouse events on its canvas. */
    private fun clickFirstMenuItem(menu: Window) {
        SwingUtilities.invokeAndWait {
            val canvas = checkNotNull(keyListener(menu)) { "The popup has no input recipient" }
            val itemHeight = (canvas.height - 16) / 4
            val x = canvas.width / 2
            val y = 8 + itemHeight / 2
            val now = System.currentTimeMillis()
            for (id in listOf(MouseEvent.MOUSE_MOVED, MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
                val modifiers = if (id == MouseEvent.MOUSE_PRESSED) InputEvent.BUTTON1_DOWN_MASK else 0
                val button = if (id == MouseEvent.MOUSE_MOVED) MouseEvent.NOBUTTON else MouseEvent.BUTTON1
                canvas.dispatchEvent(MouseEvent(canvas, id, now, modifiers, x, y, 1, false, button))
            }
        }
    }

    private fun pressKeyOnStory(code: Int, modifiers: Int = 0) = pressKeyOn(storyWindow(), code, modifiers)

    /**
     * Sends a key straight to [window]'s Compose canvas, as macOS sends keys to the key window. The test
     * app never becomes the active app, so the OS would not route them there by itself.
     */
    private fun pressKeyOn(window: Window, code: Int, modifiers: Int = 0) {
        SwingUtilities.invokeAndWait {
            val canvas = checkNotNull(keyListener(window)) { "${window.name} has no key recipient" }
            val focus = KeyboardFocusManager.getCurrentKeyboardFocusManager()
            for (type in listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
                focus.redispatchEvent(canvas, KeyEvent(canvas, type, System.currentTimeMillis(), modifiers, code, KeyEvent.CHAR_UNDEFINED))
            }
        }
    }

    private fun typeOnStory(text: String) {
        SwingUtilities.invokeAndWait {
            val canvas = checkNotNull(keyListener(storyWindow())) { "The Story window has no key recipient" }
            val focus = KeyboardFocusManager.getCurrentKeyboardFocusManager()
            for (char in text) {
                val code = KeyEvent.getExtendedKeyCodeForChar(char.code)
                val modifiers = if (char.isUpperCase()) InputEvent.SHIFT_DOWN_MASK else 0
                val now = System.currentTimeMillis()
                focus.redispatchEvent(canvas, KeyEvent(canvas, KeyEvent.KEY_PRESSED, now, modifiers, code, char))
                focus.redispatchEvent(canvas, KeyEvent(canvas, KeyEvent.KEY_TYPED, now, modifiers, KeyEvent.VK_UNDEFINED, char))
                focus.redispatchEvent(canvas, KeyEvent(canvas, KeyEvent.KEY_RELEASED, now, modifiers, code, char))
            }
        }
    }

    private fun keyListener(component: Component): Component? {
        if (component.isShowing && component.isEnabled && component.keyListeners.isNotEmpty()) return component
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull(::keyListener)
    }

    private suspend fun capture(window: Window): BufferedImage? = runOnEdt {
        findSkiaLayer(window)?.screenshot()?.let { bitmap ->
            try {
                val raw = bitmap.toBufferedImage()
                BufferedImage(raw.width, raw.height, BufferedImage.TYPE_INT_ARGB).also { argb ->
                    argb.createGraphics().apply { drawImage(raw, 0, 0, null) }.dispose()
                }
            } finally {
                bitmap.close()
            }
        }
    }

    /** Saves the part [area] (window points) of [window]'s surface. */
    private suspend fun saveCrop(name: String, window: Window, area: Rectangle) {
        val image = capture(window) ?: return
        val scale = image.width.toDouble() / window.width
        val x = (area.x * scale).toInt().coerceIn(0, image.width - 1)
        val y = (area.y * scale).toInt().coerceIn(0, image.height - 1)
        val w = (area.width * scale).toInt().coerceAtMost(image.width - x).coerceAtLeast(1)
        val h = (area.height * scale).toInt().coerceAtMost(image.height - y).coerceAtLeast(1)
        write(name, image.getSubimage(x, y, w, h))
    }

    /** Pastes the surfaces of [windows] at their screen places, on a grey ground that shows the gaps. */
    private suspend fun saveComposite(name: String, windows: List<Window>) {
        val union = windows.map { it.bounds }.reduce { a, b -> a.union(b) }
        val first = capture(windows.first()) ?: return
        val scale = first.width.toDouble() / windows.first().width
        val out = BufferedImage((union.width * scale).toInt(), (union.height * scale).toInt(), BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.color = java.awt.Color(0x80, 0x80, 0x80)
        g.fillRect(0, 0, out.width, out.height)
        for (window in windows) {
            val image = capture(window) ?: continue
            val b = window.bounds
            g.drawImage(image, ((b.x - union.x) * scale).toInt(), ((b.y - union.y) * scale).toInt(), null)
            g.color = java.awt.Color.MAGENTA
            g.drawRect(((b.x - union.x) * scale).toInt(), ((b.y - union.y) * scale).toInt(), (b.width * scale).toInt() - 1, (b.height * scale).toInt() - 1)
        }
        g.dispose()
        write(name, out)
    }

    private fun write(name: String, image: BufferedImage) {
        shots.mkdirs()
        ImageIO.write(image, "png", File(shots, "$name.png"))
    }
}

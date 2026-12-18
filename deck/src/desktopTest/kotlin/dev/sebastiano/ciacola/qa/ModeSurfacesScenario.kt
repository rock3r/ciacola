package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.input.key.nativeKeyCode
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.core.RobotDriver
import java.awt.Component
import java.awt.Container
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/**
 * The scenario of [ModeSurfacesSpectreTest]. It runs in its own JVM, starts the real application
 * (`main`) and drives it with synthetic input only.
 *
 * It opens Review mode, switches to Present and back to Review, then to Edit, and checks which
 * windows show at each step: Present shows no Review panel, Review shows it again, and Edit closes
 * it. Then it shrinks the Story window to its 640 × 420 minimum and checks that the paused warm-up
 * notice is small and stays on the stage, with no empty preview, and that its close button closes it.
 *
 * Arguments: the folder for evidence images. Every image shows all the app's titled windows in their
 * places on screen. The JVM exits with 0 when every check passes, and with 1 otherwise.
 */
object ModeSurfacesScenario {

    @JvmStatic
    fun main(args: Array<String>) {
        val failure = runCatching {
            runBlocking { withTimeout(200.seconds) { ModeSurfacesRun(File(args[0])).run() } }
        }.exceptionOrNull()
        if (failure == null) {
            println(PASSED)
            exitProcess(0)
        }
        failure.printStackTrace(System.out)
        exitProcess(1)
    }

    const val PASSED: String = "mode-surfaces-scenario: passed"
}

private class ModeSurfacesRun(private val shots: File) {

    private val automator = ComposeAutomator.inProcess(robotDriver = RobotDriver.synthetic())
    private val failures = mutableListOf<String>()

    suspend fun run() {
        thread(name = "ciacola-main", isDaemon = true) { dev.sebastiano.ciacola.main(emptyArray()) }
        checkNotNull(waitForTag("ciacola-app-bar-mode", timeoutMs = 60_000)) { "Studio did not open" }
        SwingUtilities.invokeAndWait {
            Window.getWindows().forEach { it.isAutoRequestFocus = false }
            storyWindow().setBounds(0, 30, 1500, 1000)
        }
        delay(1_500)
        // Paused at once: the notice stays up for the small-window checks at the end.
        waitForTag("ciacola-warmup-pause", timeoutMs = 5_000)?.let { automator.click(it) }
        delay(500)
        shot("01-edit")

        pressOnStory(StudioActions.ReviewMode)
        delay(1_500)
        check("Review opens the Review panel", reviewShowing())
        shot("02-review")

        pressOnStory(StudioActions.PresentMode)
        delay(3_000)
        check("Present shows no Review panel", !reviewShowing())
        shot("03-present")

        pressOnStory(StudioActions.ReviewMode)
        delay(3_000)
        check("back in Review, the Review panel shows again", reviewShowing())
        shot("04-review-again")

        pressOnStory(StudioActions.EditMode)
        delay(1_500)
        check("Edit closes the Review panel", !reviewShowing())
        shot("05-edit")

        // Present may have gone full screen: the window is back to a known size before the next step.
        SwingUtilities.invokeAndWait { storyWindow().setBounds(0, 30, 640, 420) }
        delay(2_000)
        val notice = waitForTag("ciacola-warmup-notice", timeoutMs = 5_000)
        check("the paused warm-up notice shows at 640 × 420", notice != null)
        check("a small stage gets the small notice", node("ciacola-warmup-compact") != null)
        check("a paused notice shows no empty preview", node("ciacola-warmup-preview") == null)
        val stage = node("ciacola-review-stage")?.boundsOnScreen
        val box = notice?.boundsOnScreen
        log("640x420: stage $stage, notice $box")
        if (stage != null && box != null) {
            check("the notice stays on the stage, above the timeline", box.y + box.height <= stage.y + stage.height + 1)
            check("the notice covers less than a third of the stage", box.width * box.height * 3 < stage.width * stage.height)
        }
        shot("06-warmup-640x420")

        node("ciacola-warmup-close")?.let { automator.click(it) } ?: check("the notice has a close button", false)
        delay(1_000)
        check("the close button closes the notice", waitForTag("ciacola-warmup-notice", timeoutMs = 500) == null)
        shot("07-warmup-closed-640x420")
        SwingUtilities.invokeAndWait { storyWindow().setBounds(0, 30, 1500, 1000) }

        assertTrue(failures.isEmpty(), "failed checks: $failures")
    }

    private fun check(name: String, passed: Boolean) {
        log("${if (passed) "pass" else "FAIL"}: $name (windows ${windowTitles()})")
        if (!passed) failures += name
    }

    private fun log(text: String) = println("MODES $text")

    private fun reviewShowing(): Boolean = windowTitles().any { it.endsWith(" - Review") }

    private fun storyWindow(): Window = Window.getWindows()
        .filter { it.isShowing && it is Frame && it.title.endsWith(" - Story") }
        .maxBy { it.width * it.height }

    private fun titledWindows(): List<Window> = Window.getWindows().filter { window ->
        window.isShowing && ((window as? Frame)?.title ?: (window as? java.awt.Dialog)?.title).orEmpty().isNotBlank()
    }

    private fun windowTitles(): List<String> =
        titledWindows().mapNotNull { (it as? Frame)?.title ?: (it as? java.awt.Dialog)?.title }.sorted()

    /** Draws every titled app window in its place on screen, at its size in points, into one image. */
    private suspend fun shot(name: String) {
        val windows = titledWindows().filterIsInstance<ComposeWindow>()
        if (windows.isEmpty()) return
        val area = windows.map { it.bounds }.reduce(Rectangle::union)
        val scale = 1.0
        val image = BufferedImage((area.width * scale).toInt(), (area.height * scale).toInt(), BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        // The Story window first, so a side window is drawn over it as on screen.
        for (window in windows.sortedBy { if (it.title.endsWith(" - Story")) 0 else 1 }) {
            val captured = runCatching { screenshot(window) }.getOrNull() ?: continue
            val b = window.bounds
            g.drawImage(
                captured,
                ((b.x - area.x) * scale).toInt(),
                ((b.y - area.y) * scale).toInt(),
                (b.width * scale).toInt(),
                (b.height * scale).toInt(),
                null,
            )
        }
        g.dispose()
        shots.mkdirs()
        ImageIO.write(image, "png", File(shots, "mode-surfaces-$name.png"))
    }

    private fun node(tag: String): AutomatorNode? {
        automator.refreshWindows()
        return runCatching { automator.findOneByTestTag(tag) }.getOrNull()
    }

    private suspend fun waitForTag(tag: String, timeoutMs: Long): AutomatorNode? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            node(tag)?.let { return it }
            delay(100)
        }
        return null
    }

    /** Sends the app's own binding for [action] straight to the Story window's Compose canvas. */
    private fun pressOnStory(action: JewelAction) {
        val stroke = checkNotNull(StudioKeymap.Default.strokeFor(action)) { "${action.id} has no key binding" }
        var modifiers = 0
        if (stroke.ctrl) modifiers = modifiers or InputEvent.CTRL_DOWN_MASK
        if (stroke.meta) modifiers = modifiers or InputEvent.META_DOWN_MASK
        if (stroke.alt) modifiers = modifiers or InputEvent.ALT_DOWN_MASK
        if (stroke.shift) modifiers = modifiers or InputEvent.SHIFT_DOWN_MASK
        val code = stroke.key.nativeKeyCode
        SwingUtilities.invokeAndWait {
            val canvas = checkNotNull(keyListener(storyWindow())) { "The Story window has no key recipient" }
            val focus = KeyboardFocusManager.getCurrentKeyboardFocusManager()
            for (type in listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
                focus.redispatchEvent(canvas, KeyEvent(canvas, type, System.currentTimeMillis(), modifiers, code, KeyEvent.CHAR_UNDEFINED))
            }
        }
    }

    private fun keyListener(component: Component): Component? {
        if (component.isShowing && component.isEnabled && component.keyListeners.isNotEmpty()) return component
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull(::keyListener)
    }
}

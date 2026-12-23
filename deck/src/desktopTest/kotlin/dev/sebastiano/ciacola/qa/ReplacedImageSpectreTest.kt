package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.input.key.nativeKeyCode
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/**
 * An image file that changes on disk shows in the open deck, but not while the audience sees the
 * stage: there, the old image stays until Studio is back in Edit.
 *
 * The test runs [ReplacedImageScenario] in a separate JVM, so the real application decides when
 * images may reload. It uses synthetic keys only.
 */
class ReplacedImageSpectreTest {

    @Test
    fun aReplacedImageShowsInEditAndWaitsWhilePresenting(): Unit = runSpectreTest(timeout = 150.seconds) {
        val root = Files.createTempDirectory("replaced-image").toFile()
        File(root, "settings.gradle.kts").writeText("// Marks the workspace root.\n")
        val decks = File(root, "decks").apply { mkdirs() }
        val slide = SlideSpec(id = "s", title = "S", background = Fill.Image(ImageFillSpec(ReplacedImageScenario.IMAGE)))
        File(decks, "$DECK.deck.json").writeText(CanonicalJson.print(DeckDocument(id = DECK, title = "Replaced image", slides = listOf(slide))))
        val assets = File(decks, "$DECK.assets").apply { mkdirs() }
        ReplacedImageScenario.paint(assets, Color.RED)
        val output = File(root, "scenario-output.txt")
        val process = ProcessBuilder(command(root, decks, assets))
            .directory(root)
            .redirectErrorStream(true)
            .redirectOutput(output)
            .start()
        try {
            val finished = process.waitFor(120, TimeUnit.SECONDS)
            val log = output.readText()
            if (!finished || process.exitValue() != 0) fail("The scenario did not finish well.\n${log.takeLast(8_000)}")
            val seen = log.lines().filter { it.startsWith(ReplacedImageScenario.LINE_PREFIX) }
                .map { it.removePrefix(ReplacedImageScenario.LINE_PREFIX) }
            assertEquals(
                listOf(
                    "edit: red",
                    "edit, file now green: green",
                    "present: green",
                    "present, file now blue: green",
                    "edit again: blue",
                ),
                seen,
            )
        } finally {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
            process.waitFor(10, TimeUnit.SECONDS)
            root.deleteRecursively()
        }
    }

    private fun command(root: File, decks: File, assets: File): List<String> {
        val classpath = System.getProperty("ciacola.spectre.childClasspath")?.takeIf { it.isNotBlank() }
            ?: fail("ciacola.spectre.childClasspath is not set: run this test with ./gradlew :deck:spectreTest")
        val java = ProcessHandle.current().info().command().orElseGet { File(System.getProperty("java.home"), "bin/java").path }
        return listOf(
            java,
            "-Xmx3g",
            "-Djava.awt.headless=false",
            // No Dock icon and no activation: the app never takes the screen or the keyboard.
            "-Dapple.awt.UIElement=true",
            "-Dciacola.cli.server=false",
            "-Dciacola.debug.warmUp=off",
            "-Duser.dir=${root.path}",
            "-Dciacola.home.dir=${File(root, "home").path}",
            "-Dciacola.decks.dir=${decks.path}",
            "-Dciacola.deck=$DECK",
            "-cp",
            classpath,
            ReplacedImageScenario::class.java.name,
            assets.path,
        )
    }

    private companion object {
        const val DECK = "replaced-image"
    }
}

/** The scenario of [ReplacedImageSpectreTest]. Its argument is the deck's assets folder. */
object ReplacedImageScenario {
    const val IMAGE: String = "back.png"
    const val LINE_PREFIX: String = "REPLACED_IMAGE "

    @JvmStatic
    fun main(args: Array<String>) {
        val failure = runCatching { runBlocking { withTimeout(100.seconds) { run(File(args[0])) } } }.exceptionOrNull()
        failure?.printStackTrace(System.out)
        exitProcess(if (failure == null) 0 else 1)
    }

    fun paint(assets: File, color: Color) {
        val image = BufferedImage(1920, 1080, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().apply {
            this.color = color
            fillRect(0, 0, image.width, image.height)
            dispose()
        }
        ImageIO.write(image, "png", File(assets, IMAGE))
    }

    private suspend fun run(assets: File) {
        thread(name = "ciacola-main", isDaemon = true) { dev.sebastiano.ciacola.main(emptyArray()) }
        while (storyWindow() == null) delay(200)
        SwingUtilities.invokeAndWait { Window.getWindows().forEach { it.isAutoRequestFocus = false } }
        report("edit", awaited = "red")
        paint(assets, Color.GREEN)
        report("edit, file now green", awaited = "green")
        press(StudioActions.PresentMode)
        delay(2_000)
        report("present", awaited = "green")
        paint(assets, Color.BLUE)
        // Longer than the two checks that a reload takes in Edit.
        delay(5_000)
        report("present, file now blue", awaited = "green")
        press(StudioActions.EditMode)
        report("edit again", awaited = "blue")
    }

    /** Prints the colour of the slide, after waiting up to ten seconds for [awaited]. */
    private suspend fun report(state: String, awaited: String) {
        val end = System.currentTimeMillis() + 10_000
        var seen = slideColor()
        while (seen != awaited && System.currentTimeMillis() < end) {
            delay(250)
            seen = slideColor()
        }
        println("$LINE_PREFIX$state: $seen")
    }

    /** The primary colour that covers at least a fifth of the Story window. */
    private suspend fun slideColor(): String {
        val image = runCatching { screenshot(checkNotNull(storyWindow())) }.getOrElse { return "no picture" }
        val counts = HashMap<String, Int>()
        var total = 0
        for (y in 0 until image.height step 8) for (x in 0 until image.width step 8) {
            val c = Color(image.getRGB(x, y))
            total++
            val name = when {
                c.red > 200 && c.green < 60 && c.blue < 60 -> "red"
                c.green > 200 && c.red < 60 && c.blue < 60 -> "green"
                c.blue > 200 && c.red < 60 && c.green < 60 -> "blue"
                else -> continue
            }
            counts.merge(name, 1, Int::plus)
        }
        return counts.maxByOrNull { it.value }?.takeIf { it.value > total / 5 }?.key ?: "nothing"
    }

    private fun storyWindow(): ComposeWindow? = Window.getWindows()
        .filterIsInstance<ComposeWindow>()
        .filter { it.isShowing && it.title.endsWith(" - Story") }
        .maxByOrNull { it.width * it.height }

    /** Sends the binding for [action] straight to the Story window's Compose canvas. */
    private fun press(action: JewelAction) {
        val stroke = checkNotNull(StudioKeymap.Default.strokeFor(action)) { "${action.id} has no key binding" }
        var modifiers = 0
        if (stroke.ctrl) modifiers = modifiers or InputEvent.CTRL_DOWN_MASK
        if (stroke.meta) modifiers = modifiers or InputEvent.META_DOWN_MASK
        if (stroke.alt) modifiers = modifiers or InputEvent.ALT_DOWN_MASK
        if (stroke.shift) modifiers = modifiers or InputEvent.SHIFT_DOWN_MASK
        SwingUtilities.invokeAndWait {
            val canvas = checkNotNull(storyWindow()?.let(::keyListener)) { "The Story window has no key recipient" }
            for (type in listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
                val event = KeyEvent(canvas, type, System.currentTimeMillis(), modifiers, stroke.key.nativeKeyCode, KeyEvent.CHAR_UNDEFINED)
                KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(canvas, event)
            }
        }
    }

    private fun keyListener(component: Component): Component? = when {
        component.isShowing && component.isEnabled && component.keyListeners.isNotEmpty() -> component
        component is Container -> component.components.firstNotNullOfOrNull(::keyListener)
        else -> null
    }
}

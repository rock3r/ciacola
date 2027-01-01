package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.AWTEvent
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.AWTEventListener
import java.awt.event.ComponentEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.skiko.toBufferedImage
import org.junit.Rule

/**
 * Spike repro for two native popup-menu bugs with a submenu that opens to the left: the App Bar
 * `⋯` menu's Insert submenu, in a narrow Studio window at the right edge of the screen, with Jewel
 * popups in their own native windows as in the app.
 *
 * Bug 1: the whole menu closes while the pointer only moves inside the left-opening submenu.
 * Bug 2: two rows of one menu are highlighted in the same frame.
 *
 * Each attempt opens `⋯`, hovers Insert, moves diagonally into the submenu, then moves up and down
 * inside it. The test counts whole-menu dismissals and submenu-only closes, samples row highlights
 * after every pointer step, and records an MP4 of the menu area (the Story window and the popup
 * windows composited from their own Skia layers). It never fails on the bugs: it reports counts as
 * `LEFT_SUBMENU_*` lines.
 *
 * With `-Pciacola.sckRecording=true` (`apple.awt.UIElement=false`) the test drives the pointer and
 * keys with the OS-level `java.awt.Robot`, the same input as Spectre's `RobotDriver()`, so macOS
 * moves real window focus. It takes over the screen while it runs.
 */
class LeftSubmenuDismissSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val attempts = System.getenv("LEFT_SUBMENU_ATTEMPTS")?.toIntOrNull() ?: 20

    /** Real OS input when the JVM is a regular app; synthetic AWT events otherwise. */
    private val real = System.getProperty("apple.awt.UIElement") == "false"
    private val robot by lazy { java.awt.Robot() }

    @Test
    fun hoverInsideLeftOpeningSubmenu(): Unit = runSpectreTest(timeout = 900.seconds) {
        withNativePopups {
            val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration.bounds
            val width = 560
            val studio = qa.launchStudio(
                preset = DeckThemePreset.StageDark,
                windowSize = DpSize(width.dp, 760.dp),
                windowPosition = WindowPosition((screen.x + screen.width - width - 2).dp, 80.dp),
                nativePopups = true,
                worker = System.getenv("CIACOLA_QA_WORKER") ?: "left-submenu",
            )
            with(studio) { runAttempts() }
        }
    }

    private class FocusLog {
        val events = CopyOnWriteArrayList<String>()
        @Volatile var attempt = 0
        val listener = AWTEventListener { event ->
            if (event is java.awt.event.MouseEvent && event.id == java.awt.event.MouseEvent.MOUSE_PRESSED) {
                val win = javax.swing.SwingUtilities.getWindowAncestor(event.component) ?: event.component as? Window
                val k = if (win is ComposeWindow) "story" else "popup@${win?.x},${win?.y}"
                events += "a$attempt t=${System.currentTimeMillis()} MOUSE_PRESSED in $k at ${event.xOnScreen},${event.yOnScreen}"
                return@AWTEventListener
            }
            if (event is ComponentEvent && event !is WindowEvent) {
                val c = event.component as? Window ?: return@AWTEventListener
                val n = when (event.id) {
                    ComponentEvent.COMPONENT_SHOWN -> "SHOWN"
                    ComponentEvent.COMPONENT_HIDDEN -> "HIDDEN"
                    else -> return@AWTEventListener
                }
                val k = if (c is ComposeWindow) "story" else "popup@${c.x},${c.y} ${c.width}x${c.height}"
                events += "a$attempt t=${System.currentTimeMillis()} $n $k"
                return@AWTEventListener
            }
            if (event !is WindowEvent) return@AWTEventListener
            val w = event.window
            val name = when (event.id) {
                WindowEvent.WINDOW_GAINED_FOCUS -> "GAINED_FOCUS"
                WindowEvent.WINDOW_LOST_FOCUS -> "LOST_FOCUS"
                WindowEvent.WINDOW_ACTIVATED -> "ACTIVATED"
                WindowEvent.WINDOW_DEACTIVATED -> "DEACTIVATED"
                WindowEvent.WINDOW_OPENED -> "OPENED"
                WindowEvent.WINDOW_CLOSED -> "CLOSED"
                else -> return@AWTEventListener
            }
            val kind = if (w is ComposeWindow) "story" else "popup@${w.x},${w.y} ${w.width}x${w.height}"
            val opposite = event.oppositeWindow?.let { if (it is ComposeWindow) "story" else "popup@${it.x},${it.y}" }
            events += "a$attempt t=${System.currentTimeMillis()} $name $kind opposite=$opposite focusable=${w.focusableWindowState}"
        }
    }

    private suspend fun QaStudio.runAttempts() {
        val out = evidenceDir.also { it.mkdirs() }
        automator.waitUntil(description = "the Story window has its size", timeout = 10.seconds) { window.width > 400 }
        settle()
        val jewelJar = JewelFlags::class.java.protectionDomain.codeSource?.location?.path
        println("LEFT_SUBMENU jewel=$jewelJar attempts=$attempts window=${window.bounds} realInput=$real")
        val focus = FocusLog()
        Toolkit.getDefaultToolkit().addAWTEventListener(focus.listener, AWTEvent.WINDOW_EVENT_MASK or AWTEvent.WINDOW_FOCUS_EVENT_MASK or AWTEvent.COMPONENT_EVENT_MASK or AWTEvent.MOUSE_EVENT_MASK)

        // The menu area: the right part of the Story window, where `⋯` and its menus open.
        val region = Rectangle(window.x + window.width - 600, window.y, 600, 460)
        val recorder = CompositeRecorder(region, File(out, "left-submenu.mp4"))

        var dismissals = 0
        var submenuOnlyCloses = 0
        var openedLeft = 0
        var doubleHighlightFrames = 0
        var sampledFrames = 0
        var savedDoubles = 0
        var savedDismissals = 0
        var setupFailures = 0
        var savedSetupFailures = 0
        val injectedDismissals = mutableMapOf<String, Int>()
        val injectedAttempts = mutableMapOf<String, Int>()
        try {
            coroutineScope {
                val rec = launch(Dispatchers.Default) { recorder.run(this@LeftSubmenuDismissSpectreTest) }
                for (attempt in 1..attempts) {
                    focus.attempt = attempt
                    val outcome = runCatching {
                        clickNode("ciacola-app-bar-overflow")
                        delay(300)
                        val insertBox = awaitRow("Insert", timeout = 10.seconds) { it.x >= window.x && popupWindowAt(it.x + 2, it.y + 2) != null }
                        val parentWindow = checkNotNull(popupWindowAt(insertBox.x + 2, insertBox.y + 2)) { "the ⋯ menu window" }
                        delay(250)
                        move(insertBox.x + insertBox.width / 2, insertBox.y + insertBox.height / 2)
                        val inSubmenu: (Rectangle) -> Boolean = { it.x >= window.x && popupWindowAt(it.x + 2, it.y + 2).let { w -> w != null && w !== parentWindow } }
                        val rows = SUBMENU_ROWS.map { awaitRow(it, timeout = 5.seconds, accept = inSubmenu) }
                        delay(250)
                        val subWindow = checkNotNull(popupWindowAt(rows.first().x + 2, rows.first().y + 2)) { "the Insert submenu window" }
                        val parentRows = PARENT_ROWS.mapNotNull { rowOrNull(it) { box -> parentWindow.bounds.contains(box.x + 2, box.y + 2) } }
                        val left = subWindow.x < parentWindow.x
                        if (left) openedLeft++
                        focus.events += "a$attempt t=${System.currentTimeMillis()} SUBMENU-OPEN parent=${parentWindow.bounds} sub=${subWindow.bounds} left=$left"
                        println("LEFT_SUBMENU a$attempt parent=${parentWindow.bounds} sub=${subWindow.bounds} opensLeft=$left parentRows=${parentRows.size}")

                        var dismissedAt: String? = null
                        var submenuClosedAt: String? = null
                        suspend fun step(label: String, x: Int, y: Int) {
                            if (dismissedAt != null) return
                            move(x, y)
                            delay(16)
                            val (sub, parent) = runOnEdt {
                                highlightedRows(subWindow, rows) to highlightedRows(parentWindow, parentRows)
                            }
                            val subCount = sub.first
                            val parentCount = parent.first
                            sampledFrames++
                            if (subCount >= 2 || parentCount >= 2) {
                                doubleHighlightFrames++
                                println("LEFT_SUBMENU a$attempt double-highlight at $label sub=$subCount parent=$parentCount")
                                if (savedDoubles < 12) {
                                    savedDoubles++
                                    // The exact layer images the rows were counted on.
                                    val bad = if (subCount >= 2) sub.second else parent.second
                                    bad?.let { withContext(Dispatchers.IO) { ImageIO.write(argb(it), "png", File(out, "double-highlight-a$attempt-$savedDoubles-$label.png")) } }
                                }
                            }
                            if (!parentWindow.isShowing) {
                                dismissedAt = label
                                focus.events += "a$attempt t=${System.currentTimeMillis()} DETECTED whole-menu dismissed at $label"
                            } else if (submenuClosedAt == null && !subWindow.isShowing) {
                                submenuClosedAt = label
                                focus.events += "a$attempt t=${System.currentTimeMillis()} DETECTED submenu closed at $label"
                            }
                        }

                        // Diagonal: from Insert to the Slide row, the way a hand moves toward a left submenu.
                        val from = insertBox.let { java.awt.Point(it.x + it.width / 2, it.y + it.height / 2) }
                        val to = rows.last().let { java.awt.Point(it.x + it.width / 2, it.y + it.height / 2) }
                        for (i in 1..14) step("diagonal-$i", from.x + (to.x - from.x) * i / 14, from.y + (to.y - from.y) * i / 14)
                        // If the diagonal closed the submenu (no hover delay upstream), reopen it and move in straight.
                        if (dismissedAt == null && !subWindow.isShowing) {
                            move(from.x, from.y)
                            delay(300)
                            val rx = (rows.first().x - 6)
                            for (i in 1..8) step("straight-$i", from.x + (rx - from.x) * i / 8, from.y)
                        }
                        // Vertical: up and down the submenu, twice, at the left edge of the labels and at their centre.
                        for (pass in 0 until 2) {
                            val x = if (pass == 0) rows.first().x + 4 else rows.first().x + rows.first().width / 2
                            val top = rows.first().y + rows.first().height / 2
                            val bottom = rows.last().y + rows.last().height / 2
                            for (i in 0..16) step("down-$pass-$i", x, top + (bottom - top) * i / 16)
                            for (i in 0..16) step("up-$pass-$i", x, bottom - (bottom - top) * i / 16)
                        }
                        delay(400)
                        if (dismissedAt == null && !parentWindow.isShowing) dismissedAt = "after-settle"

                        if (dismissedAt != null) {
                            dismissals++
                            println("LEFT_SUBMENU a$attempt DISMISSED at $dismissedAt")
                            if (savedDismissals < 6) {
                                savedDismissals++
                                saveComposite(region, File(out, "dismissed-a$attempt.png"))
                            }
                        } else {
                            if (submenuClosedAt != null) {
                                submenuOnlyCloses++
                                println("LEFT_SUBMENU a$attempt submenu closed at $submenuClosedAt, menu stayed open")
                            }
                            if (attempt <= 2) saveComposite(region, File(out, "open-a$attempt.png"))
                            closeMenu(parentWindow)
                        }
                        delay(300)
                    }
                    if (outcome.isFailure) {
                        setupFailures++
                        println("LEFT_SUBMENU a$attempt setup failed: ${outcome.exceptionOrNull()?.message?.take(160)} " +
                            "popups=${Window.getWindows().filter { it.isShowing && it !is ComposeWindow }.map { it.bounds }}")
                        if (savedSetupFailures < 4) {
                            savedSetupFailures++
                            saveComposite(region, File(out, "setup-failed-a$attempt.png"))
                        }
                        Window.getWindows().filter { it.isShowing && it !is ComposeWindow && it.width > 20 }.forEach { closeMenu(it) }
                    }
                }
                // Mechanism check: the synthetic driver never moves native window focus, so the
                // focus-loss path cannot fire on its own. Send the open submenu window the
                // WINDOW_LOST_FOCUS that macOS would send when the keyboard moves away from it.
                for ((index, oppositeName) in (if (real) emptyList() else listOf("parent", "parent", "parent", "story", "story", "story", "none", "none", "none")).withIndex()) {
                    focus.attempt = 100 + index
                    val result = runCatching {
                        clickNode("ciacola-app-bar-overflow")
                        delay(300)
                        val insertBox = awaitRow("Insert", timeout = 10.seconds) { it.x >= window.x && popupWindowAt(it.x + 2, it.y + 2) != null }
                        val parentWindow = checkNotNull(popupWindowAt(insertBox.x + 2, insertBox.y + 2))
                        delay(250)
                        move(insertBox.x + insertBox.width / 2, insertBox.y + insertBox.height / 2)
                        val text = awaitRow("Text", timeout = 5.seconds) { it.x >= window.x && popupWindowAt(it.x + 2, it.y + 2).let { w -> w != null && w !== parentWindow } }
                        val subWindow = checkNotNull(popupWindowAt(text.x + 2, text.y + 2))
                        delay(300)
                        val opposite = when (oppositeName) { "parent" -> parentWindow; "story" -> window; else -> null }
                        runOnEdt { subWindow.dispatchEvent(WindowEvent(subWindow, WindowEvent.WINDOW_LOST_FOCUS, opposite)) }
                        delay(500)
                        val closed = !parentWindow.isShowing
                        if (closed) injectedDismissals[oppositeName] = (injectedDismissals[oppositeName] ?: 0) + 1
                        injectedAttempts[oppositeName] = (injectedAttempts[oppositeName] ?: 0) + 1
                        println("LEFT_SUBMENU inject#$index opposite=$oppositeName subStillShowing=${subWindow.isShowing} wholeMenuClosed=$closed")
                        if (!closed) closeMenu(parentWindow)
                    }
                    if (result.isFailure) {
                        println("LEFT_SUBMENU inject#$index setup failed: ${result.exceptionOrNull()?.message?.take(160)}")
                        Window.getWindows().filter { it.isShowing && it !is ComposeWindow && it.width > 20 }.forEach { closeMenu(it) }
                    }
                    delay(300)
                }
                rec.cancel()
            }
        } finally {
            Toolkit.getDefaultToolkit().removeAWTEventListener(focus.listener)
            recorder.finish()
            File(out, "focus-events.log").writeText(focus.events.joinToString("\n"))
        }
        val summary = "attempts=$attempts opensLeft=$openedLeft dismissals=$dismissals submenuOnlyCloses=$submenuOnlyCloses " +
            "realInput=$real doubleHighlightFrames=$doubleHighlightFrames sampledFrames=$sampledFrames setupFailures=$setupFailures " +
            "injectedFocusLoss=$injectedAttempts injectedWholeMenuDismissals=$injectedDismissals"
        println("LEFT_SUBMENU_SUMMARY $summary")
        File(out, "summary.txt").writeText(summary + "\njewel=$jewelJar\n")
    }

    private suspend fun QaStudio.closeMenu(menu: Window) {
        repeat(3) {
            if (!menu.isShowing) return
            if (real) {
                robot.keyPress(KeyEvent.VK_ESCAPE)
                robot.keyRelease(KeyEvent.VK_ESCAPE)
            } else {
                automator.pressKey(KeyEvent.VK_ESCAPE)
            }
            delay(250)
        }
        if (menu.isShowing) {
            // Escape did not reach the menu: click an empty part of the Story window instead.
            realOrSyntheticClick(window.x + 60, window.y + window.height - 60)
            delay(400)
        }
        check(!menu.isShowing) { "the ⋯ menu closed between attempts" }
    }

    /** Moves the synthetic pointer; retries while the target popup window is still being placed. */
    private suspend fun QaStudio.move(x: Int, y: Int) {
        if (real) {
            robot.mouseMove(x, y)
            return
        }
        repeat(10) { attempt ->
            val result = runCatching { input.mouseMove(x, y) }
            if (result.isSuccess) return
            if (attempt == 0) {
                println("LEFT_SUBMENU move($x,$y) failed: ${generateSequence(result.exceptionOrNull()) { it.cause }.last().message} " +
                    "windows=${Window.getWindows().filter { it.isShowing }.map { it.javaClass.simpleName + it.bounds }}")
            }
            delay(50)
        }
        input.mouseMove(x, y)
    }

    private suspend fun QaStudio.clickNode(tag: String) {
        val node = automator.waitForNode(tag = tag, timeout = 10.seconds)
        if (!real) {
            automator.click(node)
            return
        }
        val c = node.centerOnScreen
        realOrSyntheticClick(c.x, c.y)
        println("LEFT_SUBMENU real click $tag at ${c.x},${c.y} pointerNow=${java.awt.MouseInfo.getPointerInfo()?.location}")
    }

    private suspend fun QaStudio.realOrSyntheticClick(x: Int, y: Int) {
        if (real) {
            robot.mouseMove(x, y)
            delay(60)
            robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
            delay(40)
            robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
        } else {
            input.mouseMove(x, y)
            input.mousePress()
            input.mouseRelease()
        }
    }

    /** Screen bounds of the menu row labelled [label] that [accept] takes, or null. */
    private fun QaStudio.rowOrNull(label: String, accept: (Rectangle) -> Boolean): Rectangle? {
        automator.refreshWindows()
        return automator.findByText(label, true).mapNotNull { it.boundsOnScreen }.firstOrNull { it.width > 0 && accept(it) }
    }

    private suspend fun QaStudio.awaitRow(label: String, timeout: kotlin.time.Duration, accept: (Rectangle) -> Boolean): Rectangle {
        var found: Rectangle? = null
        automator.waitUntil(description = "the menu row $label", timeout = timeout) { rowOrNull(label, accept).also { found = it } != null }
        return checkNotNull(found)
    }

    private fun popupWindowAt(x: Int, y: Int): Window? = Window.getWindows()
        .filter { it.isShowing && it !is ComposeWindow && it.width > 20 && it.height > 20 }
        .lastOrNull { it.bounds.contains(x, y) }

    /** Rows of [window] whose background, just left of the label, differs from the menu background. */
    private fun highlightedRows(window: Window, rows: List<Rectangle>): Pair<Int, BufferedImage?> {
        if (!window.isShowing) return 0 to null
        val image = layerImage(window) ?: return 0 to null
        val scale = image.width.toDouble() / window.width
        fun px(sx: Int, sy: Int): Int? {
            val ix = ((sx - window.x) * scale).roundToInt()
            val iy = ((sy - window.y) * scale).roundToInt()
            return if (ix in 0 until image.width && iy in 0 until image.height) image.getRGB(ix, iy) else null
        }
        val bg = px(window.x + window.width / 2, window.y + 3) ?: return 0 to image
        return rows.count { row -> px(row.x + 8, row.y + row.height / 2)?.let { distance(it, bg) > 10 } == true } to image
    }

    /** Skiko's raster as plain ARGB: the PNG writer fails on Skiko's own color model. */
    private fun argb(image: BufferedImage): BufferedImage =
        BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_ARGB).also { out ->
            val g = out.createGraphics()
            try { g.drawImage(image, 0, 0, null) } finally { g.dispose() }
        }

    private fun distance(a: Int, b: Int): Int = maxOf(
        abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF)),
        abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF)),
        abs((a and 0xFF) - (b and 0xFF)),
    )

    private suspend fun saveComposite(region: Rectangle, file: File) {
        val image = runOnEdt { composite(region) } ?: return
        withContext(Dispatchers.IO) { ImageIO.write(image, "png", file) }
        println("LEFT_SUBMENU_EVIDENCE ${file.absolutePath}")
    }

    private class CompositeRecorder(private val region: Rectangle, private val mp4: File) {
        private var proc: Process? = null
        private var size: Pair<Int, Int>? = null

        suspend fun run(owner: LeftSubmenuDismissSpectreTest) = coroutineScope {
            while (isActive) {
                val frame = runOnEdt { owner.composite(region) }
                if (frame != null) write(frame)
                delay(40)
            }
        }

        private fun write(frame: BufferedImage) {
            val (w, h) = size ?: (frame.width / 2 * 2 to frame.height / 2 * 2).also { size = it }
            val p = proc ?: ProcessBuilder(
                "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
                "-use_wallclock_as_timestamps", "1",
                "-f", "rawvideo", "-pix_fmt", "bgra", "-video_size", "${w}x$h", "-i", "pipe:0",
                "-fps_mode", "cfr", "-r", "25", "-c:v", "libx264", "-preset", "veryfast", "-crf", "20",
                "-pix_fmt", "yuv420p", "-movflags", "+faststart", mp4.absolutePath,
            ).redirectErrorStream(true).redirectOutput(File(mp4.parentFile, "ffmpeg.log")).start().also { proc = it }
            val bytes = ByteArray(w * h * 4)
            var i = 0
            for (y in 0 until h) for (x in 0 until w) {
                val argb = if (x < frame.width && y < frame.height) frame.getRGB(x, y) else 0
                bytes[i++] = (argb and 0xFF).toByte()
                bytes[i++] = (argb shr 8 and 0xFF).toByte()
                bytes[i++] = (argb shr 16 and 0xFF).toByte()
                bytes[i++] = 0xFF.toByte()
            }
            runCatching { p.outputStream.write(bytes); p.outputStream.flush() }
        }

        fun finish() {
            val p = proc ?: return
            runCatching { p.outputStream.close() }
            p.waitFor()
            println("LEFT_SUBMENU_EVIDENCE ${mp4.absolutePath}")
        }
    }

    /** The menu area, painted from the Story window's and every popup window's own Skia layer. */
    internal fun composite(region: Rectangle): BufferedImage? {
        val story = Window.getWindows().firstOrNull { it is ComposeWindow && it.isShowing && it.bounds.intersects(region) } ?: return null
        val storyImage = layerImage(story) ?: return null
        val scale = storyImage.width.toDouble() / story.width
        val out = BufferedImage((region.width * scale).roundToInt(), (region.height * scale).roundToInt(), BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            val windows = listOf(story) + Window.getWindows().filter { it.isShowing && it !is ComposeWindow && it.bounds.intersects(region) }
            for (w in windows) {
                val img = layerImage(w) ?: continue
                val dx = ((w.x - region.x) * scale).roundToInt()
                val dy = ((w.y - region.y) * scale).roundToInt()
                g.drawImage(img, dx, dy, (w.width * scale).roundToInt(), (w.height * scale).roundToInt(), null)
            }
        } finally {
            g.dispose()
        }
        return out
    }

    private fun layerImage(window: Window): BufferedImage? {
        val layer = findSkiaLayer(window) ?: return null
        val bitmap = runCatching { layer.screenshot() }.getOrNull() ?: return null
        return try {
            bitmap.toBufferedImage()
        } finally {
            bitmap.close()
        }
    }

    private companion object {
        val PARENT_ROWS = listOf("Undo", "Redo", "Deck Theme…", "Insert", "Check Deck Insights", "Insights Settings…", "Show Inspector")
        val SUBMENU_ROWS = listOf("Text", "Shape", "Image…", "Slide")
    }

    @OptIn(ExperimentalJewelApi::class)
    private inline fun withNativePopups(block: () -> Unit) {
        val previous = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        try {
            block()
        } finally {
            JewelFlags.useCustomPopupRenderer = previous
        }
    }
}

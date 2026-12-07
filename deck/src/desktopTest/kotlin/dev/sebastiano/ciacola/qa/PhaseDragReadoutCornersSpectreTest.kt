package dev.sebastiano.ciacola.qa

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.timeline.DocumentMotionStaggerInspector
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineSelection
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.CiacolaJewelWindow
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.Window
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import kotlin.concurrent.thread
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.Rule

/**
 * While a phase bar in the Animate inspector is dragged, a readout with the phase and its new
 * delay floats above the bar. It opens in its own native popup window, as in the app
 * (`JewelFlags.useCustomPopupRenderer`). That window must have rounded corners: the pixels just
 * inside each window corner, outside the rounded shape, must never be opaque black. The readout
 * must also leave the drag alone: the drag keeps going and commits one change when it ends.
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to save the readout, the lane under it and 8x zooms of the
 * readout's corners.
 */
@OptIn(ExperimentalJewelApi::class)
class PhaseDragReadoutCornersSpectreTest {

    @get:Rule
    val automatorRule = qaAutomatorRule()

    @Test
    fun dragReadoutHasNoBlackCornersInDarkTheme(): Unit = OsMouseEventFilter.isolate {
        runSpectreTest(timeout = 90.seconds) { withHost(isDark = true) { dragAndCheck(automatorRule.automator, it, name = "phase-readout-dark") } }
    }

    @Test
    fun dragReadoutHasNoBlackCornersInLightTheme(): Unit = OsMouseEventFilter.isolate {
        runSpectreTest(timeout = 90.seconds) { withHost(isDark = false) { dragAndCheck(automatorRule.automator, it, name = "phase-readout-light") } }
    }

    private class Host(val window: ComposeWindow, val store: DeckDocumentStore)

    private suspend fun dragAndCheck(automator: ComposeAutomator, host: Host, name: String) {
        val lane = checkNotNull(automator.waitForNode(tag = LANE_TAG, timeout = 10.seconds).boundsOnScreen)
        // The Enter bar spans 100..400 ms on a 0..400 ms scale. Press in its body, clear of the resize
        // handle at its right end, and drag it 40 points to the right.
        val fromX = lane.x + (lane.width * 0.5).roundToInt()
        val y = lane.y + lane.height / 2
        val input = SyntheticInput(host.window)
        input.mouseMove(fromX, y)
        delay(60)
        input.mousePress()
        delay(60)
        var readout: Rectangle? = null
        try {
            for (i in 1..16) {
                input.mouseMove(fromX + i * 40 / 16, y)
                delay(20)
            }
            // Let the readout settle: size, position and corner clipping are applied after the first frame.
            delay(600)
            automator.waitForIdle()
            println("mid-drag enter=${host.store.document.slides.first().beats[1].phases?.enter} lane=$lane")
            // Before the fix, the readout drew inside the host window: wait, but save the lane either way.
            runCatching {
                automator.waitUntil(description = "drag readout window", timeout = 3.seconds) { popupWindowBounds() != null }
                delay(400)
            }
            val window = runOnEdt { popupWindowBounds() }
            val image = window?.let { automator.screenshotAtDeviceScale(it) }
            saveLane(host, lane, window, image, "$name-lane.png")
            readout = checkNotNull(window) { "No drag readout window is showing during the drag" }
            println("drag readout window=$readout")
            checkNotNull(image)
            save(image, "$name-readout.png")
            saveCornerZooms(image, image.width.toDouble() / readout.width, name)
            assertNoBlackCorners(image, image.width.toDouble() / readout.width)
        } finally {
            input.mouseRelease()
        }
        automator.waitForIdle()
        automator.waitUntil(description = "drag readout closed", timeout = 5.seconds) { popupWindowBounds() == null }
        val enter = host.store.document.slides.first().beats[1].phases?.enter
        assertTrue((enter?.delayMs ?: 0) > 100, "The drag moved the Enter phase later: $enter")
        assertEquals(300, enter?.durationMs, "The drag kept the Enter duration")
        checkNotNull(readout)
    }

    /**
     * Saves the lane and the space above it, where the readout floats. The host window comes from its
     * own surface, so no other app shows up. A readout window, if any, is pasted on top as the screen
     * shows it, corners included.
     */
    private suspend fun saveLane(host: Host, lane: Rectangle, readout: Rectangle?, readoutImage: BufferedImage?, fileName: String) {
        if (defaultSpectreCaptureDir() == null) return
        val surface = screenshot(host.window)
        val (origin, layerWidth) = runOnEdt { checkNotNull(findSkiaLayer(host.window)).let { it.locationOnScreen to it.width } }
        val scale = surface.width.toDouble() / layerWidth
        fun px(points: Int) = (points * scale).roundToInt()
        val area = Rectangle(lane.x - 8, lane.y - 44, lane.width + 16, lane.height + 52)
        val out = BufferedImage(px(area.width), px(area.height), BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.drawImage(surface, -px(area.x - origin.x), -px(area.y - origin.y), null)
        if (readout != null && readoutImage != null) {
            g.drawImage(readoutImage, px(readout.x - area.x), px(readout.y - area.y), px(readout.width), px(readout.height), null)
        }
        g.dispose()
        save(out, fileName)
    }

    private fun assertNoBlackCorners(image: BufferedImage, scale: Double) {
        // The pixels on each corner's diagonal, within one point of the window corner, lie outside any
        // rounded shape. A rectangular, opaque popup window paints them black.
        val reach = scale.roundToInt().coerceAtLeast(1)
        val corners = mapOf<String, (Int) -> Pair<Int, Int>>(
            "top-left" to { d -> d to d },
            "top-right" to { d -> image.width - 1 - d to d },
            "bottom-left" to { d -> d to image.height - 1 - d },
            "bottom-right" to { d -> image.width - 1 - d to image.height - 1 - d },
        )
        val black = corners
            .mapValues { (_, at) -> (0 until reach).map(at).filter { (x, y) -> isOpaqueBlack(image.getRGB(x, y)) } }
            .filterValues { it.isNotEmpty() }
        assertTrue(
            black.isEmpty(),
            "Drag readout window corners are opaque black: " +
                black.map { (corner, points) -> "$corner ${points.map { (x, y) -> "%06X".format(image.getRGB(x, y) and 0xFFFFFF) }}" },
        )
    }

    private fun isOpaqueBlack(argb: Int): Boolean {
        val r = argb shr 16 and 0xFF
        val g = argb shr 8 and 0xFF
        val b = argb and 0xFF
        return maxOf(r, g, b) < 14
    }

    /** Bounds on screen of the showing popup window: any showing window that is not the host window. */
    private fun popupWindowBounds(): Rectangle? =
        Window.getWindows().firstOrNull { it.isShowing && it !is ComposeWindow && it.width > 20 && it.height > 10 }?.bounds

    private suspend fun withHost(isDark: Boolean, block: suspend (Host) -> Unit) {
        val automator = automatorRule.automator
        val previousFlag = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        val windowRef = AtomicReference<ComposeWindow?>()
        val exitRef = AtomicReference<(() -> Unit)?>()
        val store = DeckDocumentStore(document(), initialLoad = DeckLoadState.Loaded)
        thread(name = "phase-drag-readout", isDaemon = true) {
            application(exitProcessOnExit = false) {
                exitRef.set(::exitApplication)
                CiacolaJewelTheme(isDark = isDark) {
                    CiacolaJewelWindow(
                        onCloseRequest = ::exitApplication,
                        // Away from the screen's left edge, where a Dock tooltip can cover the readout, and
                        // from the top-right corner, where notification banners show.
                        state = rememberWindowState(position = WindowPosition(160.dp, 200.dp), size = DpSize(460.dp, 560.dp)),
                        title = "Phase drag readout",
                    ) {
                        windowRef.set(window)
                        Box(Modifier.fillMaxSize().background(JewelTheme.globalColors.panelBackground)) {
                            val controller = remember { DocumentTimelineController(store) }
                            DocumentMotionStaggerInspector(
                                controller = controller,
                                selection = DocumentTimelineSelection.BeatHeader("s1", 1),
                                modifier = Modifier.width(380.dp).fillMaxHeight().padding(top = 8.dp),
                            )
                        }
                    }
                }
            }
        }
        try {
            automator.waitUntil(description = "window shown", timeout = 10.seconds) { windowRef.get()?.isShowing == true }
            block(Host(checkNotNull(windowRef.get()), store))
        } finally {
            exitRef.get()?.invoke()
            JewelFlags.useCustomPopupRenderer = previousFlag
        }
    }

    private fun document() = DeckDocument(
        id = "phase-drag-readout",
        title = "Phase drag readout",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(
                    BeatSpec(),
                    BeatSpec(
                        phases = Phases(
                            exit = Timing(delayMs = 0, durationMs = 200),
                            move = Timing(delayMs = 0, durationMs = 400),
                            enter = Timing(delayMs = 100, durationMs = 300),
                        ),
                    ),
                ),
                nodes = listOf(
                    NodeSpec(
                        id = "card",
                        frame = FrameSpec(x = 120.0, y = 300.0, w = 400.0, h = 200.0),
                        text = TextPayload(value = RichTextValue.Plain("Card"), style = "body"),
                        builds = listOf(Build.Enter(beat = 1, id = "enter-card", effect = "fadeMove", durationMs = 300)),
                    ),
                ),
            ),
        ),
    )

    private fun save(image: BufferedImage, fileName: String) {
        val dir = defaultSpectreCaptureDir() ?: return
        ImageIO.write(image, "png", File(dir, fileName))
    }

    /** 8x nearest-neighbour zooms of a square at each corner of the readout window, up to 12 points and half its height. */
    private fun saveCornerZooms(image: BufferedImage, scale: Double, name: String) {
        if (defaultSpectreCaptureDir() == null) return
        val side = (12 * scale).roundToInt().coerceAtMost(minOf(image.width, image.height) / 2)
        val zoom = 8
        val origins = listOf(0 to 0, image.width - side to 0, 0 to image.height - side, image.width - side to image.height - side)
        val sheet = BufferedImage(side * zoom * 2 + zoom, side * zoom * 2 + zoom, BufferedImage.TYPE_INT_RGB)
        val g = sheet.createGraphics()
        g.color = java.awt.Color.MAGENTA
        g.fillRect(0, 0, sheet.width, sheet.height)
        origins.forEachIndexed { index, (ox, oy) ->
            val crop = image.getSubimage(ox, oy, side, side)
            val dx = (index % 2) * (side * zoom + zoom)
            val dy = (index / 2) * (side * zoom + zoom)
            g.drawImage(crop.getScaledInstance(side * zoom, side * zoom, java.awt.Image.SCALE_REPLICATE), dx, dy, null)
        }
        g.dispose()
        save(sheet, "$name-corners-8x.png")
    }

    private companion object {
        const val LANE_TAG = "ciacola-beat-phase-enter-lane"
    }
}

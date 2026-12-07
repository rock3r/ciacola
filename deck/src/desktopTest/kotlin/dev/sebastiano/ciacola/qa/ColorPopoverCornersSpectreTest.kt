package dev.sebastiano.ciacola.qa

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorUi
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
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
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.Rule

/**
 * The inspector's colour popovers open in their own native window, as in the app
 * (`JewelFlags.useCustomPopupRenderer`). That window must have rounded corners: the pixels just
 * inside each window corner, outside the rounded shape, must show what lies under the popover and
 * never opaque black.
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to save the popover and 8x zooms of its corners.
 */
@OptIn(ExperimentalJewelApi::class)
class ColorPopoverCornersSpectreTest {

    @get:Rule
    val automatorRule = qaAutomatorRule()

    @Test
    fun elementColorPopoverHasNoBlackCornersInDarkTheme(): Unit = runSpectreTest(timeout = 90.seconds) {
        withHost(isDark = true, host = Host.Element) { automator ->
            openAndCheck(automator, opener = "ciacola-doc-text-color-token-dropdown", popover = "ciacola-doc-text-color-popover", name = "element-color-dark")
        }
    }

    @Test
    fun elementColorPopoverHasNoBlackCornersInLightTheme(): Unit = runSpectreTest(timeout = 90.seconds) {
        withHost(isDark = false, host = Host.Element) { automator ->
            openAndCheck(automator, opener = "ciacola-doc-text-color-token-dropdown", popover = "ciacola-doc-text-color-popover", name = "element-color-light")
        }
    }

    @Test
    fun themeColorPopoverHasNoBlackCorners(): Unit = runSpectreTest(timeout = 90.seconds) {
        withHost(isDark = true, host = Host.Theme) { automator ->
            openAndCheck(automator, opener = "ciacola-doc-theme-color-swatch-accent", popover = "design-color-accent-popover", name = "theme-color-dark")
        }
    }

    private enum class Host { Element, Theme }

    private suspend fun openAndCheck(automator: ComposeAutomator, opener: String, popover: String, name: String) {
        automator.click(automator.waitForNode(tag = opener, timeout = 10.seconds))
        // Move the pointer off the opener so its tooltip does not cover the popover.
        val host = runOnEdt { Window.getWindows().first { it is ComposeWindow && it.isShowing }.bounds }
        automator.moveTo(host.x + host.width - 20, host.y + host.height - 20)
        automator.waitUntil(description = "colour popover window", timeout = 10.seconds) { popupWindowBounds() != null }
        // Let the window settle: size, position and corner clipping are applied after the first frame.
        delay(600)
        automator.waitForIdle()
        val bounds = checkNotNull(runOnEdt { popupWindowBounds() }) { "the colour popover window closed" }
        val content = checkNotNull(automator.waitForNode(tag = popover, timeout = 5.seconds).boundsOnScreen)
        println("popover window=$bounds content=$content")
        val image = automator.screenshotAtDeviceScale(bounds)
        val scale = image.width.toDouble() / bounds.width
        save(image, "$name-popover.png")
        saveCornerZooms(image, scale, name)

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
            "Popover window corners are opaque black: " +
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
        Window.getWindows().firstOrNull { it.isShowing && it !is ComposeWindow && it.width > 40 && it.height > 40 }?.bounds

    private suspend fun withHost(isDark: Boolean, host: Host, block: suspend (ComposeAutomator) -> Unit) {
        val automator = automatorRule.automator
        val previousFlag = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        val windowRef = AtomicReference<ComposeWindow?>()
        val exitRef = AtomicReference<(() -> Unit)?>()
        val store = DeckDocumentStore(document(), initialLoad = DeckLoadState.Loaded)
        thread(name = "color-popover-corners", isDaemon = true) {
            application(exitProcessOnExit = false) {
                exitRef.set(::exitApplication)
                CiacolaJewelTheme(isDark = isDark) {
                    CiacolaJewelWindow(
                        onCloseRequest = ::exitApplication,
                        // Away from the screen's left edge, where a Dock tooltip can cover the popover.
                        state = rememberWindowState(position = WindowPosition(420.dp, 60.dp), size = DpSize(520.dp, 900.dp)),
                        title = "Colour popover corners",
                    ) {
                        windowRef.set(window)
                        Box(Modifier.fillMaxSize().background(JewelTheme.globalColors.panelBackground)) {
                            when (host) {
                                Host.Element -> {
                                    val controller = remember {
                                        DocumentElementInspectorController(store).apply {
                                            selectLocation("s1", 0)
                                            selectNode("title")
                                        }
                                    }
                                    DocumentElementInspectorUi(
                                        controller = controller,
                                        onCopyText = { true },
                                        modifier = Modifier.width(380.dp).fillMaxHeight(),
                                    )
                                }
                                Host.Theme -> {
                                    val controller = remember { DocumentThemeInspectorController(store) }
                                    DocumentThemeInspectorUi(controller = controller, modifier = Modifier.width(380.dp).fillMaxHeight())
                                }
                            }
                        }
                    }
                }
            }
        }
        try {
            automator.waitUntil(description = "window shown", timeout = 10.seconds) { windowRef.get()?.isShowing == true }
            block(automator)
        } finally {
            exitRef.get()?.invoke()
            JewelFlags.useCustomPopupRenderer = previousFlag
        }
    }

    private fun document() = DeckDocument(
        id = "popover-corners",
        title = "Popover corners",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 200.0),
                        // Danger sits near the end of the theme colours, below the list's first screen.
                        text = TextPayload(value = RichTextValue.Plain("Title"), style = "body", color = "danger"),
                    ),
                ),
            ),
        ),
    )

    private fun save(image: BufferedImage, fileName: String) {
        val dir = defaultSpectreCaptureDir() ?: return
        ImageIO.write(image, "png", File(dir, fileName))
    }

    /** 8x nearest-neighbour zooms of a 20-point square at each corner of the popover window. */
    private fun saveCornerZooms(image: BufferedImage, scale: Double, name: String) {
        if (defaultSpectreCaptureDir() == null) return
        val side = (20 * scale).roundToInt().coerceAtMost(minOf(image.width, image.height))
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
}

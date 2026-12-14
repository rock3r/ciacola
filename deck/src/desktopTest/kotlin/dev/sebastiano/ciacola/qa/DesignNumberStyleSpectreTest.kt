package dev.sebastiano.ciacola.qa

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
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
import dev.sebastiano.ciacola.document.CurvePresetCatalog
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.timeline.DocumentMotionStaggerInspector
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineSelection
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.CiacolaJewelWindow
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
import org.jetbrains.skiko.toBufferedImage
import org.junit.Rule

/**
 * The Design tab's numbers and the Curve menu in a real window, in both themes (#504).
 *
 * - Every number in the Design tab reads the same way: right-aligned tabular digits, the same
 *   decimals for the same kind of value, and a muted unit after the value (`px`, `°`, `%`).
 * - The Curve menu in the phase grid lists every curve by its full name: the menu window is as wide
 *   as its widest item, so the longest name is not cut. The closed menu shows its full name in a
 *   tooltip when the narrow column cuts it.
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to save the Design pane for a text box and a shape, the phase
 * grid, the open Curve menu and the closed menu's tooltip. Captures of the host window read the
 * window's own surface; popup windows are read from the screen.
 */
@OptIn(ExperimentalJewelApi::class)
class DesignNumberStyleSpectreTest {

    @get:Rule
    val automatorRule = qaAutomatorRule()

    @Test
    fun designNumbersAndCurveMenuInDarkTheme(): Unit = OsMouseEventFilter.isolate {
        runSpectreTest(timeout = 120.seconds) { exercise(isDark = true, name = "dark") }
    }

    @Test
    fun designNumbersAndCurveMenuInLightTheme(): Unit = OsMouseEventFilter.isolate {
        runSpectreTest(timeout = 120.seconds) { exercise(isDark = false, name = "light") }
    }

    private suspend fun exercise(isDark: Boolean, name: String) {
        val store = DeckDocumentStore(document(), initialLoad = DeckLoadState.Loaded)
        val elementController = AtomicReference<DocumentElementInspectorController?>()
        withWindow(isDark, title = "Design numbers", size = DpSize(400.dp, 1000.dp), position = WindowPosition(420.dp, 30.dp)) {
            val controller = remember {
                DocumentElementInspectorController(store).apply {
                    selectLocation("s1", 0)
                    selectNode("card")
                }
            }
            elementController.set(controller)
            DocumentElementInspectorUi(controller = controller, onCopyText = { true }, modifier = Modifier.width(380.dp).fillMaxHeight())
        }.use { host ->
            val automator = automatorRule.automator
            automator.waitForNode(tag = "ciacola-scrub-box-ciacola-doc-frame-x", timeout = 10.seconds)
            settle()
            save(screenshot(host.window), "design-$name-1-text-box.png")
            runOnEdt { checkNotNull(elementController.get()).selectNode("shape") }
            automator.waitUntil(description = "shape selected", timeout = 10.seconds) {
                automator.findOneByTestTag("ciacola-doc-inspector-surface-section") != null
            }
            settle()
            save(screenshot(host.window), "design-$name-2-shape.png")
        }

        withWindow(isDark, title = "Curve menu", size = DpSize(400.dp, 640.dp), position = WindowPosition(160.dp, 120.dp)) {
            val controller = remember { DocumentTimelineController(store) }
            DocumentMotionStaggerInspector(
                controller = controller,
                selection = DocumentTimelineSelection.BeatHeader("s1", 1),
                modifier = Modifier.width(380.dp).fillMaxHeight().padding(top = 8.dp),
            )
        }.use { host ->
            val automator = automatorRule.automator
            val combo = automator.waitForNode(tag = CURVE_TAG, timeout = 10.seconds)
            settle()
            save(screenshot(host.window), "curve-$name-1-grid.png")

            // Hover the closed menu: a cut name shows in full in a tooltip.
            val comboBounds = checkNotNull(combo.boundsOnScreen)
            automator.moveTo(comboBounds.x + comboBounds.width / 2 - 10, comboBounds.y + comboBounds.height / 2)
            delay(1_600)
            automator.waitForIdle()
            val tooltip = runOnEdt { popupWindow() }
            val tooltipBounds = tooltip?.let { runOnEdt { it.bounds } }
            println("CURVE_TOOLTIP theme=$name combo=$comboBounds tooltip=$tooltipBounds")
            saveWithPopup(host.window, comboBounds, tooltipBounds, tooltip?.let { surfaceOf(it) }, "curve-$name-2-tooltip.png")
            checkNotNull(tooltip) { "A cut curve name must show in full in a tooltip" }
            automator.moveTo(comboBounds.x - 150, comboBounds.y - 60)
            // The closed label holds the same name, so wait until the tooltip has gone.
            automator.waitUntil(description = "Curve tooltip closed", timeout = 5.seconds) {
                automator.findByText(LONGEST, exact = true).size == 1
            }
            delay(400)

            automator.click(combo)
            automator.waitUntil(description = "Curve menu open", timeout = 5.seconds) { automator.findByText(LONGEST, exact = true).size > 1 }
            delay(600)
            automator.waitForIdle()
            val menuWindow = checkNotNull(runOnEdt { popupWindow() }) { "No Curve menu window is showing" }
            val menu = runOnEdt { menuWindow.bounds }
            val itemBounds = automator.findByText(LONGEST, exact = true)
                .mapNotNull { it.boundsOnScreen }
                .firstOrNull { it.y >= menu.y && it.y + it.height <= menu.y + menu.height && !comboBounds.intersects(it) }
            checkNotNull(itemBounds) { "'$LONGEST' is not listed in the Curve menu ($menu)" }
            println("CURVE_MENU theme=$name menu=$menu item=$itemBounds combo=$comboBounds")
            saveWithPopup(host.window, comboBounds, menu, surfaceOf(menuWindow), "curve-$name-3-menu.png")
            assertTrue(
                itemBounds.x >= menu.x && itemBounds.x + itemBounds.width <= menu.x + menu.width,
                "The longest curve name '$LONGEST' ($itemBounds) fits inside the Curve menu ($menu)",
            )
            automator.pressKey(java.awt.event.KeyEvent.VK_ESCAPE)
        }
    }

    private class Host(val window: ComposeWindow, private val exit: () -> Unit, private val previousFlag: Boolean) : AutoCloseable {
        override fun close() {
            exit()
            JewelFlags.useCustomPopupRenderer = previousFlag
        }
    }

    private suspend fun withWindow(
        isDark: Boolean,
        title: String,
        size: DpSize,
        position: WindowPosition,
        content: @Composable () -> Unit,
    ): Host {
        val automator = automatorRule.automator
        val previousFlag = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        val windowRef = AtomicReference<ComposeWindow?>()
        val exitRef = AtomicReference<(() -> Unit)?>()
        thread(name = "design-number-style", isDaemon = true) {
            application(exitProcessOnExit = false) {
                exitRef.set(::exitApplication)
                CiacolaJewelTheme(isDark = isDark) {
                    CiacolaJewelWindow(onCloseRequest = ::exitApplication, state = rememberWindowState(position = position, size = size), title = title) {
                        windowRef.set(window)
                        Box(Modifier.fillMaxSize().background(JewelTheme.globalColors.panelBackground)) { content() }
                    }
                }
            }
        }
        automator.waitUntil(description = "$title window shown", timeout = 10.seconds) { windowRef.get()?.isShowing == true }
        return Host(checkNotNull(windowRef.get()), { exitRef.get()?.invoke() }, previousFlag)
    }

    private suspend fun settle() {
        delay(500)
        automatorRule.automator.waitForIdle()
    }

    /** The showing popup window: any showing window that is not a Compose window. */
    private fun popupWindow(): Window? =
        Window.getWindows().filter { it.isShowing && it !is ComposeWindow && it.width > 20 && it.height > 10 }
            .maxByOrNull { it.width * it.height }

    /**
     * The popup window's own Compose surface, never the screen, so no other app's window shows in the
     * capture. `null` when the window has no Compose surface.
     */
    private suspend fun surfaceOf(window: Window): BufferedImage? = runOnEdt {
        val bitmap = findSkiaLayer(window)?.screenshot() ?: return@runOnEdt null
        try {
            val raw = bitmap.toBufferedImage()
            BufferedImage(raw.width, raw.height, BufferedImage.TYPE_INT_ARGB).also { it.createGraphics().apply { drawImage(raw, 0, 0, null); dispose() } }
        } finally {
            bitmap.close()
        }
    }

    /** The host window's surface around [anchor], with the popup window pasted on top as the screen shows it. */
    private suspend fun saveWithPopup(window: ComposeWindow, anchor: Rectangle, popup: Rectangle?, popupImage: BufferedImage?, fileName: String) {
        if (defaultSpectreCaptureDir() == null) return
        val surface = screenshot(window)
        val (origin, layerWidth) = runOnEdt { checkNotNull(findSkiaLayer(window)).let { it.locationOnScreen to it.width } }
        val scale = surface.width.toDouble() / layerWidth
        fun px(points: Int) = (points * scale).roundToInt()
        var area = Rectangle(origin.x, origin.y, layerWidth, (surface.height / scale).roundToInt())
        if (popup != null) area = area.union(popup)
        area = area.union(anchor)
        val out = BufferedImage(px(area.width), px(area.height), BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.drawImage(surface, px(origin.x - area.x), px(origin.y - area.y), null)
        if (popup != null && popupImage != null) {
            g.drawImage(popupImage, px(popup.x - area.x), px(popup.y - area.y), px(popup.width), px(popup.height), null)
        }
        g.dispose()
        save(out, fileName)
    }

    private fun save(image: BufferedImage, fileName: String) {
        val dir = defaultSpectreCaptureDir() ?: return
        ImageIO.write(image, "png", File(dir, fileName))
    }

    private fun document() = DeckDocument(
        id = "design-number-style",
        title = "Design number style",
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
                            enter = Timing(delayMs = 100, durationMs = 28_350, curve = LONGEST_ENTRY.curve),
                        ),
                    ),
                ),
                nodes = listOf(
                    NodeSpec(
                        id = "card",
                        frame = FrameSpec(x = 120.5, y = -40.0, w = 640.0, h = 200.0),
                        opacity = 0.8,
                        rotation = -12.5,
                        scale = ScaleValue.Uniform(1.25),
                        text = TextPayload(
                            value = RichTextValue.Plain("Card"),
                            style = "body",
                            size = 48.0,
                            lineHeight = 56.0,
                            tracking = -0.5,
                            surface = SurfaceSpec(fill = Fill.Solid("#202833"), cornerRadius = 12.0, padding = PaddingSpec(24.0)),
                        ),
                    ),
                    NodeSpec(
                        id = "chip",
                        frame = FrameSpec(x = 120.0, y = 600.0, w = 200.0, h = 80.0),
                        text = TextPayload(value = RichTextValue.Plain("Chip"), style = "body"),
                        builds = listOf(Build.Enter(beat = 1, id = "enter-chip", effect = "fadeMove", durationMs = 300)),
                    ),
                    NodeSpec(
                        id = "shape",
                        frame = FrameSpec(x = 900.0, y = 300.0, w = 320.0, h = 180.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#3D7EFF"), stroke = StrokeSpec(color = "#FFFFFF", width = 2.5)),
                    ),
                ),
            ),
        ),
    )

    private companion object {
        const val CURVE_TAG = "ciacola-beat-phase-enter-curve"
        val LONGEST_ENTRY = CurvePresetCatalog.entries.maxBy { it.name.length }
        val LONGEST: String = LONGEST_ENTRY.name
    }
}

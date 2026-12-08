package dev.sebastiano.ciacola.qa

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.platform.testTag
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
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.CiacolaJewelWindow
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.TextField
import org.junit.Rule

/**
 * The Design pane's number fields in a real window, in both themes: each field is as tall as a
 * row, a click focuses it for typing, `Up` steps it, `Esc` leaves it, a drag inside a field selects
 * text and leaves the value alone, a drag on a field's label scrubs the value, and the field has the
 * same fill as a stock Jewel text field.
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to save the pane at rest, with a focused field, and in the
 * middle of a scrub. Captures read the window's own surface, never the screen.
 */
@OptIn(ExperimentalJewelApi::class)
class InspectorNumberFieldSpectreTest {

    @get:Rule
    val automatorRule = qaAutomatorRule()

    @Test
    fun numberFieldsFocusStepAndScrubInDarkTheme(): Unit = runSpectreTest(timeout = 90.seconds) {
        exercise(isDark = true, name = "dark")
    }

    @Test
    fun numberFieldsFocusStepAndScrubInLightTheme(): Unit = runSpectreTest(timeout = 90.seconds) {
        exercise(isDark = false, name = "light")
    }

    private suspend fun exercise(isDark: Boolean, name: String) {
        val automator = automatorRule.automator
        val previousFlag = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        val windowRef = AtomicReference<ComposeWindow?>()
        val exitRef = AtomicReference<(() -> Unit)?>()
        val controllerRef = AtomicReference<DocumentElementInspectorController?>()
        val store = DeckDocumentStore(document(), initialLoad = DeckLoadState.Loaded)
        thread(name = "inspector-number-field", isDaemon = true) {
            application(exitProcessOnExit = false) {
                exitRef.set(::exitApplication)
                CiacolaJewelTheme(isDark = isDark) {
                    CiacolaJewelWindow(
                        onCloseRequest = ::exitApplication,
                        state = rememberWindowState(position = WindowPosition(420.dp, 60.dp), size = DpSize(420.dp, 760.dp)),
                        title = "Inspector number fields",
                    ) {
                        windowRef.set(window)
                        // The window's shortcut host, as Studio has: the field's key claims dispatch below it.
                        val shortcuts = rememberStudioShortcutHost()
                        Box(Modifier.fillMaxSize().then(shortcuts.resolverRootModifier).background(JewelTheme.globalColors.panelBackground)) {
                            val controller = remember {
                                DocumentElementInspectorController(store).apply {
                                    selectLocation("s1", 0)
                                    selectNode("title")
                                }
                            }
                            controllerRef.set(controller)
                            Column {
                                // A stock Jewel text field, to compare the number fields with.
                                TextField(
                                    state = rememberTextFieldState("Stock Jewel field"),
                                    modifier = Modifier.padding(start = 40.dp, top = 8.dp).width(160.dp).testTag(REFERENCE_TAG),
                                )
                                DocumentElementInspectorUi(
                                    controller = controller,
                                    onCopyText = { true },
                                    modifier = Modifier.width(380.dp).fillMaxHeight(),
                                )
                            }
                        }
                    }
                }
            }
        }
        try {
            automator.waitUntil(description = "window shown", timeout = 10.seconds) { windowRef.get()?.isShowing == true }
            val window = checkNotNull(windowRef.get())
            val controller = checkNotNull(controllerRef.get())
            val keys = SyntheticInput(window)
            fun frame() = store.document.slides.first().nodes.first { it.id == "title" }.frame!!

            val xBox = automator.waitForNode(tag = "ciacola-scrub-box-ciacola-doc-frame-x", timeout = 10.seconds)
            val wBox = automator.waitForNode(tag = "ciacola-scrub-box-ciacola-doc-frame-w", timeout = 5.seconds)
            delay(400)
            automator.waitForIdle()
            val scale = runOnEdt { window.graphicsConfiguration.defaultTransform.scaleX }
            val rowHeight = checkNotNull(xBox.boundsOnScreen).height
            assertTrue(abs(rowHeight - 24) <= 1, "a number field is one 24-point row tall, was $rowHeight")
            assertEquals(rowHeight, checkNotNull(wBox.boundsOnScreen).height, "every number field has the same height")
            val region = layoutRegion(automator)
            save(capture(window, region), "$name-1-rest.png")

            // A click focuses the field for typing; Up steps it by one unit.
            val xInput = automator.waitForNode(tag = "ciacola-scrub-input-ciacola-doc-frame-x", timeout = 5.seconds)
            automator.click(xInput)
            automator.waitUntil(description = "X field focused", timeout = 5.seconds) { controller.textInputHasFocus }
            delay(300)
            automator.waitForIdle()
            save(capture(window, region), "$name-2-focused.png")
            val xBefore = frame().x
            automator.pressKey(KeyEvent.VK_UP)
            automator.waitUntil(description = "Up steps X", timeout = 5.seconds) { frame().x != xBefore }
            assertEquals(checkNotNull(xBefore) + 1.0, checkNotNull(frame().x), 1e-9, "Up steps X by one unit")
            automator.pressKey(KeyEvent.VK_ESCAPE)
            automator.waitUntil(description = "Esc leaves the field", timeout = 5.seconds) { !controller.textInputHasFocus }

            // A drag inside the W field selects text: the value stays.
            val wBefore = frame().w
            val inside = checkNotNull(wBox.centerOnScreen)
            keys.mouseMove(inside.x + 20, inside.y)
            delay(40)
            keys.mousePress()
            delay(40)
            try {
                for (i in 1..8) {
                    keys.mouseMove(inside.x + 20 - i * 5, inside.y)
                    delay(18)
                }
            } finally {
                keys.mouseRelease()
            }
            delay(200)
            automator.waitForIdle()
            assertEquals(wBefore, frame().w, "a drag inside the W field never scrubs it")
            automator.pressKey(KeyEvent.VK_ESCAPE)
            automator.waitUntil(description = "Esc leaves the W field", timeout = 5.seconds) { !controller.textInputHasFocus }

            // A drag on the W label scrubs it; capture the frame mid-drag.
            val wLabel = automator.waitForNode(tag = "ciacola-scrub-label-ciacola-doc-frame-w", timeout = 5.seconds)
            val start = checkNotNull(wLabel.centerOnScreen)
            keys.mouseMove(start.x, start.y)
            delay(40)
            keys.mousePress()
            delay(40)
            try {
                for (i in 1..12) {
                    keys.mouseMove(start.x + i * 5, start.y)
                    delay(18)
                }
                delay(200)
                automator.waitForIdle()
                save(capture(window, region), "$name-3-scrubbing.png")
                assertNotEquals(wBefore, frame().w, "dragging the W label scrubs it")
            } finally {
                keys.mouseRelease()
            }
            delay(200)
            assertTrue(!controller.textInputHasFocus, "a scrub leaves no field focused")
            println("NUMBER_FIELD_SPECTRE theme=$name scale=$scale rowHeight=$rowHeight x=$xBefore->${frame().x} w=$wBefore->${frame().w}")

            // The number field is filled like a stock Jewel text field: sample both, unfocused, just
            // inside the left border, where neither has text.
            automator.moveTo(region.x + region.width + 40, region.y + region.height + 40)
            delay(300)
            automator.waitForIdle()
            val numberFill = fillOf(window, checkNotNull(xBox.boundsOnScreen))
            val stockFill = fillOf(window, checkNotNull(automator.waitForNode(tag = REFERENCE_TAG, timeout = 5.seconds).boundsOnScreen))
            println("NUMBER_FIELD_FILL theme=$name number=${hex(numberFill)} stock=${hex(stockFill)}")
            assertEquals(hex(stockFill), hex(numberFill), "the number field has the stock Jewel text field fill")
        } finally {
            exitRef.get()?.invoke()
            JewelFlags.useCustomPopupRenderer = previousFlag
        }
    }

    /** The colour 5 points inside the left edge of [bounds], halfway down. */
    private suspend fun fillOf(window: ComposeWindow, bounds: Rectangle): Int {
        val probe = Rectangle(bounds.x + 4, bounds.y + bounds.height / 2 - 1, 3, 3)
        val image = capture(window, probe)
        return image.getRGB(image.width / 2, image.height / 2) and 0xFFFFFF
    }

    /**
     * The part of [window]'s own surface under [screenRegion], at device scale. It reads the window's
     * rendering, not the screen, so another app's window in front of it on a shared Mac does not
     * show up.
     */
    private suspend fun capture(window: ComposeWindow, screenRegion: Rectangle): BufferedImage {
        val image = screenshot(window)
        val (origin, width) = runOnEdt {
            val layer = checkNotNull(findSkiaLayer(window)) { "no Compose surface in the window" }
            layer.locationOnScreen to layer.width
        }
        val scale = image.width.toDouble() / width
        val x = ((screenRegion.x - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
        val y = ((screenRegion.y - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
        val w = (screenRegion.width * scale).toInt().coerceIn(1, image.width - x)
        val h = (screenRegion.height * scale).toInt().coerceIn(1, image.height - y)
        return image.getSubimage(x, y, w, h)
    }

    private fun hex(rgb: Int) = "#%06X".format(rgb)

    /** The reference field and the Layout section's number fields, with some margin for the focus ring. */
    private fun layoutRegion(automator: ComposeAutomator): Rectangle {
        val tags = listOf("x", "y", "w", "h").map { "ciacola-scrub-field-ciacola-doc-frame-$it" } +
            listOf("ciacola-scrub-field-ciacola-doc-rotation", "ciacola-scrub-field-ciacola-doc-scale", REFERENCE_TAG)
        val bounds = tags.mapNotNull { automator.findOneByTestTag(it)?.boundsOnScreen }
        check(bounds.isNotEmpty()) { "no layout fields found" }
        val union = bounds.reduce { a, b -> a.union(b) }
        return Rectangle(union.x - 16, union.y - 16, union.width + 32, union.height + 32)
    }

    private fun document() = DeckDocument(
        id = "number-fields",
        title = "Number fields",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 12_000.0, h = 200.0),
                        text = TextPayload(value = RichTextValue.Plain("Title"), style = "body"),
                    ),
                ),
            ),
        ),
    )

    private companion object {
        const val REFERENCE_TAG = "number-field-spectre-stock-text-field"
    }

    private fun save(image: BufferedImage, fileName: String) {
        val dir = defaultSpectreCaptureDir() ?: return
        ImageIO.write(image, "png", File(dir, fileName))
    }
}

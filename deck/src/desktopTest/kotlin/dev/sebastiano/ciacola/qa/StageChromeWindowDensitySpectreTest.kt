package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.InputEvent
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The text format toolbar and the selection handles on the stage keep the window's size in a real
 * Studio window. The stage scales the slide to fit the window, but Studio chrome over the slide
 * must not shrink with it. At the minimum window size the stage is very small, and before the fix
 * the toolbar buttons were about 10 dp.
 *
 * The test selects a text element of the foundation sample deck at the minimum window size and at
 * a large size. In both, a toolbar button is 24 dp tall, a handle's hit box is 16 dp, and the
 * toolbar and the bottom-right handle stay next to the element. A double-click then edits the text,
 * and the toolbar keeps its size just above the edited text. AWT screen units are window dp on macOS.
 *
 * Crops of the window around the element are saved to `build/evidence` at the repository root and
 * their paths are printed as `STAGE_CHROME_EVIDENCE`.
 */
class StageChromeWindowDensitySpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun chromeKeepsWindowSizeAtTheMinimumWindow(): Unit = runSpectreTest(timeout = 150.seconds) {
        drive(DpSize(640.dp, 420.dp), "min")
    }

    @Test
    fun chromeKeepsWindowSizeAtALargeWindow(): Unit = runSpectreTest(timeout = 150.seconds) {
        drive(DpSize(1600.dp, 1000.dp), "large")
    }

    private suspend fun drive(windowSize: DpSize, label: String) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = windowSize,
            deckId = "foundation",
            worker = "stage-chrome-$label",
            // The Story window of the app: a Studio window that knows its own density.
            nativePopups = true,
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi { elementController.selectNode(NODE) }
            settle()
            automator.waitForNode(tag = TOOLBAR, timeout = 5.seconds)
            automator.waitForNode(tag = HANDLE, timeout = 5.seconds)
            settle()

            val element = checkNotNull(automator.findOneByTestTag("ciacola-doc-stage-handles-$NODE")?.boundsOnScreen)
            val toolbar = checkNotNull(automator.findOneByTestTag(TOOLBAR)?.boundsOnScreen)
            val bold = checkNotNull(automator.findOneByTestTag("$TOOLBAR-bold")?.boundsOnScreen)
            val handle = checkNotNull(automator.findOneByTestTag(HANDLE)?.boundsOnScreen)
            println("STAGE_CHROME $label element=$element toolbar=$toolbar bold=$bold handle=$handle")
            saveCrop(label, Rectangle(element).apply { add(toolbar); add(handle) })

            assertTrue(abs(bold.height - 24) <= 1, "A toolbar button is 24 dp tall at the $label window, got ${bold.height}")
            assertTrue(abs(handle.width - 16) <= 1, "A handle's hit box is 16 dp at the $label window, got ${handle.width}")
            // The toolbar sits 14 dp above the element (or below it), and the handle just outside its corner.
            val gapAbove = element.y - (toolbar.y + toolbar.height)
            val gapBelow = toolbar.y - (element.y + element.height)
            assertTrue(gapAbove in 0..24 || gapBelow in 0..24, "The toolbar stays next to the element: $toolbar, $element")
            val handleCenterX = handle.x + handle.width / 2.0
            val handleCenterY = handle.y + handle.height / 2.0
            assertTrue(
                abs(handleCenterX - (element.x + element.width)) <= 12.0 && abs(handleCenterY - (element.y + element.height)) <= 12.0,
                "The handle sits at the element's bottom-right corner: $handle, $element",
            )

            // A real double-click edits the text in place. The toolbar keeps its size and sits just
            // above the edited text, whose bounds the editor reports at the slide's scale.
            for (attempt in 1..3) {
                val center = Point(element.x + element.width / 4, element.y + element.height / 2)
                awtClick(center, buttonMask = InputEvent.BUTTON1_DOWN_MASK)
                delay(60)
                awtClick(center, buttonMask = InputEvent.BUTTON1_DOWN_MASK)
                if (runCatching { automator.waitForNode(tag = FIELD, timeout = 3.seconds) }.isSuccess) break
                check(attempt < 3) { "a double-click on the text opens the in-place editor" }
                delay(500)
            }
            settle()
            val field = checkNotNull(automator.findOneByTestTag(FIELD)?.boundsOnScreen)
            val editingBar = checkNotNull(automator.findOneByTestTag(TOOLBAR)?.boundsOnScreen)
            val editingBold = checkNotNull(automator.findOneByTestTag("$TOOLBAR-bold")?.boundsOnScreen)
            println("STAGE_CHROME $label editing field=$field toolbar=$editingBar bold=$editingBold")
            saveCrop("$label-editing", Rectangle(field).apply { add(editingBar) })
            assertTrue(abs(editingBold.height - 24) <= 1, "A toolbar button is 24 dp tall while editing, got ${editingBold.height}")
            val editGap = field.y - (editingBar.y + editingBar.height)
            assertTrue(editGap in 0..16, "The toolbar sits just above the edited text: $editingBar, $field")
        }
    }

    /** Saves a crop of the window surface around [area], with a margin. */
    private suspend fun QaStudio.saveCrop(label: String, area: Rectangle) {
        val image = screenshot()
        val origin = window.contentPane.locationOnScreen
        val scale = image.width.toDouble() / window.contentPane.width
        fun px(v: Double) = (v * scale).roundToInt()
        val left = px(area.x - origin.x - 40.0).coerceIn(0, image.width - 1)
        val top = px(area.y - origin.y - 40.0).coerceIn(0, image.height - 1)
        val right = px(area.x + area.width - origin.x + 40.0).coerceIn(left + 1, image.width)
        val bottom = px(area.y + area.height - origin.y + 40.0).coerceIn(top + 1, image.height)
        val file = File(evidenceRoot(), "stage-chrome-$label.png").also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("STAGE_CHROME_EVIDENCE ${file.absolutePath}")
    }

    /** `build/evidence` under the repository root (the test runs in the `deck` module directory). */
    private fun evidenceRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        return File(dir ?: File("."), "build/evidence")
    }

    private companion object {
        const val NODE = "s1:prose"
        const val TOOLBAR = "ciacola-text-toolbar"
        const val FIELD = "ciacola-doc-inline-text-field"
        const val HANDLE = "ciacola-stage-resize-handle-$NODE-SE"
    }
}

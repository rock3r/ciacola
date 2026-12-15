package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The Text section's Layout and Vertical rows with a text area selected, in a real Studio window:
 * both rows show in the Design pane, and a crop of them is saved as evidence (its path is printed as
 * `TEXT_LAYOUT_EVIDENCE`). The labels' geometry is checked headlessly by `ClippedTextAuditTest`.
 */
class TextLayoutControlsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(): DeckDocument = DeckDocument(
        id = "text-layout-controls-fixture",
        title = "Text Layout Controls Fixture",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Text area",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "area",
                        frame = FrameSpec(x = 200.0, y = 200.0, w = 900.0, h = 400.0),
                        text = TextPayload(
                            value = RichTextValue.Plain("A text area"),
                            size = 72.0,
                            layout = TextLayouts.AREA,
                            verticalAlign = TextVerticalAligns.MIDDLE,
                        ),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun textAreaLayoutRowsShowInTheDesignPane(): Unit = runSpectreTest(timeout = 120.seconds) {
        val studio = qa.launchStudio(worker = "text-layout-controls", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi {
                studioWorkspace.activeTab = StudioInspectorTab.Design
                elementController.selectNode("area")
            }
            settle()

            // The Text section sits below Layers: scroll the pane until both rows and the checkbox under them show.
            val pane: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-element-inspector", timeout = 10.seconds).boundsOnScreen)
            val wheel = inputFor(window)
            fun autofit(): Rectangle? = automator.findOneByTestTag("ciacola-doc-text-autofit")?.boundsOnScreen
            // The Speaker Notes dock covers the bottom of the pane.
            fun visibleBottom(): Int = automator.findByText("Speaker Notes", true).mapNotNull { it.boundsOnScreen?.y }
                .filter { it > pane.y }.minOrNull() ?: (pane.y + pane.height)
            fun rowsShow(): Boolean {
                val box = autofit() ?: return false
                return box.height > 1 && box.y > pane.y && box.y + box.height + 40 <= visibleBottom()
            }
            // About 10 points a notch: a short window needs many notches to reach the Text section.
            for (attempt in 1..150) {
                if (rowsShow()) break
                wheel.mouseMove(pane.centerX.roundToInt(), (pane.y + pane.height / 3))
                wheel.mouseWheel(1)
                delay(60)
                settle()
            }
            assertTrue(rowsShow(), "the Layout and Vertical rows and the checkbox scrolled into view")
            val checkbox = checkNotNull(autofit())
            val vertical = checkNotNull(automator.findByText("Vertical", true).firstOrNull()?.boundsOnScreen) { "the Vertical row shows" }
            assertTrue(vertical.y < checkbox.y, "the Vertical row ($vertical) sits above the checkbox ($checkbox)")
            // Crop the window capture to the two rows and the checkbox, across the whole pane.
            val image = screenshot()
            // The capture is the window content, without the title bar.
            val origin = window.contentPane.locationOnScreen
            val scale = image.width.toDouble() / window.contentPane.width
            fun px(v: Int) = (v * scale).roundToInt()
            // The Layout row sits one row (about 30pt) above Vertical.
            val top = px(vertical.y - origin.y - 44).coerceAtLeast(0)
            val bottom = px(checkbox.y + checkbox.height - origin.y + 8).coerceAtMost(image.height)
            val left = px(pane.x - origin.x).coerceAtLeast(0)
            val right = px(pane.x + pane.width - origin.x).coerceAtMost(image.width)
            val crop = image.getSubimage(left, top, right - left, bottom - top)
            val file = File(evidenceDir, "text-layout-controls-text-area.png").also { it.parentFile.mkdirs() }
            ImageIO.write(crop, "png", file)
            println("TEXT_LAYOUT_EVIDENCE ${file.absolutePath}")
            println("TEXT_LAYOUT_EVIDENCE ${saveScreenshot("text-layout-controls-window").absolutePath}")
        }
    }
}

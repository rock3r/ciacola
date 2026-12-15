package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * A selected text area whose text is taller than its fixed height shows the overflow marker under
 * its bottom edge in a real Studio window, in dark and light (#284). The marker is gone in Review and
 * Present. A crop around the frame is saved as evidence; its path is printed as `TEXT_OVERFLOW_EVIDENCE`.
 */
class TextOverflowMarkerSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(
        themeName: String,
        rotation: Double = 0.0,
        frame: FrameSpec = FrameSpec(x = 360.0, y = 220.0, w = 1200.0, h = 160.0),
    ): DeckDocument = DeckDocument(
        id = "text-overflow-marker-fixture",
        title = "Text Overflow Marker Fixture",
        defaultTheme = themeName,
        themes = mapOf(themeName to DeckThemeSpec(preset = if (themeName == "light") "keynoteLight" else "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Overflowing text area",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "area",
                        frame = frame,
                        rotation = rotation,
                        text = TextPayload(
                            value = RichTextValue.Plain(
                                "This text area keeps a fixed height, and its copy now runs to three lines, " +
                                    "so the last lines no longer fit inside the frame.",
                            ),
                            size = 72.0,
                        ),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun overflowMarkerShowsInDarkTheme(): Unit = runSpectreTest(timeout = 150.seconds) {
        checkMarker(DeckThemePreset.StageDark)
    }

    @Test
    fun overflowMarkerShowsInLightTheme(): Unit = runSpectreTest(timeout = 150.seconds) {
        checkMarker(DeckThemePreset.KeynoteLight)
    }

    @Test
    fun overflowMarkerFollowsAQuarterTurnedFrame(): Unit = runSpectreTest(timeout = 150.seconds) {
        val studio = qa.launchStudio(
            worker = "text-overflow-marker-turned",
            useDeckDefaultTheme = true,
            documentFactory = {
                // Small enough that the turned frame stays on the stage, so its handles box is not clipped.
                val frame = FrameSpec(x = 660.0, y = 460.0, w = 600.0, h = 160.0)
                fixture("dark", rotation = 90.0, frame = frame) to deckSpecimens { }
            },
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi { elementController.selectNode("area") }
            settle()
            // Turned a quarter clockwise, the frame's bottom edge is its left side: the text spills left.
            val frame: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-handles-area", timeout = 10.seconds).boundsOnScreen)
            val marker: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-stage-text-overflow-area", timeout = 10.seconds).boundsOnScreen)
            println("TEXT_OVERFLOW_EVIDENCE ${saveScreenshot("text-overflow-marker-turned").absolutePath}")
            assertTrue(marker.x + marker.width <= frame.x - frame.width / 2, "the marker ($marker) sits left of the turned frame ($frame), past the spill")
            assertTrue(abs(marker.centerY - frame.centerY) <= 2.0, "the marker ($marker) is centred along the turned frame ($frame)")
        }
    }

    private suspend fun checkMarker(preset: DeckThemePreset) {
        val themeName = if (preset == DeckThemePreset.KeynoteLight) "light" else "dark"
        val studio = qa.launchStudio(
            preset = preset,
            worker = "text-overflow-marker-$themeName",
            useDeckDefaultTheme = true,
            documentFactory = { fixture(themeName) to deckSpecimens { } },
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi { elementController.selectNode("area") }
            settle()

            val frame: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-handles-area", timeout = 10.seconds).boundsOnScreen)
            val marker: Rectangle = checkNotNull(
                automator.waitForNode(tag = "ciacola-stage-text-overflow-area", timeout = 10.seconds).boundsOnScreen,
            ) { "the overflow marker shows under the selected text area" }
            assertTrue(marker.y >= frame.y + frame.height + frame.height / 2, "the marker ($marker) sits below the overflowing text, past the frame ($frame)")
            assertTrue(abs(marker.centerX - frame.centerX) <= 2.0, "the marker ($marker) is centred under the frame ($frame)")

            val image = screenshot()
            val origin = window.contentPane.locationOnScreen
            val scale = image.width.toDouble() / window.contentPane.width
            fun px(v: Double) = (v * scale).roundToInt()
            val left = px(frame.x - origin.x - 40.0).coerceAtLeast(0)
            val top = px(frame.y - origin.y - 40.0).coerceAtLeast(0)
            val right = px(frame.x + frame.width - origin.x + 40.0).coerceAtMost(image.width)
            val bottom = px(marker.y + marker.height - origin.y + 60.0).coerceAtMost(image.height)
            val crop = image.getSubimage(left, top, right - left, bottom - top)
            val file = File(evidenceDir, "text-overflow-marker-$themeName.png").also { it.parentFile.mkdirs() }
            ImageIO.write(crop, "png", file)
            println("TEXT_OVERFLOW_EVIDENCE ${file.absolutePath}")

            for (mode in listOf(StudioMode.Review, StudioMode.Present)) {
                onUi { studioWorkspace.switchMode(mode) }
                settle()
                assertNull(automator.findOneByTestTag("ciacola-stage-text-overflow-area"), "no overflow marker in $mode")
            }
            onUi { studioWorkspace.switchMode(StudioMode.Edit) }
            settle()
        }
    }
}

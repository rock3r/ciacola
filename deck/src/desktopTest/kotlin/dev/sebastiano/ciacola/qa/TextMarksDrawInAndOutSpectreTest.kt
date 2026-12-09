package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * A highlighter and an underline, each anchored to its own text, draw in, hold and draw out on
 * their own beats. Checked in a real Studio window by counting each mark's colour inside its
 * text's on-screen frame while stepping through the beats.
 */
class TextMarksDrawInAndOutSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val title = "Marks draw attention"
    private val body = "A highlighter sweeps over the words that matter and wraps onto the next line."

    private val doc = DeckDocument(
        id = "text-marks-spectre",
        title = "Text marks",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Marks",
                // 0: no marks. 1: underline draws in. 2: highlighter draws in. 3: underline erases.
                // 4: highlighter erases.
                beats = List(5) { BeatSpec() },
                nodes = listOf(
                    NodeSpec(
                        id = "hl",
                        mark = MarkPayload(anchor = "body", start = body.indexOf("the words"), color = HIGHLIGHT, opacity = 0.6),
                        builds = listOf(
                            Build.Enter(beat = 2, effect = "draw", durationMs = DRAW_MS),
                            Build.Exit(beat = 4, effect = "erase", durationMs = 600),
                        ),
                    ),
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(160.0, 120.0, 1600.0, 160.0),
                        text = TextPayload(RichTextValue.Plain(title), size = 96.0),
                    ),
                    NodeSpec(
                        id = "body",
                        frame = FrameSpec(160.0, 420.0, 1200.0, 420.0),
                        text = TextPayload(RichTextValue.Plain(body), size = 72.0),
                    ),
                    NodeSpec(
                        id = "ul",
                        mark = MarkPayload(anchor = "title", start = title.indexOf("attention"), style = "underline", color = UNDERLINE, thickness = 0.09),
                        builds = listOf(
                            Build.Enter(beat = 1, effect = "draw", durationMs = 600),
                            Build.Exit(beat = 3, effect = "erase", durationMs = 600),
                        ),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun eachMarkDrawsInHoldsAndDrawsOutOnItsOwnBeat(): Unit = runSpectreTest(timeout = 150.seconds) {
        val captures = System.getenv("CIACOLA_SPECTRE_CAPTURE_DIR")?.takeIf { it.isNotBlank() }?.let(::File)
            ?: kotlin.io.path.createTempDirectory("ciacola-text-marks-").toFile()
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = DpSize(1280.dp, 840.dp),
            timelineDocked = false,
            worker = "text-marks",
            documentFactory = { doc to DeckSpecimenRegistry.Empty },
        )
        with(studio) {
            settle()

            suspend fun step(beat: Int, direction: AdvanceDirection = AdvanceDirection.Forward) {
                onUi { animatic.advance(direction) }
                automator.waitUntil(description = "stepped to beat $beat", timeout = 5.seconds) {
                    animatic.presentedIndex == Storyboard.Index(0, beat)
                }
            }

            suspend fun counts(name: String): Pair<Int, Int> {
                val image = screenshot(settleDelayMs = 0L)
                ImageIO.write(image, "png", File(captures.apply { mkdirs() }, "$name.png"))
                return count(image, "body", ::isHighlight) to count(image, "title", ::isUnderline)
            }

            val (hl0, ul0) = counts("marks-0-none")
            assertEquals(0 to 0, hl0 to ul0, "no mark shows before its beat")

            step(1)
            delay(1200)
            val (hl1, ul1) = counts("marks-1-underline")
            assertTrue(ul1 > 200, "the underline drew in ($ul1 pixels)")
            assertEquals(0, hl1, "the highlighter waits for its own beat")

            // The highlighter draws in over DRAW_MS: sample it while the pen moves.
            // Studio steps between beats at once, so scrub through the beat 1 -> 2 segment the way the
            // timeline does and sample the highlighter at each point of its draw.
            val drawSegment = onUi { animatic.activeFromStateIndex }
            val partial = mutableListOf<Int>()
            for (fraction in listOf(0.2f, 0.4f, 0.6f, 0.8f)) {
                onUi { animatic.seekToSegment(drawSegment, fraction) }
                delay(400)
                partial += counts("marks-2-drawing-${(fraction * 100).toInt()}").first
            }
            // Rest on beat 2 directly: while resting mid-segment, presentedIndex already names beat 2.
            onUi { animatic.jumpTo(Storyboard.Index(0, 2)) }
            delay(800)
            val (hl2, ul2) = counts("marks-2-both")
            println("text-marks: highlighter while drawing $partial, then $hl2; underline $ul1 -> $ul2; captures in $captures")
            assertTrue(hl2 > 2000, "the highlighter drew in ($hl2 pixels)")
            assertTrue(partial.any { it > hl2 / 10 && it < hl2 * 9 / 10 }, "the highlighter drew in gradually: $partial of $hl2")
            assertTrue(partial.zipWithNext().all { (a, b) -> b >= a - hl2 / 50 }, "the pen only moves forward: $partial")
            assertTrue(ul2 in (ul1 * 9 / 10)..(ul1 * 11 / 10), "the underline holds while the highlighter draws ($ul1 then $ul2)")

            step(3)
            delay(1200)
            val (hl3, ul3) = counts("marks-3-underline-out")
            assertEquals(0, ul3, "the underline drew out")
            assertTrue(hl3 in (hl2 * 9 / 10)..(hl2 * 11 / 10), "the highlighter holds while the underline erases ($hl2 then $hl3)")

            // Halfway through the erase, the start of the highlight is gone and its end is still there.
            val eraseSegment = onUi { animatic.activeFromStateIndex }
            onUi { animatic.seekToSegment(eraseSegment, 0.5f) }
            delay(400)
            val (hlErasing, _) = counts("marks-4-erasing-50")
            assertTrue(hlErasing > hl2 / 10 && hlErasing < hl2 * 9 / 10, "the highlighter erases gradually ($hlErasing of $hl2)")

            onUi { animatic.jumpTo(Storyboard.Index(0, 4)) }
            delay(1200)
            val (hl4, ul4) = counts("marks-4-none")
            assertEquals(0 to 0, hl4 to ul4, "both marks are gone")

            // Back one beat: the highlighter is there again, the underline is not.
            step(3, AdvanceDirection.Backward)
            delay(1200)
            val (hlBack, ulBack) = counts("marks-5-back")
            assertTrue(hlBack > hl2 * 9 / 10 && ulBack == 0, "stepping back restores the highlighter only ($hlBack, $ulBack)")
        }
    }

    /** Pixels of [matches] inside node [id]'s on-screen frame (grown a little for the overhang). */
    private fun QaStudio.count(image: BufferedImage, id: String, matches: (Int) -> Boolean): Int {
        val bounds = checkNotNull(automator.findOneByTestTag("doc-node-$id")?.boundsOnScreen) { "Missing doc-node-$id" }
        val scale = image.width.toDouble() / window.width.coerceAtLeast(1)
        val origin = window.locationOnScreen
        val pad = 16
        val x0 = ((bounds.x - pad - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
        val y0 = ((bounds.y - pad - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
        val x1 = ((bounds.x + bounds.width + pad - origin.x) * scale).toInt().coerceIn(x0, image.width)
        val y1 = ((bounds.y + bounds.height + pad - origin.y) * scale).toInt().coerceIn(y0, image.height)
        var n = 0
        for (y in y0 until y1) for (x in x0 until x1) if (matches(image.getRGB(x, y))) n++
        return n
    }

    private fun isHighlight(argb: Int): Boolean {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return g > 70 && g > r + 40 && g > b + 40
    }

    private fun isUnderline(argb: Int): Boolean {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return r > 170 && g < 100 && b < 100
    }

    private companion object {
        const val HIGHLIGHT = "#00E060"
        const val UNDERLINE = "#FF2D2D"
        const val DRAW_MS = 2400
    }
}

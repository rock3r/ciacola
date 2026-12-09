package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * "Deliver by" never moves the text. A centred, bold, single-line text node with a Zoom build sits
 * parked on stage in a real Studio window while the test clicks Object, Paragraph, Word and
 * Character in the Inspector, and back to Object. Every stage capture must match the first one.
 *
 * Two parkings are covered: resting after the build on its own beat, and the playhead on the end of
 * a Magic Move transition into a slide whose build starts with the slide.
 *
 * Each capture path is printed as `DELIVERY_REST_LAYOUT_EVIDENCE`, and so is a clip of the toggling.
 */
class DeliveryRestLayoutSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(withTransition: Boolean): DeckDocument {
        val before = if (withTransition) {
            """{ "id": "before", "title": "Before", "beats": [{}],
                 "transition": { "type": "magicMove", "durationMs": 680 },
                 "nodes": [{ "id": "b", "frame": { "x": 128, "y": 200, "w": 900, "h": 120 },
                             "text": { "value": "Before", "size": 80 } }] },"""
        } else {
            ""
        }
        val magicMove = if (withTransition) """"magicMove": { "enter": { "effect": "fadeMove", "direction": "up" } },""" else ""
        val json = """
            {
              "format": 1, "id": "delivery-rest-layout-fixture", "title": "Delivery Rest Layout Fixture",
              "stage": { "width": 1920, "height": 1080 },
              "themes": { "t": { "colors": { "background": "#F03040", "foreground": "#3A1010" } } },
              "defaultTheme": "t",
              "slides": [$before {
                "id": "s", "title": "Hello",
                "beats": [${if (withTransition) "{}" else "{}, {}"}],
                "nodes": [{
                  "id": "hello", $magicMove
                  "frame": { "x": 128, "y": 450, "w": 1664, "h": 160 },
                  "text": { "value": "HELLO THERE", "size": 116, "weight": 700, "lineHeight": 140, "align": "center" },
                  "builds": [{ "kind": "enter", "beat": ${if (withTransition) 0 else 1}, "effect": "zoom", "durationMs": 500 }]
                }]
              }]
            }
        """.trimIndent()
        return assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document
    }

    @Test
    fun switchingDeliveryNeverMovesTextRestingAfterItsBuild(): Unit = runSpectreTest(timeout = 180.seconds) {
        exercise(name = "rest", withTransition = false)
    }

    @Test
    fun switchingDeliveryNeverMovesTextParkedOnTheTransitionIntoItsSlide(): Unit = runSpectreTest(timeout = 180.seconds) {
        exercise(name = "transition", withTransition = true)
    }

    private suspend fun exercise(name: String, withTransition: Boolean) {
        val studio = qa.launchStudio(
            worker = "delivery-rest-layout-$name",
            windowSize = DpSize(1360.dp, 1000.dp),
            documentFactory = { fixture(withTransition) to deckSpecimens { } },
        )
        with(studio) {
            openTimeline()
            val scene = if (withTransition) 1 else 0
            val frame = if (withTransition) 0 else 1
            restOnBeat(sceneIndex = scene, frameIndex = frame)
            val track = onUi {
                controller.snapshot.trackRefsByTrackId.values
                    .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                    .single { it.nodeId == "hello" }
            }

            // Park the playhead: on the rest beat, or a hair before the target slide's first beat,
            // which is the end of the transition into it (where the timeline reads "Slide 1 → 2").
            suspend fun park() {
                val beat = controller.snapshot.snapshot.eventBeats.first { it.sceneIndex == scene && it.frameIndex == frame }
                onUi {
                    controller.selectTrack(track.trackId)
                    studioWorkspace.activeTab = StudioInspectorTab.Animate
                    controller.seekToMs(if (withTransition) beat.timeMs - 1 else beat.timeMs, isTimelineScrub = true)
                }
                settle()
                if (runCatching { automator.waitForNode(tag = "ciacola-animate-section-track-effect", timeout = 5.seconds) }.isFailure) {
                    println("DELIVERY_REST_LAYOUT_EVIDENCE ${saveScreenshot("delivery-$name-no-effect-section").absolutePath}")
                    error("The Animate inspector shows no Effect section at ${onUi { controller.playheadMs }} ms")
                }
                settle()
                println("DELIVERY_REST_LAYOUT $name playheadMs=${onUi { controller.playheadMs }} beatMs=${beat.timeMs}")
            }

            // The window's own surface, not a desktop grab, so nothing on top of the window leaks in.
            suspend fun captureStage(): BufferedImage {
                waitForWindowVisualIdle()
                val stage = checkNotNull(automator.findOneByTestTag("ciacola-review-stage")).boundsOnScreen
                val (origin, widthPt) = onUi { window.contentPane.locationOnScreen to window.contentPane.width }
                val image = screenshot()
                val scale = image.width.toDouble() / widthPt
                val x = ((stage.x - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
                val y = ((stage.y - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
                val w = (stage.width * scale).toInt().coerceAtMost(image.width - x)
                val h = (stage.height * scale).toInt().coerceAtMost(image.height - y)
                return image.getSubimage(x, y, w, h)
            }

            // A segment merges its tag into the segment row, so a segment is found by its label.
            suspend fun pick(label: String): BufferedImage {
                park()
                val box = checkNotNull(automator.waitForNode(tag = "ciacola-track-by-segments", timeout = 5.seconds).boundsOnScreen)
                val option = checkNotNull(
                    automator.findByText(label, true).firstOrNull { it.boundsOnScreen?.let { b -> box.contains(b.centerX, b.centerY) } == true },
                ) { "Deliver by offers $label" }
                automator.click(option)
                settle()
                park()
                return captureStage()
            }

            val steps = listOf("Object", "Paragraph", "Word", "Character", "Object")
            val reference = pick(steps.first())
            val failures = mutableListOf<String>()
            for ((index, by) in steps.withIndex()) {
                val stage = pick(by)
                val file = File(evidenceDir, "delivery-$name-${index + 1}-${by.lowercase()}.png")
                file.parentFile.mkdirs()
                ImageIO.write(stage, "png", file)
                println("DELIVERY_REST_LAYOUT_EVIDENCE ${file.absolutePath}")
                val window = saveScreenshot("delivery-$name-window-${index + 1}-${by.lowercase()}")
                println("DELIVERY_REST_LAYOUT_EVIDENCE ${window.absolutePath}")
                val differing = differingPixels(reference, stage)
                println("DELIVERY_REST_LAYOUT $name by=$by differingPixels=$differing")
                if (differing > 0) failures += "$name, $by: $differing px differ from Object"
            }

            val clip = record("delivery-$name-toggle", fps = 10) {
                for (by in steps) {
                    pick(by)
                    kotlinx.coroutines.delay(700)
                }
            }
            println("DELIVERY_REST_LAYOUT_EVIDENCE ${clip.mp4.absolutePath}")
            println("DELIVERY_REST_LAYOUT_EVIDENCE ${clip.gif.absolutePath}")
            assertTrue(failures.isEmpty(), failures.joinToString("\n"))
        }
    }

    /** Pixels whose channels differ by more than 2 (antialiasing noise). */
    private fun differingPixels(a: BufferedImage, b: BufferedImage): Int {
        var count = 0
        for (y in 0 until minOf(a.height, b.height)) {
            for (x in 0 until minOf(a.width, b.width)) {
                val p = a.getRGB(x, y)
                val q = b.getRGB(x, y)
                val d = maxOf(
                    Math.abs((p shr 16 and 255) - (q shr 16 and 255)),
                    Math.abs((p shr 8 and 255) - (q shr 8 and 255)),
                    Math.abs((p and 255) - (q and 255)),
                )
                if (d > 2) count++
            }
        }
        return count
    }
}

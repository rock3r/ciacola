package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.KeyEvent
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule

/**
 * A word-delivery build in a real Studio window:
 * - the Text fragments section shows Stagger, Order and Reverse, and a typed stagger reaches the
 *   build and its summary line;
 * - Fade move's Distance is a typed field with its unit;
 * - dragging the Distance label scrubs it, and a drag inside the field leaves the value alone.
 *
 * Screenshots and a clip of the label scrub go to the QA evidence directory; each path is printed as
 * `DELIVERY_STAGGER_EVIDENCE`.
 */
class DeliveryStaggerAndScrubSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(): DeckDocument = DeckDocument(
        id = "delivery-stagger-fixture",
        title = "Delivery Stagger Fixture",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Words",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "line",
                        frame = FrameSpec(x = 160.0, y = 420.0, w = 1600.0, h = 200.0),
                        text = TextPayload(value = RichTextValue.Plain("Every word arrives on its own beat"), size = 72.0),
                        builds = listOf(Build.Enter(beat = 1, effect = "fadeMove", durationMs = 600, by = DeliveryBy.Word)),
                    ),
                ),
            ),
        ),
    )

    private fun QaStudio.lineBuild(): Build.Enter =
        store.document.slides.first().nodes.first { it.id == "line" }.builds.single() as Build.Enter

    private suspend fun QaStudio.selectLineBuild() {
        onUi {
            studioWorkspace.inspectorWidthDp = 400f
            val track = controller.snapshot.trackRefsByTrackId.values
                .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .single { it.nodeId == "line" }
            controller.selectTrack(track.trackId)
            studioWorkspace.activeTab = StudioInspectorTab.Animate
        }
        settle()
        automator.waitForNode(tag = "ciacola-animate-section-track-effect", timeout = 5.seconds)
        settle()
    }

    private suspend fun QaStudio.shot(name: String) {
        val file = saveScreenshot(name)
        println("DELIVERY_STAGGER_EVIDENCE ${file.absolutePath}")
    }

    /** Scrolls the Animate pane until the node tagged [tag] is well inside the window. */
    private suspend fun QaStudio.scrollIntoView(tag: String, offScreenIsAbove: Boolean = false): AutomatorNode {
        automator.waitForNode(tag = tag, timeout = 10.seconds)
        val pane = checkNotNull(automator.waitForNode(tag = "ciacola-doc-animate-panel-root", timeout = 10.seconds).boundsOnScreen)
        val content = window.contentPane.let { Rectangle(it.locationOnScreen, it.size) }
        val wheel = inputFor(window)
        repeat(40) {
            val box = automator.findOneByTestTag(tag)?.boundsOnScreen
            if (box != null && box.height > 4 && box.y > content.y + 120 && box.y + box.height < content.y + content.height - 440) {
                return checkNotNull(automator.findOneByTestTag(tag))
            }
            val down = if (box == null || box.height <= 4) !offScreenIsAbove else box.y > content.y + content.height / 2
            wheel.mouseMove(pane.x + pane.width / 2, pane.y + 160)
            wheel.mouseWheel(if (down) 1 else -1)
            delay(60)
            settle()
        }
        return checkNotNull(automator.findOneByTestTag(tag)) { "$tag is on screen" }
    }

    private suspend fun QaStudio.typeInto(tag: String, digits: String) {
        automator.click(automator.waitForNode(tag = tag, timeout = 5.seconds))
        automator.waitUntil(description = "$tag holds the keyboard", timeout = 5.seconds) {
            automator.findOneByTestTag(tag)?.isFocused == true
        }
        val keys = inputFor(window)
        keys.keyPress(KeyEvent.VK_META)
        keys.keyPress(KeyEvent.VK_A)
        keys.keyRelease(KeyEvent.VK_A)
        keys.keyRelease(KeyEvent.VK_META)
        delay(40)
        for (c in digits) {
            keys.keyPress(KeyEvent.VK_0 + (c - '0'))
            keys.keyRelease(KeyEvent.VK_0 + (c - '0'))
            delay(40)
        }
        keys.keyPress(KeyEvent.VK_ENTER)
        keys.keyRelease(KeyEvent.VK_ENTER)
        settle()
    }

    private fun QaStudio.distance(): Double? = lineBuild().args["distance"]?.jsonPrimitive?.doubleOrNull

    @Test
    fun aWordDeliveryBuildEditsItsStaggerAndDistanceScrubsFromItsLabel(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            worker = "delivery-stagger",
            windowSize = androidx.compose.ui.unit.DpSize(1360.dp, 1000.dp),
            documentFactory = { fixture() to deckSpecimens { } },
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            selectLineBuild()

            // Part 1: the stagger controls on a word delivery.
            scrollIntoView("ciacola-delivery-stagger-controls")
            shot("delivery-stagger-controls")
            typeInto("ciacola-scrub-input-delivery-stagger", "60")
            automator.waitUntil(description = "the build takes the typed stagger", timeout = 5.seconds) { lineBuild().stagger?.ms == 60 }
            val summary = automator.findOneByTestTag("ciacola-fragment-summary")?.text
            println("DELIVERY_STAGGER summary=$summary")
            assertTrue(summary?.contains("60ms cascade") == true, "the summary follows the stagger, was $summary")
            automator.pressKey(KeyEvent.VK_ESCAPE)
            settle()
            scrollIntoView("ciacola-delivery-stagger-controls")
            shot("delivery-stagger-60ms")

            // Part 2: Distance is a typed field with its unit.
            val distanceInput = scrollIntoView("ciacola-scrub-input-effect-arg-distance", offScreenIsAbove = true)
            shot("distance-field")
            assertEquals("48", distanceInput.editableText ?: distanceInput.text)

            // Part 3: a drag inside the field selects text and leaves the value alone.
            val inside: Rectangle = checkNotNull(scrollIntoView("ciacola-scrub-input-effect-arg-distance", offScreenIsAbove = true).boundsOnScreen)
            println("DELIVERY_STAGGER distanceBounds=$inside window=${window.bounds} content=${window.contentPane.locationOnScreen}")
            awtDrag(
                from = Point(inside.x + inside.width - 30, inside.y + inside.height / 2),
                to = Point(inside.x + inside.width - 70, inside.y + inside.height / 2),
            )
            settle()
            assertEquals(null, distance(), "a drag inside the Distance field never scrubs it")
            shot("distance-drag-inside-selects")
            automator.pressKey(KeyEvent.VK_ESCAPE)
            settle()

            // Dragging the label scrubs, as one gesture; recorded as a clip.
            val label: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-scrub-label-effect-arg-distance", timeout = 5.seconds).boundsOnScreen)
            val from = Point(label.x + label.width / 3, label.y + label.height / 2)
            val undoBefore = store.undoHistoryLabels().size
            val clip = record("distance-label-scrub", fps = 20) {
                delay(400)
                input.mouseMove(from.x, from.y)
                delay(500)
                awtDrag(from = from, to = Point(from.x + 90, from.y), steps = 30, stepDelayMs = 30L)
                delay(300)
                // The pointer is past the label now: a second scrub starts on the label again.
                input.mouseMove(from.x, from.y)
                delay(300)
                awtDrag(from = from, to = Point(from.x - 40, from.y), steps = 20, stepDelayMs = 30L)
                delay(600)
            }
            println("DELIVERY_STAGGER_EVIDENCE ${clip.mp4.absolutePath}")
            println("DELIVERY_STAGGER_EVIDENCE ${clip.gif.absolutePath}")
            val scrubbed = distance()
            println("DELIVERY_STAGGER distance=$scrubbed")
            assertNotEquals(null, scrubbed, "dragging the Distance label scrubs it")
            assertTrue(checkNotNull(scrubbed) > 48.0, "a net drag to the right raises Distance, was $scrubbed")
            assertEquals(undoBefore + 2, store.undoHistoryLabels().size, "each label drag is one undo step")
            shot("distance-after-label-scrub")
        }
    }
}

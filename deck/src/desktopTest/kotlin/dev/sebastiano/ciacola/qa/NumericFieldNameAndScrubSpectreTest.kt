package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeWindow
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The Animate pane's number fields in a real Studio window (#504):
 * - the track Duration field shows a five-digit value whole (`28350 ms`, a regression of #150);
 * - the Repeat section's `Times` field is a short field with no suffix, its label lines up with the
 *   checkboxes below it, and a 60-point drag on its label moves the count by about 7, not 60;
 * - the phase grid's number cells have accessible names such as `Delay, Exit`, and its number
 *   headers are right-aligned over their columns.
 *
 * Crops of each area go to the QA evidence directory, or to `CIACOLA_NUMERIC_EVIDENCE_DIR` when set;
 * each path is printed as `NUMERIC_FIELD_EVIDENCE`.
 */
class NumericFieldNameAndScrubSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(): DeckDocument = DeckDocument(
        id = "numeric-field-fixture",
        title = "Numeric Field Fixture",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Numbers",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "long",
                        frame = FrameSpec(x = 160.0, y = 160.0, w = 900.0, h = 140.0),
                        text = TextPayload(value = RichTextValue.Plain("A long build"), size = 72.0),
                        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 28_350)),
                    ),
                    NodeSpec(
                        id = "pulse",
                        frame = FrameSpec(x = 160.0, y = 480.0, w = 900.0, h = 140.0),
                        text = TextPayload(value = RichTextValue.Plain("Pulse"), size = 72.0),
                        builds = listOf(Build.Emphasis(beat = 1, effect = "pulse", durationMs = 400, repeat = BuildRepeat.Count(3))),
                    ),
                ),
            ),
        ),
    )

    private suspend fun QaStudio.selectBuildOf(nodeId: String, sectionTag: String) {
        onUi {
            studioWorkspace.inspectorWidthDp = 388f
            val track = controller.snapshot.trackRefsByTrackId.values
                .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .single { it.nodeId == nodeId }
            controller.selectTrack(track.trackId)
            studioWorkspace.activeTab = StudioInspectorTab.Animate
        }
        settle()
        automator.waitForNode(tag = sectionTag, timeout = 5.seconds)
        settle()
    }

    /**
     * Scrolls the inspector with the mouse wheel until [tag] shows whole: the Repeat section sits
     * below the fold at the default window height.
     */
    private suspend fun QaStudio.scrollIntoView(tag: String, overTag: String) {
        val keys = inputFor(window)
        val over = checkNotNull(automator.findOneByTestTag(overTag)?.centerOnScreen) { "no $overTag" }
        keys.mouseMove(over.x, over.y)
        // About 10 points a notch: a short window needs many notches to reach the Repeat section.
        repeat(120) {
            val node = automator.findOneByTestTag(tag)?.boundsOnScreen
            if (node != null && node.height > 4) {
                // One more notch so the field is not at the very edge.
                return
            }
            keys.mouseWheel(1)
            delay(60)
            automator.waitForIdle()
        }
        error("$tag never scrolled into view")
    }

    private fun bounds(tag: String): Rectangle = checkNotNull(qa.automator.findOneByTestTag(tag)?.boundsOnScreen) { "no $tag" }

    /** Saves the part of the window under [region], with a margin, as [name]. */
    private suspend fun QaStudio.crop(name: String, region: Rectangle) {
        val image = screenshot(window)
        val (origin, width) = runOnEdt {
            val layer = checkNotNull(findSkiaLayer(window)) { "no Compose surface in the window" }
            layer.locationOnScreen to layer.width
        }
        val scale = image.width.toDouble() / width
        val margin = 12
        val x = ((region.x - margin - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
        val y = ((region.y - margin - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
        val w = ((region.width + margin * 2) * scale).toInt().coerceIn(1, image.width - x)
        val h = ((region.height + margin * 2) * scale).toInt().coerceIn(1, image.height - y)
        val dir = System.getenv("CIACOLA_NUMERIC_EVIDENCE_DIR")?.let(::File) ?: evidenceDir
        dir.mkdirs()
        val file = File(dir, "$name.png")
        ImageIO.write(image.getSubimage(x, y, w, h), "png", file)
        println("NUMERIC_FIELD_EVIDENCE ${file.absolutePath}")
    }

    private fun QaStudio.repeatCount(): Int =
        ((store.document.slides.first().nodes.first { it.id == "pulse" }.builds.single() as Build.Emphasis).repeat as? BuildRepeat.Count)?.times ?: 1

    @Test
    fun durationTimesAndPhaseGridFieldsAreNamedSizedAndScrubbedForTheirRange(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "numeric-field-name-scrub", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)

            // Duration: a five-digit value and its unit fit.
            selectBuildOf("long", "ciacola-animate-section-track-timing")
            val duration = automator.waitForNode(tag = "ciacola-scrub-input-track-duration", timeout = 5.seconds)
            assertEquals("28350", duration.editableText ?: duration.text)
            assertEquals("Duration", duration.contentDescription, "the Duration field is named by its label")
            val durationBox = bounds("ciacola-scrub-box-track-duration")
            println("NUMERIC_FIELD duration box=$durationBox")
            assertTrue(durationBox.width >= 77, "the Duration box has room for `28350 ms`, was ${durationBox.width}")
            crop("duration-field", bounds("ciacola-animate-section-track-timing"))

            // Times: short, no suffix, label lined up with the checkboxes, and a slow scrub.
            selectBuildOf("pulse", "ciacola-animate-section-track-repeat")
            scrollIntoView("ciacola-track-repeat-auto-reverse", overTag = "ciacola-animate-section-track-effect")
            settle()
            val times = automator.waitForNode(tag = "ciacola-scrub-input-track-repeat-count", timeout = 5.seconds)
            assertEquals("Times", times.contentDescription)
            val timesBox = bounds("ciacola-scrub-box-track-repeat-count")
            val timesLabel = bounds("ciacola-scrub-label-track-repeat-count")
            val loopCheckbox = bounds("ciacola-track-repeat-loop")
            println("NUMERIC_FIELD times box=$timesBox label=$timesLabel checkbox=$loopCheckbox")
            assertTrue(timesBox.width <= 80, "the Times field is as wide as a short count needs, was ${timesBox.width}")
            assertTrue(abs(timesLabel.x - loopCheckbox.x) <= 1, "the Times label (${timesLabel.x}) starts where the checkboxes start (${loopCheckbox.x})")
            assertTrue(automator.findByText("×", true).none { node -> node.boundsOnScreen?.let { timesBox.intersects(it) } == true }, "no × suffix")
            crop("times-field", bounds("ciacola-animate-section-track-repeat"))

            assertEquals(3, repeatCount())
            val keys = inputFor(window)
            val start = checkNotNull(automator.findOneByTestTag("ciacola-scrub-label-track-repeat-count")?.centerOnScreen)
            keys.mouseMove(start.x, start.y)
            delay(40)
            keys.mousePress()
            delay(40)
            try {
                for (i in 1..12) {
                    keys.mouseMove(start.x + i * 5, start.y)
                    delay(18)
                }
            } finally {
                keys.mouseRelease()
            }
            settle()
            val scrubbed = repeatCount()
            println("NUMERIC_FIELD times scrub 60pt: 3 -> $scrubbed")
            assertTrue(scrubbed in 8..12, "a 60-point drag moves Times by about 60 / 8, from 3 to about 10, was $scrubbed")

            // Phase grid: named cells and right-aligned headers.
            onUi {
                controller.selectBeatHeader("s", 1)
                studioWorkspace.activeTab = StudioInspectorTab.Animate
            }
            settle()
            automator.waitForNode(tag = "ciacola-animate-section-beat-phases", timeout = 5.seconds)
            settle()
            for (phase in listOf("Exit", "Move", "Enter")) {
                val key = phase.lowercase()
                val delayCell = checkNotNull(automator.findOneByTestTag("ciacola-scrub-input-beat-phase-$key-delay"))
                val durationCell = checkNotNull(automator.findOneByTestTag("ciacola-scrub-input-beat-phase-$key-duration"))
                assertEquals("Delay, $phase", delayCell.contentDescription)
                assertEquals("Duration, $phase", durationCell.contentDescription)
            }
            val delayColumn = bounds("ciacola-scrub-box-beat-phase-exit-delay")
            // The header is the `Delay` text just above the column.
            val delayHeader = checkNotNull(
                automator.findByText("Delay", true)
                    .mapNotNull { it.boundsOnScreen }
                    .filter { it.y < delayColumn.y && it.x < delayColumn.x + delayColumn.width && it.x + it.width > delayColumn.x }
                    .maxByOrNull { it.y },
            ) { "no Delay header above the column" }
            println("NUMERIC_FIELD phase header=$delayHeader column=$delayColumn")
            val headerEnd = delayHeader.x + delayHeader.width
            val columnEnd = delayColumn.x + delayColumn.width
            assertTrue(headerEnd in (columnEnd - 14)..columnEnd, "the Delay header ($headerEnd) ends at its column's right edge ($columnEnd)")
            crop("phase-grid", bounds("ciacola-animate-section-beat-phases"))
        }
    }
}

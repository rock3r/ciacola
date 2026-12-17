@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.TimelineSurface
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Timeline bar drags in a real Studio window on the foundation sample deck, with real pointer and
 * key events.
 *
 * - Esc with the mouse button still down cancels the drag: the bar goes back, the rest of the drag
 *   changes nothing, and no undo step is added. Before the fix every later move was its own undo step.
 * - A "With previous" bar with its own delay stays under the pointer while the pointer holds still,
 *   and the drop keeps the position the drag showed, as one undo step. Before the fix it jumped
 *   between two positions.
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to save crops of the bar's row.
 */
class TimelineBarDragSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    /** Adds a pulse on the eyebrow that plays with the step's other builds after its own 200 ms delay. */
    private suspend fun QaStudio.setUp(): String {
        onUi {
            controller.addBuild(
                slideId = SLIDE,
                nodeId = NODE,
                build = Build.Emphasis(beat = 1, effect = "pulse", durationMs = 600, delayMs = DELAY_MS),
            )
        }
        settle()
        openTimeline()
        restOnBeat(0, 1)
        return trackRef().trackId
    }

    private fun QaStudio.trackRef(): DocumentTimelineTrackRef.SlideBuildTrack = controller.snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.slideId == SLIDE && it.nodeId == NODE && it.beatIndex == 1 }

    /** Screen points per millisecond on the docked timeline. */
    private fun QaStudio.pointsPerMs(): Double = controller.viewport.pxPerMs(TimelineSurface.Docked) / pixelScale(window)

    @Test
    fun escDuringABarDragPutsTheBarBackAndAddsNoUndoStep(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(deckId = "foundation", worker = "timeline-bar-escape")
        with(studio) {
            val trackId = setUp()
            val bar = checkNotNull(onScreen("ciacola-doc-track-bar-$trackId")) { "the bar is on screen" }
            val docBefore = store.document
            val undoBefore = store.undoHistoryLabels()
            val startBefore = trackRef().trackPlan.startMs
            val step = pointsPerMs() * 25
            val input = inputFor(window)
            val x = bar.x + bar.width / 2
            val y = bar.y + bar.height / 2
            input.mouseMove(x, y)
            delay(60)
            input.mousePress()
            delay(60)
            try {
                for (i in 1..8) {
                    input.mouseMove(x + (i * step).roundToInt(), y)
                    delay(20)
                }
                automator.waitForIdle()
                assertNotEquals(startBefore, trackRef().trackPlan.startMs, "the drag moves the bar")

                input.keyPress(KeyEvent.VK_ESCAPE)
                delay(30)
                input.keyRelease(KeyEvent.VK_ESCAPE)
                delay(80)
                automator.waitForIdle()
                val afterEsc = trackRef().trackPlan.startMs

                for (i in 9..20) {
                    input.mouseMove(x + (i * step).roundToInt(), y)
                    delay(20)
                }
                automator.waitForIdle()
                saveRowCrop(trackId, "escape-after-esc-still-dragging.png")
                println("BAR_ESCAPE start before=$startBefore after Esc and more drag=${trackRef().trackPlan.startMs} undo=${store.undoHistoryLabels().size - undoBefore.size}")
                assertEquals(startBefore, afterEsc, "Esc puts the bar back")
                assertEquals(startBefore, trackRef().trackPlan.startMs, "the drag after Esc moves nothing while the button is still down")
            } finally {
                input.mouseRelease()
            }
            settle()
            println("BAR_ESCAPE after release start=${trackRef().trackPlan.startMs} undo depth before=${undoBefore.size} after=${store.undoHistoryLabels().size}")
            assertEquals(startBefore, trackRef().trackPlan.startMs, "the rest of the drag changes nothing")
            assertEquals(docBefore, store.document, "the document is as it was before the drag")
            assertEquals(undoBefore, store.undoHistoryLabels(), "no undo step was added")
        }
    }

    @Test
    fun aDelayedWithPreviousBarStaysUnderThePointerAndTheDropKeepsIt(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(deckId = "foundation", worker = "timeline-bar-delayed")
        with(studio) {
            val trackId = setUp()
            val ref = trackRef()
            assertTrue(ref.isUnsequenced, "the pulse plays with the step's other builds")
            val bar = checkNotNull(onScreen("ciacola-doc-track-bar-$trackId")) { "the bar is on screen" }
            val startBefore = ref.trackPlan.startMs
            // The step's start: where the bar would sit with no delay of its own.
            val origin = startBefore - DELAY_MS
            val undoBefore = store.undoHistoryLabels()
            val k = pointsPerMs()
            val input = inputFor(window)
            val x = bar.x + bar.width / 2
            val y = bar.y + bar.height / 2
            // The pointer x for a bar start [relMs] after the step's start.
            fun pointerFor(relMs: Int) = x + ((relMs - DELAY_MS) * k).roundToInt()

            input.mouseMove(x, y)
            delay(60)
            input.mousePress()
            delay(60)
            val shown = mutableListOf<Int>()
            var beforeDrop = Int.MIN_VALUE
            try {
                // Past the step's start, so the bar stops there, then hold it there over several events.
                for (rel in listOf(150, 80, 20, -40, -60, -62, -60, -62, -60)) {
                    input.mouseMove(pointerFor(rel), y)
                    delay(30)
                    automator.waitForIdle()
                    if (rel < 0) shown += trackRef().trackPlan.startMs - origin
                }
                saveRowCrop(trackId, "delayed-held-at-step-start.png")
                // Then 40 ms on.
                input.mouseMove(pointerFor(40), y)
                delay(40)
                automator.waitForIdle()
                beforeDrop = trackRef().trackPlan.startMs - origin
                saveRowCrop(trackId, "delayed-before-drop.png")
            } finally {
                input.mouseRelease()
            }
            settle()
            val afterDrop = trackRef().trackPlan.startMs - origin
            saveRowCrop(trackId, "delayed-after-drop.png")
            println("BAR_DELAYED held starts=$shown before drop=$beforeDrop after drop=$afterDrop undo depth before=${undoBefore.size} after=${store.undoHistoryLabels().size}")
            assertTrue(shown.all { it == 0 }, "the bar stays at the step's start while the pointer holds still there: $shown")
            // The pointer aims at 40 ms; the timeline can scroll a little while the drag holds the bar at
            // the step's start, so only the side of the delay is checked, not the exact millisecond.
            assertTrue(beforeDrop in 1 until DELAY_MS, "the bar follows the pointer back off the step's start: $beforeDrop")
            assertEquals(beforeDrop, afterDrop, "the drop keeps the position the drag showed")
            assertEquals(undoBefore.size + 1, store.undoHistoryLabels().size, "the drag is one undo step")
        }
    }

    /** Saves the bar's row as the window shows it, when `CIACOLA_SPECTRE_CAPTURE_DIR` is set. */
    private suspend fun QaStudio.saveRowCrop(trackId: String, name: String) {
        val dir = captureDir ?: return
        val row = onScreen("ciacola-doc-track-row-$trackId") ?: onScreen("ciacola-doc-track-bar-$trackId") ?: return
        val image = screenshot()
        val (origin, layerWidth) = runOnEdt { checkNotNull(findSkiaLayer(window)).let { it.locationOnScreen to it.width } }
        val scale = image.width.toDouble() / layerWidth
        val area = Rectangle(row.x - origin.x - 8, row.y - origin.y - 24, row.width + 16, row.height + 48)
        val left = (area.x * scale).roundToInt().coerceIn(0, image.width - 1)
        val top = (area.y * scale).roundToInt().coerceIn(0, image.height - 1)
        val right = ((area.x + area.width) * scale).roundToInt().coerceIn(left + 1, image.width)
        val bottom = ((area.y + area.height) * scale).roundToInt().coerceIn(top + 1, image.height)
        val file = File(dir, name).also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("TIMELINE_BAR_DRAG_EVIDENCE ${file.absolutePath}")
    }

    /**
     * The screen bounds of the node tagged [tag]. It is looked up in the unmerged semantics tree,
     * where the tags of the bars inside a row stay visible.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    private suspend fun QaStudio.onScreen(tag: String): Rectangle? = runOnEdt {
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) node else node.children.firstNotNullOfOrNull(::find)
        val node = window.semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) } ?: return@runOnEdt null
        val r = node.boundsInWindow
        if (r.width <= 0f || r.height <= 0f) return@runOnEdt null
        val origin = checkNotNull(findSkiaLayer(window)).locationOnScreen
        val scale = pixelScale(window)
        Rectangle(
            origin.x + (r.left / scale).roundToInt(),
            origin.y + (r.top / scale).roundToInt(),
            (r.width / scale).roundToInt(),
            (r.height / scale).roundToInt(),
        )
    }

    private companion object {
        const val SLIDE = "beats"
        const val NODE = "s1:eyebrow"
        const val DELAY_MS = 200
    }
}

package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import java.awt.Point
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Real-window check of group drags on the timeline. Three bars are selected with real clicks: one
 * that starts on the click and two that play with it. Dragging one bar's body moves the two
 * with-previous bars by the same amount and leaves the click-started one in place. Dragging one
 * bar's right edge lengthens all three by the same amount. Each gesture is one undo step.
 */
class TimelineGroupDragSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun box(id: String, y: Double, color: String, build: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 200.0, y = y, w = 300.0, h = 160.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
        builds = listOf(build),
    )

    /** Step 1: "click" opens it, "with" and "late" play with it (the latter 300 ms later). */
    private val deck = DeckDocument(
        id = "timeline-group-drag-fixture",
        title = "Timeline group drag fixture",
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = List(2) { BeatSpec() },
                nodes = listOf(
                    box("click", 120.0, "#E0533D", Build.Enter(beat = 1, effect = "dissolve", durationMs = 800)),
                    box("with", 420.0, "#3D8BE0", Build.Enter(beat = 1, effect = "dissolve", durationMs = 1_000, delayMs = 200)),
                    box("late", 720.0, "#3DE07A", Build.Enter(beat = 1, effect = "dissolve", durationMs = 600, delayMs = 300)),
                ),
            ),
            SlideSpec(id = "s2"),
        ),
    )

    private val ids = listOf("click", "with", "late")

    private fun QaStudio.trackId(id: String): String = controller.snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.nodeId == id }.trackId

    private fun QaStudio.bar(id: String): TimelineBlockBar =
        controller.snapshot.snapshot.tracks.flatMap { it.blocks }.first { it.trackId == trackId(id) }

    private fun QaStudio.build(id: String): Build.Enter =
        store.document.slides[0].nodes.single { it.id == id }.builds.single() as Build.Enter

    /** Screen point on [id]'s bar at master time [timeMs], or [fromEndPx] points left of its right edge. */
    private suspend fun QaStudio.barPoint(id: String, timeMs: Int? = null, fromEndPx: Int? = null): Point {
        val ruler = automator.waitForNode(tag = "ciacola-doc-timeline-ruler", timeout = 5.seconds)
        val row = checkNotNull(automator.waitForNode(tag = "ciacola-doc-track-row-${trackId(id)}", timeout = 5.seconds).boundsOnScreen)
        val b = bar(id)
        val x = if (fromEndPx != null) {
            rulerPoint(ruler, b.startMs + b.durationMs).x - fromEndPx
        } else {
            rulerPoint(ruler, timeMs ?: (b.startMs + b.durationMs / 3)).x
        }
        return Point(x, row.y + row.height / 2)
    }

    @Test
    fun groupDragAndResizeApplyOneDeltaAndUndoInOneStep(): Unit = dev.sebastiano.spectre.testing.runSpectreTest(timeout = 240.seconds) {
        val studio = qa.launchStudio(
            timelineDocked = true,
            timelineExpanded = true,
            worker = "timeline-group-drag",
            documentFactory = { deck to deckSpecimens {} },
        )
        with(studio) {
            openTimeline()
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            val initial = store.document

            // Select the three bars with real clicks: a plain click, then two primary-modifier clicks.
            val primaryKey = if (System.getProperty("os.name").startsWith("Mac")) KeyEvent.VK_META else KeyEvent.VK_CONTROL
            awtClick(barPoint("click"))
            settle()
            awtClick(barPoint("with"), modifierKeys = listOf(primaryKey))
            settle()
            awtClick(barPoint("late"), modifierKeys = listOf(primaryKey))
            settle()
            assertEquals(ids.map { trackId(it) }.toSet(), controller.selectedTrackIds.toSet(), "three bars selected")
            assertEquals(initial, store.document, "selecting changes nothing")
            saveScreenshot("group-drag-1-selected.png")

            val starts = ids.associateWith { bar(it).startMs }
            val ends = ids.associateWith { bar(it).let { b -> b.startMs + b.durationMs } }

            val recording = record(name = "timeline-group-drag", fps = 30) {
                // 1. Drag the body of "with" to the right.
                val from = barPoint("with", timeMs = bar("with").let { it.startMs + it.durationMs / 2 })
                awtDrag(from = from, to = Point(from.x + 60, from.y), steps = 20, stepDelayMs = 24L)
                settle()
                assertFalse(store.hasOpenTransaction, "the drag committed")
                val moved = bar("with").startMs - starts.getValue("with")
                assertTrue(moved > 0, "the grabbed bar moved ($moved ms)")
                assertEquals(starts.getValue("late") + moved, bar("late").startMs, "late moved by the same delta")
                assertEquals(starts.getValue("click"), bar("click").startMs, "the click-started bar stayed")
                assertEquals(0, build("click").delayMs ?: 0, "the click-started build keeps its delay")
                assertEquals(ids.map { trackId(it) }.toSet(), controller.selectedTrackIds.toSet(), "the selection stays")
                saveScreenshot("group-drag-2-moved.png")

                onUi { store.undo() }
                settle()
                assertEquals(initial, store.document, "one undo reverts the drag")
                assertEquals(starts, ids.associateWith { bar(it).startMs })

                // 2. Drag the right edge of "late" to the right: every bar lengthens, the click-started one too.
                val edge = barPoint("late", fromEndPx = 3)
                awtDrag(from = edge, to = Point(edge.x + 50, edge.y), steps = 20, stepDelayMs = 24L)
                settle()
                assertFalse(store.hasOpenTransaction, "the resize committed")
                val grew = build("late").durationMs!! - 600
                assertTrue(grew > 0, "late got longer ($grew ms)")
                assertEquals(800 + grew, build("click").durationMs, "click lengthened by the same delta")
                assertEquals(1_000 + grew, build("with").durationMs, "with lengthened by the same delta")
                assertEquals(starts, ids.associateWith { bar(it).startMs }, "the starts stay")
                assertEquals(ends.mapValues { it.value + grew }, ids.associateWith { bar(it).let { b -> b.startMs + b.durationMs } })
                saveScreenshot("group-drag-3-resized.png")

                onUi { store.undo() }
                settle()
                assertEquals(initial, store.document, "one undo reverts the resize")
                settle()
            }
            assertTrue(recording.frameCount > 0, "recorded the gestures")
        }
    }
}

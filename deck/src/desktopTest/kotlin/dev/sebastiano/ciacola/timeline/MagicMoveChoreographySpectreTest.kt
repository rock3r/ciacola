package dev.sebastiano.ciacola.timeline

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.studio.MIN_STUDIO_INSPECTOR_WIDTH_DP
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import java.awt.Point
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Real-window check of per-element Magic Move choreography. Three coloured boxes travel from the
 * left to the right of the stage. Through real pointer and key events, the test gives one box a
 * delay, one a longer duration and one an arc, then steps, scrubs and plays the move. It reads each
 * box's drawn position from the window's pixels, and checks the saved document.
 */
class MagicMoveChoreographySpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private data class Box(val id: String, val color: Int, val centreY: Double)

    private val boxes = listOf(
        Box("one", 0xFF00FF, 400.0),
        Box("two", 0x00FF00, 660.0),
        Box("three", 0xFFFF00, 900.0),
    )
    private val startX = 180.0
    private val endX = 1740.0

    private fun node(box: Box, centreX: Double) = NodeSpec(
        id = box.id,
        frame = FrameSpec(x = centreX - 80.0, y = box.centreY - 60.0, w = 160.0, h = 120.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#%06X".format(box.color))),
    )

    private val deck = DeckDocument(
        id = "magic-move-choreography-fixture",
        title = "Magic Move choreography fixture",
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = boxes.map { node(it, startX) },
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear),
            ),
            SlideSpec(id = "s2", nodes = boxes.map { node(it, endX) }),
        ),
    )

    private fun QaStudio.moveRef(id: String) = controller.snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        .single { it.nodeId == id && it.trackPlan.kind == TrackKind.TransitionMove }

    private fun QaStudio.block(id: String): TimelineBlockBar =
        controller.snapshot.snapshot.tracks.flatMap { it.blocks }.first { it.trackId == moveRef(id).trackId }

    private val QaStudio.transition get() = store.document.slides[0].transition!!

    private suspend fun QaStudio.step(keyCode: Int, expected: Storyboard.Index) {
        // After a click on the ruler no element has the keyboard, so the key goes to the window.
        input.tap(keyCode)
        automator.waitUntil(description = "step to $expected (at ${animatic.presentedIndex})", timeout = 5.seconds) {
            animatic.presentedIndex == expected
        }
        settle()
    }

    /** Screen point on [id]'s move bar at master time [timeMs], or [fromEndPx] points left of its right edge. */
    private suspend fun QaStudio.barPoint(id: String, timeMs: Int? = null, fromEndPx: Int? = null): Point {
        val ruler = automator.waitForNode(tag = "ciacola-doc-timeline-ruler", timeout = 5.seconds)
        val row = checkNotNull(
            automator.waitForNode(tag = "ciacola-doc-track-row-${moveRef(id).trackId}", timeout = 5.seconds).boundsOnScreen,
        )
        val b = block(id)
        val x = if (fromEndPx != null) {
            rulerPoint(ruler, b.startMs + b.durationMs).x - fromEndPx
        } else {
            rulerPoint(ruler, timeMs ?: (b.startMs + b.durationMs / 3)).x
        }
        return Point(x, row.y + row.height / 2)
    }

    /** Clicks [id]'s move bar in the timeline and waits for its Magic Move section. */
    private suspend fun QaStudio.selectMoveBar(id: String) {
        awtClick(barPoint(id))
        settle()
        assertEquals(moveRef(id).trackId, (controller.selection as? DocumentTimelineSelection.Track)?.trackId, "selected $id")
        if (automator.findOneByTestTag("ciacola-animate-section-magic-move-element") == null) {
            onUi { studioWorkspace.activeTab = StudioInspectorTab.Animate }
            settle()
        }
        automator.waitForNode(tag = "ciacola-animate-section-magic-move-element", timeout = 5.seconds)
    }

    /** Types [value] into a Magic Move field and commits it with [commitKey]. */
    private suspend fun QaStudio.enter(field: String, value: String, commitKey: Int) {
        val node = automator.waitForNode(tag = "ciacola-scrub-input-$field", timeout = 5.seconds)
        automator.click(node)
        settle()
        withHeldKey(KeyEvent.VK_META) {
            input.keyPress(KeyEvent.VK_A)
            input.keyRelease(KeyEvent.VK_A)
        }
        settle()
        automator.typeText(value)
        automator.pressKey(commitKey)
        settle()
    }

    /**
     * The drawn centre of each box, in stage units, read from the window's pixels: the centroid of
     * the pixels in the box's colour inside the stage area.
     */
    private suspend fun QaStudio.drawnCentres(image: BufferedImage? = null): Map<String, Pair<Double, Double>?> {
        val img = image ?: screenshot(settleDelayMs = 80L)
        val stage = checkNotNull(automator.findOneByTestTag("ciacola-stage-selection-overlay")?.boundsOnScreen) { "stage bounds" }
        val content = window.contentPane.locationOnScreen
        val scale = img.width.toDouble() / window.contentPane.width
        val left = ((stage.x - content.x) * scale).toInt().coerceAtLeast(0)
        val top = ((stage.y - content.y) * scale).toInt().coerceAtLeast(0)
        val right = ((stage.x + stage.width - content.x) * scale).toInt().coerceAtMost(img.width)
        val bottom = ((stage.y + stage.height - content.y) * scale).toInt().coerceAtMost(img.height)
        val sx = deck.stage.width / (right - left).toDouble()
        val sy = deck.stage.height / (bottom - top).toDouble()
        return boxes.associate { box ->
            var n = 0L
            var x = 0.0
            var y = 0.0
            for (py in top until bottom) for (px in left until right) {
                val rgb = img.getRGB(px, py)
                if (close(rgb, box.color)) {
                    n++
                    x += px
                    y += py
                }
            }
            box.id to if (n < 50) null else ((x / n - left) * sx to (y / n - top) * sy)
        }
    }

    private fun close(rgb: Int, target: Int): Boolean {
        fun ch(v: Int, s: Int) = (v shr s) and 0xFF
        return (0..2).all { abs(ch(rgb, it * 8) - ch(target, it * 8)) < 48 }
    }

    private fun assertAt(expected: Pair<Double, Double>, actual: Pair<Double, Double>?, what: String, tolerance: Double = 30.0) {
        val a = assertNotNull(actual, "$what is visible")
        assertTrue(
            abs(a.first - expected.first) < tolerance && abs(a.second - expected.second) < tolerance,
            "$what: expected $expected, drawn at $a",
        )
    }

    /** Straight-line centre x for progress [p]. */
    private fun xAt(p: Double) = startX + (endX - startX) * p.coerceIn(0.0, 1.0)

    @Test
    fun delayDurationAndArcAreAuthoredSteppedScrubbedAndPlayed(): Unit = runSpectreChoreography()

    private fun runSpectreChoreography() = dev.sebastiano.spectre.testing.runSpectreTest(timeout = 240.seconds) {
        val studio = qa.launchStudio(
            timelineDocked = true,
            timelineExpanded = true,
            worker = "magic-move-choreography",
            documentFactory = { deck to deckSpecimens {} },
        )
        with(studio) {
            val ruler = openTimeline()
            capture("mm-choreo-01-start.png")

            // 1. Dragging a move bar's body writes that element's delay; one undo removes it.
            val from = barPoint("one", timeMs = block("one").let { it.startMs + it.durationMs / 2 })
            awtDrag(from = from, to = Point(from.x + 30, from.y), steps = 12)
            settle()
            val dragged = assertNotNull(transition.stagger?.manual?.get("one"), "The drag wrote a manual delay")
            assertTrue(dragged > 0, "one starts later ($dragged ms)")
            assertTrue(transition.elements.isEmpty(), "A delay is not an element override")
            assertTrue(!store.hasOpenTransaction, "The drag committed")
            onUi { store.undo() }
            settle()
            assertNull(transition.stagger?.manual?.get("one"), "One undo step removes the drag")

            // 2. Dragging the right edge of a move bar writes only that element's duration.
            val edge = barPoint("two", fromEndPx = 3)
            awtDrag(from = edge, to = Point(edge.x + 40, edge.y), steps = 12)
            settle()
            val resized = assertNotNull(transition.elements["two"]?.durationMs, "The edge drag wrote two's duration")
            assertTrue(resized > 1000, "two lasts longer ($resized ms)")
            assertEquals(1000, transition.durationMs, "The shared duration is untouched")
            onUi { store.undo() }
            settle()
            assertTrue(transition.elements.isEmpty(), "One undo step removes the resize")

            // 3. The Animate pane: a 300 ms delay for two, committed with Tab.
            selectMoveBar("two")
            assertTrue(
                automator.findOneByTestTag("ciacola-mm-element-partner") != null,
                "The pane names the element's partner",
            )
            enter("mm-element-delay", "300", KeyEvent.VK_TAB)
            assertEquals(300, transition.stagger?.manual?.get("two"), "Delay written to stagger.manual")
            capture("mm-choreo-02-delay.png")

            // 4. A 1600 ms duration for three, committed with Enter.
            selectMoveBar("three")
            enter("mm-element-duration", "1600", KeyEvent.VK_ENTER)
            assertEquals(1600, transition.elements["three"]?.durationMs, "Duration written to elements")
            assertEquals(1000, transition.durationMs)

            // 5. An upward arc for one, 200 units high. The stage shows the bent path while it is selected.
            selectMoveBar("one")
            automator.click(automator.waitForNode(tag = "ciacola-mm-element-path", timeout = 5.seconds))
            automator.waitUntil(description = "path menu open", timeout = 5.seconds) {
                automator.findByText("Arc up", exact = true).isNotEmpty()
            }
            automator.click(automator.findByText("Arc up", exact = true).last())
            settle()
            assertNotNull(transition.elements["one"]?.path, "Arc written as a path")
            enter("mm-element-arc-height", "200", KeyEvent.VK_TAB)
            // One cubic to the destination whose middle point sits 200 units above the straight line.
            val cubic = MotionPath.parse(assertNotNull(transition.elements["one"]?.path))!!
                .segments.filterIsInstance<MotionPath.Segment.Cubic>().single()
            assertEquals(endX - startX to 0.0, cubic.end.x to cubic.end.y)
            assertEquals(-200.0, (cubic.c1.y + cubic.c2.y) * 3 / 8, 0.5, "arc height")
            capture("mm-choreo-03-arc-selected.png")

            // 6. Step forward and back.
            automator.click(ruler)
            settle()
            restOnBeat(0, 0)
            assertAt(startX to 400.0, drawnCentres()["one"], "one at rest on slide 1")
            step(KeyEvent.VK_PAGE_DOWN, Storyboard.Index(1, 0))
            val landed = drawnCentres()
            for (box in boxes) assertAt(endX to box.centreY, landed[box.id], "${box.id} landed on slide 2")
            capture("mm-choreo-04-stepped-forward.png")
            step(KeyEvent.VK_PAGE_UP, Storyboard.Index(0, 0))
            val back = drawnCentres()
            for (box in boxes) assertAt(startX to box.centreY, back[box.id], "${box.id} back on slide 1")
            capture("mm-choreo-05-stepped-back.png")

            // 7. Scrub with the mouse into the move and check where each box is drawn.
            val moveStart = block("one").startMs
            suspend fun scrubTo(localMs: Int): Double {
                val y = rulerPoint(ruler, 0).y
                automator.swipe(
                    startX = rulerPoint(ruler, 20).x,
                    startY = y,
                    endX = rulerPoint(ruler, moveStart + localMs).x,
                    endY = y,
                    steps = 24,
                    duration = 480.milliseconds,
                )
                settle()
                selectMoveBar("one")
                return (controller.playheadMs - moveStart).toDouble()
            }

            val t1 = scrubTo(500)
            assertTrue(abs(t1 - 500) < 60, "Scrubbed near the arc's peak (t = $t1 ms)")
            val mid = drawnCentres()
            capture("mm-choreo-06-scrub-mid.png")
            assertAt(xAt(t1 / 1000) to 200.0, mid["one"], "one at the top of its arc", tolerance = 40.0)
            assertAt(xAt((t1 - 300) / 1000) to 660.0, mid["two"], "two, 300 ms late")
            assertAt(xAt(t1 / 1600) to 900.0, mid["three"], "three, on its 1600 ms move")

            val t2 = scrubTo(1300)
            val late = drawnCentres()
            capture("mm-choreo-07-scrub-late.png")
            assertAt(endX to 400.0, late["one"], "one has landed")
            assertAt(xAt((t2 - 300) / 1000) to 660.0, late["two"], "two near its end")
            assertAt(xAt(t2 / 1600) to 900.0, late["three"], "three still moving")

            // 8. Play the pathed move in real time: one rises along its arc, then lands.
            restOnBeat(0, 0)
            automator.click(ruler)
            restOnBeat(0, 0)
            input.tap(KeyEvent.VK_PAGE_DOWN)
            var highest = Double.MAX_VALUE
            var frames = 0
            val started = System.nanoTime()
            while (System.nanoTime() - started < 2_000_000_000L) {
                val frame = screenshot(settleDelayMs = 0L)
                val c = drawnCentres(frame)["one"]
                if (c != null) {
                    if (c.second < 300.0 && highest >= 300.0) {
                        javax.imageio.ImageIO.write(frame, "png", java.io.File(captureDir ?: qaRoot, "mm-choreo-08-playing-arc.png"))
                    }
                    highest = minOf(highest, c.second)
                }
                frames++
            }
            assertTrue(highest < 300.0, "one rose along its arc while playing (highest centre y = $highest over $frames frames)")
            automator.waitUntil(description = "landed on slide 2", timeout = 5.seconds) {
                animatic.presentedIndex == Storyboard.Index(1, 0)
            }
            settle()
            val played = drawnCentres()
            for (box in boxes) assertAt(endX to box.centreY, played[box.id], "${box.id} landed after playing")
            capture("mm-choreo-09-played.png")

            // 9. The saved document holds exactly the authored choreography.
            val saved = CanonicalJson.print(store.document)
            assertTrue("\"elements\"" in saved, "elements saved")
            val tr = store.document.slides[0].transition!!
            assertEquals(mapOf("two" to 300), tr.stagger?.manual)
            assertEquals(setOf("one", "three"), tr.elements.keys)
            assertEquals(1600, tr.elements["three"]?.durationMs)
            assertNull(tr.elements["three"]?.path)
            assertNull(tr.elements["one"]?.durationMs)
            assertEquals(1000, tr.durationMs)
        }
    }

    /** Picks [label] from the combo box tagged [tag]. */
    private suspend fun QaStudio.choose(tag: String, label: String) {
        automator.click(automator.waitForNode(tag = tag, timeout = 5.seconds))
        automator.waitUntil(description = "$label in the open menu", timeout = 5.seconds) {
            automator.findByText(label, exact = true).isNotEmpty()
        }
        automator.click(automator.findByText(label, exact = true).last())
        settle()
    }

    @Test
    fun magicMoveSectionFitsTheNarrowestInspector(): Unit = dev.sebastiano.spectre.testing.runSpectreTest(timeout = 120.seconds) {
        val studio = qa.launchStudio(
            timelineDocked = true,
            timelineExpanded = true,
            worker = "magic-move-narrow-inspector",
            documentFactory = { deck to deckSpecimens {} },
        )
        with(studio) {
            openTimeline()
            onUi { studioWorkspace.inspectorWidthDp = MIN_STUDIO_INSPECTOR_WIDTH_DP }
            settle()
            assertEquals(MIN_STUDIO_INSPECTOR_WIDTH_DP, onUi { studioWorkspace.effectiveInspectorWidthDp }, "inspector at its minimum")

            // The longest values each control can show: the longest easing name, an arc with its
            // height field, and the reset button that an override brings.
            selectMoveBar("one")
            choose("ciacola-mm-element-easing", "Keynote Magic Move")
            choose("ciacola-mm-element-path", "Arc down")
            assertEquals(Curve.Preset("keynote.magicMove"), transition.elements["one"]?.curve)
            automator.waitForNode(tag = "ciacola-scrub-input-mm-element-arc-height", timeout = 5.seconds)
            automator.waitForNode(tag = "ciacola-mm-element-reset", timeout = 5.seconds)
            settle()
            capture("mm-choreo-10-narrow-inspector.png")

            val pane = checkNotNull(automator.findOneByTestTag("ciacola-studio-unified-inspector")?.boundsOnScreen) { "inspector bounds" }
            val section = checkNotNull(
                automator.findOneByTestTag("ciacola-animate-section-magic-move-element")?.boundsOnScreen,
            ) { "section bounds" }
            assertTrue(section.x >= pane.x && section.x + section.width <= pane.x + pane.width, "section $section inside inspector $pane")

            val controls = mapOf(
                "ciacola-mm-element-partner" to 120,
                "ciacola-scrub-input-mm-element-delay" to 64,
                "ciacola-scrub-input-mm-element-duration" to 64,
                "ciacola-mm-element-easing" to 120,
                "ciacola-mm-element-path" to 120,
                "ciacola-scrub-input-mm-element-arc-height" to 64,
                "ciacola-mm-element-reset" to 40,
            )
            for ((tag, minWidth) in controls) {
                val b = checkNotNull(automator.findOneByTestTag(tag)?.boundsOnScreen) { "$tag is shown" }
                assertTrue(b.width >= minWidth, "$tag is at least $minWidth wide, was ${b.width}")
                assertTrue(
                    b.x >= section.x && b.x + b.width <= section.x + section.width,
                    "$tag $b is not clipped by the section $section",
                )
            }
            // Each row label ends before its control starts, so no label is covered.
            val rows = mapOf(
                "Delay" to "ciacola-scrub-input-mm-element-delay",
                "Duration" to "ciacola-scrub-input-mm-element-duration",
                "Easing" to "ciacola-mm-element-easing",
                "Path" to "ciacola-mm-element-path",
                "Arc height" to "ciacola-scrub-input-mm-element-arc-height",
            )
            for ((label, tag) in rows) {
                val control = checkNotNull(automator.findOneByTestTag(tag)?.boundsOnScreen)
                val text = automator.findByText(label, exact = true)
                    .mapNotNull { it.boundsOnScreen }
                    .single { abs((it.y + it.height / 2) - (control.y + control.height / 2)) < control.height }
                assertTrue(text.x >= section.x, "$label starts inside the section")
                assertTrue(text.x + text.width <= control.x, "$label $text ends before its control $control")
            }
        }
    }
}

package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.UnmatchedMotion
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import java.awt.Point
import java.awt.event.KeyEvent
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Real-window check of one unmatched Magic Move element's own motion. A shared box travels across
 * the stage, while two boxes that only the second slide has ("hook" and "twin") fade in with the
 * transition. Through real pointer and key events, the test selects hook's enter bar in the timeline,
 * gives it its own effect ("Move in") and a 500 ms delay in the Animate pane, then scrubs into the
 * transition and reads each box's drawn position from the window's pixels.
 */
class MagicMoveUnmatchedSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private data class Box(val id: String, val color: Int, val centreX: Double, val centreY: Double)

    private val shared = Box("shared", 0xFF00FF, 180.0, 200.0)
    private val hook = Box("hook", 0xFFFF00, 960.0, 560.0)
    private val twin = Box("twin", 0x00FFFF, 960.0, 860.0)
    private val boxes = listOf(shared, hook, twin)

    private fun node(box: Box, centreX: Double = box.centreX) = NodeSpec(
        id = box.id,
        frame = FrameSpec(x = centreX - 80.0, y = box.centreY - 60.0, w = 160.0, h = 120.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#%06X".format(box.color))),
    )

    private val deck = DeckDocument(
        id = "magic-move-unmatched-fixture",
        title = "Magic Move unmatched fixture",
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(node(shared)),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear),
            ),
            SlideSpec(id = "s2", nodes = listOf(node(shared, 1740.0), node(hook), node(twin))),
        ),
    )

    private fun QaStudio.enterRef(id: String) = controller.snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        .single { it.nodeId == id && it.trackPlan.kind == TrackKind.TransitionEnter }

    private fun QaStudio.block(id: String): TimelineBlockBar =
        controller.snapshot.snapshot.tracks.flatMap { it.blocks }.first { it.trackId == enterRef(id).trackId }

    private val QaStudio.hookNode get() = store.document.slides[1].nodes.single { it.id == hook.id }

    /** Clicks [id]'s enter bar in the timeline and waits for the unmatched element section. */
    private suspend fun QaStudio.selectEnterBar(id: String) {
        val ruler = automator.waitForNode(tag = "ciacola-doc-timeline-ruler", timeout = 5.seconds)
        val row = checkNotNull(
            automator.waitForNode(tag = "ciacola-doc-track-row-${enterRef(id).trackId}", timeout = 5.seconds).boundsOnScreen,
        )
        val b = block(id)
        awtClick(Point(rulerPoint(ruler, b.startMs + b.durationMs / 3).x, row.y + row.height / 2))
        settle()
        assertEquals(enterRef(id).trackId, (controller.selection as? DocumentTimelineSelection.Track)?.trackId, "selected $id")
        if (automator.findOneByTestTag("ciacola-animate-section-magic-move-unmatched") == null) {
            onUi { studioWorkspace.activeTab = StudioInspectorTab.Animate }
            settle()
        }
        automator.waitForNode(tag = "ciacola-animate-section-magic-move-unmatched", timeout = 5.seconds)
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

    /** Types [value] into a number field and commits it with [commitKey]. */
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

    /** Scrubs the ruler with the mouse to [localMs] into the transition; returns the local time reached. */
    private suspend fun QaStudio.scrubTo(localMs: Int): Int {
        val ruler = automator.waitForNode(tag = "ciacola-doc-timeline-ruler", timeout = 5.seconds)
        // twin follows the transition, so its bar starts where the transition does.
        val segmentStart = block(twin.id).startMs
        val y = rulerPoint(ruler, 0).y
        automator.swipe(
            startX = rulerPoint(ruler, 20).x,
            startY = y,
            endX = rulerPoint(ruler, segmentStart + localMs).x,
            endY = y,
            steps = 24,
            duration = 480.milliseconds,
        )
        settle()
        // As in the choreography test: selecting the bar again brings back the stage overlay the
        // pixels are measured in, without moving the playhead.
        selectEnterBar(hook.id)
        return controller.playheadMs - segmentStart
    }

    /** The drawn centre of each box in stage units, from the pixels of its colour inside the stage. */
    private suspend fun QaStudio.drawnCentres(): Map<String, Pair<Double, Double>?> {
        val img = screenshot(settleDelayMs = 80L)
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
                if (close(img.getRGB(px, py), box.color)) {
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

    private fun distance(box: Box, at: Pair<Double, Double>) = hypot(at.first - box.centreX, at.second - box.centreY)

    private fun assertAtRest(box: Box, at: Pair<Double, Double>?, what: String) {
        val a = assertNotNull(at, "$what: ${box.id} is visible")
        assertTrue(distance(box, a) < 30.0, "$what: ${box.id} at rest (${box.centreX}, ${box.centreY}), drawn at $a")
    }

    @Test
    fun anUnmatchedElementsOwnEffectAndDelayPlayMidTransition(): Unit = dev.sebastiano.spectre.testing.runSpectreTest(timeout = 240.seconds) {
        val studio = qa.launchStudio(
            timelineDocked = true,
            timelineExpanded = true,
            worker = "magic-move-unmatched",
            documentFactory = { deck to deckSpecimens {} },
        )
        with(studio) {
            openTimeline()

            // 1. Before any edit, hook fades in with the transition: in place, and done by 1000 ms.
            val before = scrubTo(1050)
            assertTrue(before >= 1000, "Scrubbed past the transition's end (t = $before ms)")
            assertAtRest(hook, drawnCentres()[hook.id], "Following the transition")

            // 2. Select hook's enter bar and give it its own effect and delay, through the pane.
            selectEnterBar(hook.id)
            assertTrue(
                automator.findOneByTestTag("ciacola-mm-unmatched-caption") != null,
                "The pane says the element has no partner",
            )
            choose("ciacola-mm-unmatched-effect", "Move in")
            assertEquals("moveIn", hookNode.magicMove?.enter?.effect, "Effect written to the node")
            enter("mm-unmatched-delay", "500", KeyEvent.VK_TAB)
            assertEquals(UnmatchedMotion(effect = "moveIn", delayMs = 500), hookNode.magicMove?.enter)
            assertNull(store.document.slides[1].nodes.single { it.id == twin.id }.magicMove, "twin is untouched")
            assertNull(store.document.slides[0].transition?.unmatchedEnter, "The transition's own effect is untouched")
            assertEquals(500, enterRef(hook.id).trackPlan.startMs)
            automator.waitForNode(tag = "ciacola-mm-unmatched-effect-modified-dot", timeout = 5.seconds)
            automator.waitForNode(tag = "ciacola-mm-unmatched-delay-modified-dot", timeout = 5.seconds)
            capture("mm-unmatched-01-inspector.png")

            // 3. Before its delay ends, hook is not yet in place; twin keeps the transition's fade.
            val early = scrubTo(300)
            assertTrue(abs(early - 300) < 60, "Scrubbed near 300 ms (t = $early ms)")
            val atEarly = drawnCentres()[hook.id]
            assertTrue(atEarly == null || distance(hook, atEarly) > 60.0, "hook waits out its delay: $atEarly")
            capture("mm-unmatched-02-before-delay.png")

            // 4. Where the transition alone would have finished, twin has landed and hook is still moving in.
            val mid = scrubTo(1000)
            assertTrue(abs(mid - 1000) < 60, "Scrubbed near 1000 ms (t = $mid ms)")
            val atMid = drawnCentres()
            capture("mm-unmatched-03-mid-move-in.png")
            assertAtRest(twin, atMid[twin.id], "Transition timing")
            val hookMid = assertNotNull(atMid[hook.id], "hook is on stage halfway through its own move")
            assertTrue(distance(hook, hookMid) > 40.0, "hook is still moving in: drawn at $hookMid")
            assertTrue(abs(hookMid.second - hook.centreY) < 30.0, "Move in travels sideways: drawn at $hookMid")

            // 5. Its own move ends 500 ms after the transition's: hook lands in place.
            val end = scrubTo(1550)
            assertTrue(end >= 1500, "Scrubbed past hook's end (t = $end ms)")
            val landed = drawnCentres()
            for (box in listOf(hook, twin)) assertAtRest(box, landed[box.id], "Landed")
            assertAtRest(Box(shared.id, shared.color, 1740.0, shared.centreY), landed[shared.id], "Landed")
            capture("mm-unmatched-04-landed.png")
        }
    }
}

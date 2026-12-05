package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.document.render.documentTextBaselineMeasurer
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.KeyEvent
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Smart guides under a real hand: in a Studio window in Edit mode, synthetic mouse drags snap a node to a neighbour's
 * edge and to the slide centre, show the guide while the button is down and clear it on release, snap two text nodes
 * of different sizes by baseline, and resize a node to another node's width. Holding ⌘ turns snapping off, and an
 * arrow nudge never snaps.
 */
class StageSmartGuidesSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun rect(id: String, x: Double, y: Double, w: Double, h: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = y, w = w, h = h),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#4B5563")),
    )

    private fun fixture(): DeckDocument = DeckDocument(
        id = "smart-guides-fixture",
        title = "Smart Guides Fixture",
        slides = listOf(
            SlideSpec(
                id = "guides",
                title = "Guides",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    rect("box", 200.0, 200.0, 240.0, 120.0),
                    rect("anchor", 700.0, 600.0, 200.0, 150.0),
                    rect("wide", 1300.0, 420.0, 400.0, 100.0),
                    rect("sizer", 100.0, 980.0, 250.0, 60.0),
                    // The heading draws at 1.25x about its centre, so its rendered baseline is not its layout baseline.
                    NodeSpec(
                        id = "heading",
                        frame = FrameSpec(x = 1000.0, y = 760.0, w = 700.0, h = 140.0),
                        scale = ScaleValue.Uniform(1.25),
                        text = TextPayload(value = RichTextValue.Plain("Heading"), size = 96.0),
                    ),
                    NodeSpec(
                        id = "body",
                        frame = FrameSpec(x = 200.0, y = 640.0, w = 400.0, h = 60.0),
                        text = TextPayload(value = RichTextValue.Plain("Body copy"), size = 40.0),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun handDragsSnapToGuidesAndModifiersTurnSnappingOff(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "smart-guides", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            // The QA harness does not wire the app's font catalog, so give the inspector the stage's baseline measurer.
            onUi { elementController.textBaselineMeasurer = documentTextBaselineMeasurer(store.document, null) }
            settle()

            // Keys go to the Studio window, which this accessory app never makes the OS key window.
            val keys = inputFor(window)
            val stage: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-direct-edit", timeout = 10.seconds).boundsOnScreen)
            val unitsPerPoint = 1920.0 / stage.width
            fun at(x: Double, y: Double) = Point(stage.x + (x / unitsPerPoint).roundToInt(), stage.y + (y / unitsPerPoint).roundToInt())
            fun frame(id: String): FrameSpec = store.document.slides.first().nodes.first { it.id == id }.frame!!
            fun guidesShown() = automator.findOneByTestTag("ciacola-doc-stage-snap-guides") != null
            suspend fun awaitGuides(description: String) =
                automator.waitUntil(description = description, timeout = 3.seconds) { guidesShown() }

            // Presses at [from], moves to [to] in human-sized steps, runs [whileDown] with the button held, then releases.
            // An optional [via] point is visited on the way, so a short final move still clears the touch slop.
            suspend fun handDrag(from: Point, to: Point, via: Point? = null, heldKey: Int? = null, whileDown: suspend () -> Unit = {}) {
                keys.mouseMove(from.x, from.y)
                delay(40)
                keys.mousePress()
                delay(40)
                var keyDown = false
                try {
                    val steps = 14
                    for ((a, b) in listOfNotNull(from to (via ?: to), via?.let { it to to })) {
                        for (i in 1..steps) {
                            keys.mouseMove(a.x + (b.x - a.x) * i / steps, a.y + (b.y - a.y) * i / steps)
                            delay(18)
                        }
                        // Like a hand, press the held key once the drag is under way.
                        if (heldKey != null && !keyDown) {
                            settle()
                            keys.keyPress(heldKey)
                            keyDown = true
                            delay(40)
                        }
                    }
                    delay(80)
                    settle()
                    // One line per drag, so a dropped gesture in a failed run shows which drag it was.
                    println(
                        "SMART_GUIDES_DRAG from=$from to=$to moving=${elementController.dragPreviewNodeId} " +
                            "resizing=${elementController.resizePreviewNodeId} selected=${elementController.selectedNodeIds}",
                    )
                    whileDown()
                } finally {
                    keys.mouseRelease()
                    if (keyDown) keys.keyRelease(heldKey!!)
                }
                settle()
                // Leave more than a double-click interval before the next press.
                delay(600)
            }

            // 1. A neighbour's edge: the box's left edge (200) is dragged to about 701.5 and lands on the anchor's 700.
            assertNull(automator.findOneByTestTag("ciacola-doc-stage-snap-guides"))
            handDrag(from = at(320.0, 260.0), to = at(320.0 + 501.5, 260.0)) {
                awaitGuides("the alignment guide shows while the button is down")
                val shot = saveScreenshot("smart-guides-mid-drag-edge")
                println("SMART_GUIDES_EVIDENCE ${shot.absolutePath}")
            }
            assertTrue(!guidesShown(), "the guide clears on release")
            assertEquals(700.0, frame("box").x, "the box's left edge snaps to the anchor's left edge")
            assertEquals(200.0, frame("box").y)

            // 2. The slide centre: the box's centre (820) is dragged to about 961.5 and lands on 960.
            handDrag(from = at(820.0, 260.0), to = at(820.0 + 141.5, 260.0)) {
                awaitGuides("a guide shows while the button is down")
                println("SMART_GUIDES_EVIDENCE ${saveScreenshot("smart-guides-mid-drag-centre").absolutePath}")
            }
            assertEquals(840.0, frame("box").x, "the box's centre snaps to the slide centre")

            // Give the stage the keyboard, as a click does in the app, so the held ⌘ and the arrow reach it.
            onUi { studioWorkspace.onRestoreStageFocus?.invoke() }
            automator.waitUntil(description = "the stage has the keyboard", timeout = 5.seconds) { review.stageHasFocus }

            // 3. ⌘ held: the box's left edge goes about 6 units right of the anchor's centre (800) and stays there.
            // The hand first swings well past the touch slop, so the drag starts, then settles 34 units left of the press.
            val cmdFrom = at(1000.0, 290.0)
            val cmdTo = at(1000.0 - 34.0, 290.0)
            val rawDx = (cmdTo.x - cmdFrom.x) * unitsPerPoint
            handDrag(from = cmdFrom, to = cmdTo, via = at(1000.0 - 200.0, 290.0), heldKey = KeyEvent.VK_META) {
                assertTrue(elementController.dragPreviewNodeId == "box", "the ⌘ drag is moving the box")
                assertTrue(!guidesShown(), "no guide while ⌘ is held")
            }
            val cmdX = frame("box").x!!
            assertTrue(abs(cmdX - (840.0 + rawDx)) <= 1.0, "⌘ drag follows the pointer exactly (x=$cmdX, raw=${840.0 + rawDx})")
            assertNotEquals(800.0, cmdX, "⌘ drag does not snap to the anchor's centre")

            // 4. An arrow nudge moves one unit and never snaps, even within reach of the anchor's centre.
            assertEquals(setOf("box"), elementController.selectedNodeIds)
            keys.keyPress(KeyEvent.VK_LEFT)
            keys.keyRelease(KeyEvent.VK_LEFT)
            settle()
            assertEquals(cmdX - 1.0, frame("box").x!!, 0.001, "← nudges one unit without snapping")

            // 5. Baselines: the body's first baseline lands on the heading's rendered first baseline, not its top.
            val measurer = documentTextBaselineMeasurer(store.document, null)
            val headingNode = store.document.slides.first().nodes.first { it.id == "heading" }
            val bodyNode = store.document.slides.first().nodes.first { it.id == "body" }
            val headingLayout = assertNotNull(measurer.baselinesAt(headingNode.text!!, 700.0)).first
            val headingBaseline = 760.0 + 70.0 + (headingLayout - 70.0) * 1.25
            val bodyBaseline = assertNotNull(measurer.baselinesAt(bodyNode.text!!, 400.0)).first
            val bodyTarget = headingBaseline - bodyBaseline
            handDrag(from = at(400.0, 670.0), to = at(400.0, 670.0 + (bodyTarget - 640.0) + 1.5)) {
                awaitGuides("a guide shows while the button is down")
                println("SMART_GUIDES_EVIDENCE ${saveScreenshot("smart-guides-mid-drag-baseline").absolutePath}")
            }
            assertEquals(bodyTarget, frame("body").y!!, 0.5, "the body's baseline snaps to the heading's rendered baseline")
            assertNotEquals(760.0, frame("body").y, "the tops do not align")
            assertEquals(200.0, frame("body").x)

            // 6. Size match: the sizer's right handle goes from 350 to about 501.5 and lands on the 400-unit width.
            awtClick(at(225.0, 1010.0))
            settle()
            assertEquals(setOf("sizer"), elementController.selectedNodeIds)
            val handle = automator.waitForNode(tag = "ciacola-stage-resize-handle-sizer-E", timeout = 5.seconds).centerOnScreen
            handDrag(from = handle, to = Point(handle.x + (151.5 / unitsPerPoint).roundToInt(), handle.y)) {
                awaitGuides("a guide shows while the button is down")
                assertNotNull(automator.findOneByTestTag("ciacola-stage-size-match-label"), "the matched size label shows")
                println("SMART_GUIDES_EVIDENCE ${saveScreenshot("smart-guides-mid-resize-width").absolutePath}")
            }
            assertTrue(!guidesShown())
            assertEquals(400.0, frame("sizer").w, "the sizer's width matches the wide box")
            assertEquals(100.0, frame("sizer").x)
        }
    }
}

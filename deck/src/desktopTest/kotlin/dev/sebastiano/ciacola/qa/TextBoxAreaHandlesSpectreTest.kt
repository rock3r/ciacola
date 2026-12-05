package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.inspector.StageOutlineStyle
import dev.sebastiano.ciacola.inspector.stageOutlineStyleFor
import dev.sebastiano.ciacola.inspector.visibleAlphaOf
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.KeyEvent
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Text box and text area handles under a real hand, in a Studio window in Edit mode:
 * - a text box shows only its E and W handles, and dragging one rewraps the text and keeps no height;
 * - a text area shows all eight handles;
 * - pressing ⌥ in the middle of a drag switches to a resize around the centre at once;
 * - the `W × H` readout shows only while the button is down;
 * - a selected node that draws nothing at the playhead gets the "not visible now" outline.
 */
class TextBoxAreaHandlesSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val longCopy = "Text boxes grow with their copy and rewrap when you change their width"

    private fun fixture(): DeckDocument = DeckDocument(
        id = "text-handles-fixture",
        title = "Text Handles Fixture",
        slides = listOf(
            SlideSpec(
                id = "handles",
                title = "Handles",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "boxy",
                        frame = FrameSpec(x = 200.0, y = 150.0, w = 640.0),
                        text = TextPayload(value = RichTextValue.Plain(longCopy), size = 44.0, layout = TextLayouts.BOX),
                    ),
                    NodeSpec(
                        id = "area",
                        frame = FrameSpec(x = 1000.0, y = 500.0, w = 600.0, h = 300.0),
                        text = TextPayload(value = RichTextValue.Plain("A text area"), size = 44.0, layout = TextLayouts.AREA),
                    ),
                    NodeSpec(
                        id = "ghost",
                        frame = FrameSpec(x = 200.0, y = 760.0, w = 260.0, h = 140.0),
                        opacity = 0.0,
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#4B5563")),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun textBoxAndAreaHandlesResizeUnderAHand(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "text-handles", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            settle()

            val keys = inputFor(window)
            val stage: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-direct-edit", timeout = 10.seconds).boundsOnScreen)
            val unitsPerPoint = 1920.0 / stage.width
            fun at(x: Double, y: Double) = Point(stage.x + (x / unitsPerPoint).roundToInt(), stage.y + (y / unitsPerPoint).roundToInt())
            fun node(id: String): NodeSpec = store.document.slides.first().nodes.first { it.id == id }
            fun handleTag(id: String, handle: String) = "ciacola-stage-resize-handle-$id-$handle"
            fun hasHandle(id: String, handle: String) = automator.findOneByTestTag(handleTag(id, handle)) != null
            fun readoutShown() = automator.findOneByTestTag("ciacola-stage-dimension-pill") != null
            fun renderedHeightUnits(id: String): Double =
                // A selected node's box carries the handles tag, which takes the place of its node tag.
                checkNotNull(
                    (automator.findOneByTestTag("ciacola-doc-stage-handles-$id") ?: automator.findOneByTestTag("ciacola-doc-stage-node-$id"))
                        ?.boundsOnScreen,
                ).height * unitsPerPoint
            fun point(handle: Point, dxUnits: Double) = Point(handle.x + (dxUnits / unitsPerPoint).roundToInt(), handle.y)

            // Presses at [from], moves through [via] to [to] in human-sized steps, and releases. [heldKey] goes
            // down once the hand reaches [via], so the drag changes mode in the middle. [beforeKey] and
            // [whileDown] run with the button held, before the key goes down and before the release.
            suspend fun handDrag(
                from: Point,
                to: Point,
                via: Point? = null,
                heldKey: Int? = null,
                beforeKey: suspend () -> Unit = {},
                whileDown: suspend () -> Unit = {},
            ) {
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
                        if (heldKey != null && !keyDown) {
                            settle()
                            beforeKey()
                            keys.keyPress(heldKey)
                            keyDown = true
                            delay(40)
                        }
                    }
                    delay(80)
                    settle()
                    println(
                        "TEXT_HANDLES_DRAG from=$from to=$to resizing=${elementController.resizePreviewNodeId} " +
                            "preview=${elementController.resizePreviewFrame} selected=${elementController.selectedNodeIds}",
                    )
                    whileDown()
                } finally {
                    keys.mouseRelease()
                    if (keyDown) keys.keyRelease(heldKey!!)
                }
                settle()
                delay(600)
            }

            // 1. A text box: only the E and W handles, and the E handle rewraps the copy and keeps no height.
            awtClick(at(260.0, 175.0))
            settle()
            assertEquals(setOf("boxy"), elementController.selectedNodeIds)
            automator.waitForNode(tag = handleTag("boxy", "E"), timeout = 5.seconds)
            assertTrue(hasHandle("boxy", "W"), "a text box has a W handle")
            for (h in listOf("N", "S", "NE", "NW", "SE", "SW")) assertTrue(!hasHandle("boxy", h), "a text box has no $h handle")
            println("TEXT_HANDLES_EVIDENCE ${saveScreenshot("text-handles-box-selected").absolutePath}")

            val heightBefore = renderedHeightUnits("boxy")
            val boxE = automator.waitForNode(tag = handleTag("boxy", "E"), timeout = 5.seconds).centerOnScreen
            assertTrue(!readoutShown(), "no readout before the drag")
            handDrag(from = boxE, to = point(boxE, -300.0)) {
                assertEquals("boxy", elementController.resizePreviewNodeId, "the hand is resizing the box")
                automator.waitUntil(description = "the W × H readout shows while the button is down", timeout = 3.seconds) { readoutShown() }
                println("TEXT_HANDLES_EVIDENCE ${saveScreenshot("text-handles-box-mid-resize").absolutePath}")
            }
            assertTrue(!readoutShown(), "the readout clears on release")
            val boxy = node("boxy")
            assertTrue(abs(boxy.frame!!.w!! - 340.0) <= 8.0, "the box is about 300 units narrower (w=${boxy.frame!!.w})")
            assertEquals(200.0, boxy.frame!!.x, "the W edge stays put")
            assertNull(boxy.frame!!.h, "a text box keeps no height")
            assertEquals(TextLayouts.BOX, boxy.text?.layout)
            val heightAfter = renderedHeightUnits("boxy")
            assertTrue(heightAfter > heightBefore + 40.0, "the copy rewraps onto more lines ($heightBefore -> $heightAfter)")
            println("TEXT_HANDLES_EVIDENCE ${saveScreenshot("text-handles-box-rewrapped").absolutePath}")

            // 2. A text area: all eight handles.
            awtClick(at(1300.0, 700.0))
            settle()
            assertEquals(setOf("area"), elementController.selectedNodeIds)
            automator.waitForNode(tag = handleTag("area", "E"), timeout = 5.seconds)
            for (h in listOf("N", "S", "E", "W", "NE", "NW", "SE", "SW")) assertTrue(hasHandle("area", h), "a text area has a $h handle")

            // Give the stage the keyboard, as a click does in the app, so the held ⌥ reaches it.
            onUi { studioWorkspace.onRestoreStageFocus?.invoke() }
            automator.waitUntil(description = "the stage has the keyboard", timeout = 5.seconds) { review.stageHasFocus }

            // 3. ⌥ pressed mid-drag: the first leg moves only the E edge, then the resize goes around the centre.
            val areaE = automator.waitForNode(tag = handleTag("area", "E"), timeout = 5.seconds).centerOnScreen
            var oneSidedX: Double? = null
            handDrag(
                from = areaE,
                via = point(areaE, 60.0),
                to = point(areaE, 120.0),
                heldKey = KeyEvent.VK_ALT,
                beforeKey = { oneSidedX = elementController.resizePreviewFrame?.x },
            ) {
                val preview = assertNotNull(elementController.resizePreviewFrame)
                assertTrue((preview.x ?: 1000.0) < 1000.0 - 60.0, "with ⌥ down the W edge moves too (x=${preview.x})")
                println("TEXT_HANDLES_EVIDENCE ${saveScreenshot("text-handles-area-symmetric").absolutePath}")
            }
            assertEquals(1000.0, oneSidedX ?: 1000.0, 0.5, "before ⌥ the W edge stays put")
            val area = node("area").frame!!
            assertEquals(1300.0, area.x!! + area.w!! / 2.0, 1.0, "the area keeps its centre (x=${area.x}, w=${area.w})")
            assertTrue(abs(area.w!! - 840.0) <= 6.0, "the area grows by about 120 units on each side (w=${area.w})")
            assertEquals(300.0, area.h, "an E handle leaves the height alone")

            // 4. A node that draws nothing at the playhead keeps a "not visible now" outline.
            onUi { elementController.selectNode("ghost") }
            settle()
            val ghostStyle = onUi {
                val registry = checkNotNull(stageInspectionRegistry)
                stageOutlineStyleFor(registry.visibleAlphaOf("ghost"))
            }
            assertEquals(StageOutlineStyle.NotVisibleNow, ghostStyle)
            assertNotNull(automator.findOneByTestTag("ciacola-doc-stage-selection-outline"), "the outline still draws")
            println("TEXT_HANDLES_EVIDENCE ${saveScreenshot("text-handles-not-visible-outline").absolutePath}")
        }
    }
}

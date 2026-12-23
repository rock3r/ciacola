package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * In a real Studio window, an element inside a scaled or a rotated container stays under the pointer: the slide draws
 * it moved by what the hand moved, both while the button is down and after the drop. The element's own colour is
 * looked up in the window's picture, so this checks what the slide draws and not only the saved frame.
 */
class ContainerChildDragSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun container(id: String, x: Double, y: Double, fill: String, scale: Double?, rotation: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = y, w = 400.0, h = 200.0),
        origin = Vec2(0.0, 0.0),
        scale = scale?.let { ScaleValue.Uniform(it) },
        rotation = rotation,
        stack = ContainerPayload(
            children = listOf(
                NodeSpec(
                    id = "$id-child",
                    frame = FrameSpec(x = 60.0, y = 60.0, w = 120.0, h = 60.0),
                    shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(fill)),
                ),
            ),
        ),
    )

    private fun fixture() = DeckDocument(
        id = "container-drag-fixture",
        title = "Container Drag Fixture",
        slides = listOf(
            SlideSpec(
                id = "containers",
                title = "Containers",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    container("scaled", 120.0, 120.0, "#00FF00", scale = 2.0, rotation = 0.0),
                    container("turned", 1500.0, 300.0, "#FFFF00", scale = null, rotation = 90.0),
                ),
            ),
        ),
    )

    @Test
    fun aChildOfAScaledOrRotatedContainerStaysUnderThePointer(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "container-drag", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            settle()
            val input = inputFor(window)
            val stage: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-direct-edit", timeout = 10.seconds).boundsOnScreen)
            val unitsPerPoint = 1920.0 / stage.width

            suspend fun drawnAt(name: String, green: Boolean): Point {
                val picture = saveScreenshot(name)
                println("CONTAINER_DRAG_EVIDENCE ${picture.absolutePath}")
                return centreOf(picture, stage, green)
            }

            for ((id, green) in listOf("scaled-child" to true, "turned-child" to false)) {
                val before = drawnAt("container-drag-$id-before", green)
                val moved = Point((150 / unitsPerPoint).roundToInt(), (90 / unitsPerPoint).roundToInt())
                val to = Point(before.x + moved.x, before.y + moved.y)
                // One click first: a press on an unselected child may pick its container.
                awtClick(before)
                delay(600)
                // Give the stage the keyboard, as a click does in the app, so the held ⌘ reaches it.
                onUi {
                    elementController.selectNode(id)
                    studioWorkspace.onRestoreStageFocus?.invoke()
                }
                automator.waitUntil(description = "the stage has the keyboard", timeout = 5.seconds) { review.stageHasFocus }
                settle()
                input.mouseMove(before.x, before.y)
                delay(40)
                input.mousePress()
                try {
                    for (step in 1..14) {
                        input.mouseMove(before.x + moved.x * step / 14, before.y + moved.y * step / 14)
                        delay(18)
                    }
                    // ⌘ turns snapping off, so the element goes exactly where the hand does.
                    input.keyPress(KeyEvent.VK_META)
                    delay(40)
                    input.mouseMove(to.x + 1, to.y)
                    delay(18)
                    input.mouseMove(to.x, to.y)
                    delay(80)
                    settle()
                    assertEquals(id, elementController.dragPreviewNodeId, "the drag moves the child")
                    assertNull(automator.findOneByTestTag("ciacola-doc-stage-snap-guides"), "no snapping while ⌘ is held")
                    assertNear(to, drawnAt("container-drag-$id-held", green), "$id while the button is down")
                } finally {
                    input.mouseRelease()
                    input.keyRelease(KeyEvent.VK_META)
                }
                settle()
                delay(600)
                assertNear(to, drawnAt("container-drag-$id-dropped", green), "$id after the drop")
            }
        }
    }

    private fun assertNear(expected: Point, actual: Point, what: String) {
        println("CONTAINER_DRAG $what expected=$expected actual=$actual")
        assertTrue(abs(expected.x - actual.x) <= 3 && abs(expected.y - actual.y) <= 3, "$what: expected $expected but was $actual")
    }

    /** The centre, on screen, of the pure green or pure yellow area inside [stage] in a picture of the whole window. */
    private fun QaStudio.centreOf(picture: File, stage: Rectangle, green: Boolean): Point {
        val image: BufferedImage = ImageIO.read(picture)
        val scale = image.width.toDouble() / window.width
        val origin = window.locationOnScreen
        val xs = mutableListOf<Int>()
        val ys = mutableListOf<Int>()
        for (y in ((stage.y - origin.y) * scale).toInt() until ((stage.y - origin.y + stage.height) * scale).toInt()) {
            for (x in ((stage.x - origin.x) * scale).toInt() until ((stage.x - origin.x + stage.width) * scale).toInt()) {
                val rgb = image.getRGB(x, y)
                val red = rgb shr 16 and 0xFF
                if ((rgb shr 8 and 0xFF) > 215 && (rgb and 0xFF) < 120 && (if (green) red < 130 else red > 215)) {
                    xs.add(x)
                    ys.add(y)
                }
            }
        }
        assertTrue(xs.size > 100, "the element is drawn on the stage")
        return Point(origin.x + ((xs.min() + xs.max()) / 2.0 / scale).roundToInt(), origin.y + ((ys.min() + ys.max()) / 2.0 / scale).roundToInt())
    }
}

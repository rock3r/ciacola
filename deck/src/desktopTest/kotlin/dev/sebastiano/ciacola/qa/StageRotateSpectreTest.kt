package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Rotation on the stage of the sample `foundation` deck, in a Studio window under a real hand:
 * - typing an angle into the Design pane's rotation field turns a text element and a card, and
 *   their selection frames grow to the turned bounds;
 * - `⌘`-dragging a selection handle of a text element turns it about its centre as one
 *   "Edit rotation" undo step, the stage pixels change, and the rotation field shows the new angle.
 */
class StageRotateSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun rotationFieldAndCommandDragTurnElementsOnTheStage(): Unit = runSpectreTest(timeout = 240.seconds) {
        val studio = qa.launchStudio(worker = "stage-rotate", deckId = "foundation", windowSize = DpSize(1440.dp, 940.dp))
        with(studio) {
            // "Shared Move": an eyebrow text and the shared card (a filled surface).
            restOnBeat(sceneIndex = 1, frameIndex = 0)
            settle()

            val stage: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-direct-edit", timeout = 10.seconds).boundsOnScreen)
            val unitsPerPoint = 1920.0 / stage.width
            fun at(x: Double, y: Double) = Point(stage.x + (x / unitsPerPoint).roundToInt(), stage.y + (y / unitsPerPoint).roundToInt())
            fun node(id: String): NodeSpec = store.document.slides[1].nodes.first { it.id == id }
            fun selectionBox(id: String): Rectangle? = automator.findOneByTestTag("ciacola-doc-stage-handles-$id")?.boundsOnScreen
            fun fieldText(): String? = automator.findOneByTestTag("ciacola-scrub-input-ciacola-doc-rotation")?.let { it.editableText ?: it.text }
            val keys = inputFor(window)

            suspend fun stagePixels(): BufferedImage {
                val image = screenshot()
                val (origin, width) = runOnEdt {
                    val layer = checkNotNull(findSkiaLayer(window)) { "no Compose surface in the window" }
                    layer.locationOnScreen to layer.width
                }
                val scale = image.width.toDouble() / width
                return image.getSubimage(
                    ((stage.x - origin.x) * scale).toInt(),
                    ((stage.y - origin.y) * scale).toInt(),
                    (stage.width * scale).toInt().coerceAtMost(image.width - ((stage.x - origin.x) * scale).toInt()),
                    (stage.height * scale).toInt().coerceAtMost(image.height - ((stage.y - origin.y) * scale).toInt()),
                )
            }
            fun changedFraction(a: BufferedImage, b: BufferedImage): Double {
                var changed = 0
                var total = 0
                for (y in 0 until minOf(a.height, b.height) step 2) for (x in 0 until minOf(a.width, b.width) step 2) {
                    total++
                    if ((a.getRGB(x, y) and 0xFFFFFF) != (b.getRGB(x, y) and 0xFFFFFF)) changed++
                }
                return changed.toDouble() / total
            }

            suspend fun typeRotation(digits: String) {
                val input = automator.waitForNode(tag = "ciacola-scrub-input-ciacola-doc-rotation", timeout = 5.seconds)
                automator.click(input)
                automator.waitUntil(description = "the rotation field holds the keyboard", timeout = 5.seconds) {
                    automator.findOneByTestTag("ciacola-scrub-input-ciacola-doc-rotation")?.isFocused == true
                }
                keys.keyPress(KeyEvent.VK_META)
                keys.tap(KeyEvent.VK_A)
                keys.keyRelease(KeyEvent.VK_META)
                delay(40)
                for (c in digits) {
                    keys.tap(KeyEvent.VK_0 + (c - '0'))
                    delay(40)
                }
                keys.tap(KeyEvent.VK_ENTER)
                settle()
            }

            suspend fun pointerOff() {
                // Off the stage, so no hover state shows in the comparisons.
                keys.mouseMove(stage.x + stage.width + 40, stage.y - 20)
                delay(200)
                settle()
            }

            // 1. The rotation field turns the card.
            awtClick(at(200.0, 600.0))
            settle()
            assertEquals(setOf("foundation-shared-card"), elementController.selectedNodeIds)
            pointerOff()
            val cardBefore = stagePixels()
            val cardBoxBefore = checkNotNull(selectionBox("foundation-shared-card"))
            println("STAGE_ROTATE_EVIDENCE ${saveScreenshot("stage-rotate-1-card-before").absolutePath}")
            typeRotation("30")
            automator.waitUntil(description = "the card turns to 30°", timeout = 5.seconds) { node("foundation-shared-card").rotation == 30.0 }
            pointerOff()
            val cardAfter = stagePixels()
            val cardBoxAfter = checkNotNull(selectionBox("foundation-shared-card"))
            println("STAGE_ROTATE_EVIDENCE ${saveScreenshot("stage-rotate-2-card-field-30").absolutePath}")
            val cardChange = changedFraction(cardBefore, cardAfter)
            println("STAGE_ROTATE card change=$cardChange box=$cardBoxBefore -> $cardBoxAfter")
            assertTrue(cardChange > 0.01, "the card draws turned (changed=$cardChange)")
            // A 480-unit square turned 30° spans 480 * (cos 30° + sin 30°) = 656 units.
            assertTrue(cardBoxAfter.width > cardBoxBefore.width * 1.25, "the selection frame follows the turned card ($cardBoxBefore -> $cardBoxAfter)")

            // 2. The rotation field turns the eyebrow text.
            awtClick(at(300.0, 150.0))
            settle()
            assertEquals(setOf("s2:eyebrow"), elementController.selectedNodeIds)
            pointerOff()
            val textBefore = stagePixels()
            val textBoxBefore = checkNotNull(selectionBox("s2:eyebrow"))
            typeRotation("10")
            automator.waitUntil(description = "the eyebrow turns to 10°", timeout = 5.seconds) { node("s2:eyebrow").rotation == 10.0 }
            pointerOff()
            val textAfter = stagePixels()
            val textBoxAfter = checkNotNull(selectionBox("s2:eyebrow"))
            println("STAGE_ROTATE_EVIDENCE ${saveScreenshot("stage-rotate-3-text-field-10").absolutePath}")
            val textChange = changedFraction(textBefore, textAfter)
            println("STAGE_ROTATE text change=$textChange box=$textBoxBefore -> $textBoxAfter")
            assertTrue(textChange > 0.002, "the text draws turned (changed=$textChange)")
            assertTrue(textBoxAfter.height > textBoxBefore.height * 2, "the selection frame follows the turned text ($textBoxBefore -> $textBoxAfter)")

            // Back to level for the drag: the field's edit is one undo step.
            onUi { store.undo() }
            settle()
            assertEquals(0.0, node("s2:eyebrow").rotation)

            // 3. ⌘-drag the eyebrow's SE handle down around its centre: it turns clockwise.
            onUi { studioWorkspace.onRestoreStageFocus?.invoke() }
            automator.waitUntil(description = "the stage has the keyboard", timeout = 5.seconds) { review.stageHasFocus }
            pointerOff()
            val dragBefore = stagePixels()
            println("STAGE_ROTATE_EVIDENCE ${saveScreenshot("stage-rotate-4-text-before-drag").absolutePath}")
            val handle = automator.waitForNode(tag = "ciacola-stage-resize-handle-s2:eyebrow-SE", timeout = 5.seconds).centerOnScreen
            val box = checkNotNull(selectionBox("s2:eyebrow"))
            val pivotX = box.x + box.width / 2.0
            val pivotY = box.y + box.height / 2.0
            val undoBefore = store.undoHistoryLabels()
            val frameBefore = node("s2:eyebrow").frame
            fun turned(deg: Double): Point {
                val a = Math.toRadians(deg)
                val vx = handle.x - pivotX
                val vy = handle.y - pivotY
                return Point((pivotX + vx * cos(a) - vy * sin(a)).roundToInt(), (pivotY + vx * sin(a) + vy * cos(a)).roundToInt())
            }
            keys.mouseMove(handle.x, handle.y)
            delay(60)
            keys.keyPress(KeyEvent.VK_META)
            delay(60)
            keys.mousePress()
            delay(40)
            try {
                for (i in 1..16) {
                    val p = turned(20.0 * i / 16)
                    keys.mouseMove(p.x, p.y)
                    delay(20)
                }
                delay(120)
                settle()
                val readout = automator.findOneByTestTag("ciacola-stage-dimension-pill")
                println("STAGE_ROTATE mid-drag rotation=${node("s2:eyebrow").rotation} readout=${readout != null}")
                assertTrue(readout != null, "the angle readout shows while the button is down")
                println("STAGE_ROTATE_EVIDENCE ${saveScreenshot("stage-rotate-5-text-mid-drag").absolutePath}")
            } finally {
                keys.mouseRelease()
                keys.keyRelease(KeyEvent.VK_META)
            }
            settle()
            delay(400)
            pointerOff()

            val angle = node("s2:eyebrow").rotation
            println("STAGE_ROTATE drag angle=$angle field=${fieldText()} undo=${store.undoHistoryLabels().takeLast(3)}")
            assertTrue(angle in 14.0..26.0, "a 20° sweep turns the text about 20° clockwise (was $angle)")
            assertEquals(frameBefore, node("s2:eyebrow").frame, "the drag leaves the frame alone")
            assertEquals(undoBefore + "Edit rotation", store.undoHistoryLabels(), "the drag is one 'Edit rotation' undo step")
            val shown = fieldText()?.filter { it.isDigit() || it == '.' || it == '-' }?.toDoubleOrNull()
            assertEquals(angle, shown, "the rotation field shows the new angle (text='${fieldText()}')")
            val dragAfter = stagePixels()
            val dragChange = changedFraction(dragBefore, dragAfter)
            println("STAGE_ROTATE drag change=$dragChange")
            assertTrue(dragChange > 0.002, "the stage pixels change (changed=$dragChange)")
            println("STAGE_ROTATE_EVIDENCE ${saveScreenshot("stage-rotate-6-text-after-drag").absolutePath}")
        }
    }
}

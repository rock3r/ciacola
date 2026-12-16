package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.MotionPathEditing
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.MOTION_PATH_OVERLAY_TAG
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Adding, snapping and deleting motion path points under a real hand, in a Studio window in Edit
 * mode, on the "Path" slide of the `motion-presets` sample deck:
 * - a double-click on the path adds a point there without changing the path's shape;
 * - a right-click on the point opens its menu (Smooth Point, Corner Point, Delete Point);
 * - dragging the point near the slide centre snaps it there, over a ghost of the path before the drag;
 * - Delete removes the selected point, as one undo step.
 */
class MotionPathPointSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val slideId = "path"
    private val nodeId = "path:word"

    private fun sampleDeck(): DeckDocument {
        val file = listOf("../docs/decks/motion-presets.deck.json", "docs/decks/motion-presets.deck.json")
            .map(::File)
            .first { it.isFile }
        val decoded = DeckDocumentCodec.decode(file.readText())
        val deck = checkNotNull((decoded as? DeckDecodeResult.Success)?.document) { "the sample deck decodes: $decoded" }
        return deck.copy(themes = deck.themes + ("light" to DeckThemeSpec(preset = "keynoteLight")))
    }

    private fun DeckDocument.wordPath(): MotionPath = MotionPath.parse(
        checkNotNull(
            slides.first { it.id == slideId }.nodes.first { it.id == nodeId }.builds.filterIsInstance<Build.Change>().first().path,
        ),
    )!!

    private fun editPoints(preset: DeckThemePreset, theme: String): Unit = runSpectreTest(timeout = 180.seconds) {
        val deck = sampleDeck()
        val sceneIndex = deck.slides.indexOfFirst { it.id == slideId }
        val studio = qa.launchStudio(preset = preset, worker = "motion-path-points-$theme", documentFactory = { deck to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = sceneIndex, frameIndex = 0)
            settle()
            assertEquals(slideId, onUi { controller.currentPresentedSlideId })

            val keys = inputFor(window)
            val stage: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-direct-edit", timeout = 10.seconds).boundsOnScreen)
            val unitsPerPoint = deck.stage.width.toDouble() / stage.width
            // The word starts at (160, 640), 480 x 160, so its path starts at its centre (400, 720).
            val origin = MotionPath.Point(400.0, 720.0)
            fun at(p: MotionPath.Point) = Point(
                stage.x + ((origin.x + p.x) / unitsPerPoint).roundToInt(),
                stage.y + ((origin.y + p.y) / unitsPerPoint).roundToInt(),
            )

            val before = deck.wordPath()
            onUi { controller.clearSelection() }
            awtClick(at(MotionPath.Point(-150.0, 0.0)))
            settle()
            assertEquals(setOf(nodeId), elementController.selectedNodeIds)
            automator.waitForNode(tag = MOTION_PATH_OVERLAY_TAG, timeout = 5.seconds)
            delay(300)

            // Double-click halfway along the curve: (560, -200) from the start.
            val mid = MotionPathEditing.pointAt(MotionPath.Point(0.0, 0.0), before.segments[1], 0.5)
            awtClick(at(mid))
            awtClick(at(mid))
            settle()
            automator.waitUntil(description = "a double-click adds a point", timeout = 5.seconds) {
                store.document.wordPath().segments.size == before.segments.size + 1
            }
            val added = store.document.wordPath()
            val newAnchor = added.segments[1].end
            assertTrue(hypot(newAnchor.x - mid.x, newAnchor.y - mid.y) <= 2 * unitsPerPoint, "the point lands under the pointer ($newAnchor)")
            for (k in 0..20) {
                val u = k / 20.0
                val p = MotionPathEditing.pointAt(MotionPath.Point(0.0, 0.0), before.segments[1], u)
                val q = MotionPathEditing.nearest(added, p)!!
                assertTrue(q.distance <= 0.05, "the split keeps the shape at $u (off by ${q.distance})")
            }
            assertEquals(setOf(nodeId), elementController.selectedNodeIds, "the double-click kept the selection")
            delay(300)
            saveStageCrop(stage, "motion-path-point-added-$theme.png")

            // A right-click on the new point opens its menu.
            awtClick(at(newAnchor), buttonMask = InputEvent.BUTTON3_DOWN_MASK)
            settle()
            automator.waitUntil(description = "a right-click opens the point menu", timeout = 5.seconds) {
                automator.findOneByText("Delete Point") != null
            }
            assertTrue(automator.findOneByText("Smooth Point") != null)
            assertTrue(automator.findOneByText("Corner Point") != null)
            delay(250)
            saveStageCrop(stage, "motion-path-point-menu-$theme.png")
            automator.pressKey(KeyEvent.VK_ESCAPE)
            settle()
            automator.waitUntil(description = "Esc closes the menu", timeout = 5.seconds) {
                automator.findOneByText("Delete Point") == null
            }
            assertEquals(added.toSvg(), store.document.wordPath().toSvg(), "the menu alone changes nothing")

            // Drag the point near the slide centre, (560, -180) from the start: it snaps there.
            val centre = MotionPath.Point(960.0 - origin.x, 540.0 - origin.y)
            val from = at(newAnchor)
            val to = at(MotionPath.Point(centre.x + 2 * unitsPerPoint, centre.y + 2 * unitsPerPoint))
            keys.mouseMove(from.x, from.y)
            delay(60)
            keys.mousePress()
            delay(60)
            val steps = 12
            for (i in 1..steps) {
                keys.mouseMove(from.x + (to.x - from.x) * i / steps, from.y + (to.y - from.y) * i / steps)
                delay(18)
            }
            delay(150)
            settle()
            saveStageCrop(stage, "motion-path-point-snapping-$theme.png")
            keys.mouseRelease()
            settle()
            delay(300)
            val snapped = store.document.wordPath().segments[1].end
            assertEquals(centre, snapped, "the point snaps to the slide centre")

            // Delete removes the selected point; one undo brings it back.
            val beforeDelete = store.document.wordPath()
            automator.pressKey(KeyEvent.VK_DELETE)
            automator.waitUntil(description = "Delete removes the point", timeout = 5.seconds) {
                store.document.wordPath().segments.size == before.segments.size
            }
            settle()
            assertEquals(setOf(nodeId), elementController.selectedNodeIds, "Delete removed the point, not the element")
            delay(300)
            saveStageCrop(stage, "motion-path-point-deleted-$theme.png")
            onUi { store.undo() }
            settle()
            assertEquals(beforeDelete.toSvg(), store.document.wordPath().toSvg(), "one undo restores the point")
        }
    }

    /** Saves the stage from the window's own surface into the capture directory, when one is set. */
    private suspend fun QaStudio.saveStageCrop(stage: Rectangle, name: String) {
        val dir = defaultSpectreCaptureDir() ?: return
        val image = screenshot()
        val origin = runOnEdt { window.contentPane.locationOnScreen }
        val scale = pixelScale()
        val x = ((stage.x - origin.x) * scale).roundToInt().coerceAtLeast(0)
        val y = ((stage.y - origin.y) * scale).roundToInt().coerceAtLeast(0)
        val w = (stage.width * scale).roundToInt().coerceAtMost(image.width - x)
        val h = (stage.height * scale).roundToInt().coerceAtMost(image.height - y)
        val file = File(dir, name)
        ImageIO.write(image.getSubimage(x, y, w, h), "png", file)
        println("MOTION_PATH_EVIDENCE ${file.absolutePath}")
    }

    @Test
    fun addingSnappingAndDeletingPathPointsInTheDarkTheme(): Unit = editPoints(DeckThemePreset.StageDark, "dark")

    @Test
    fun addingSnappingAndDeletingPathPointsInTheLightTheme(): Unit = editPoints(DeckThemePreset.KeynoteLight, "light")
}

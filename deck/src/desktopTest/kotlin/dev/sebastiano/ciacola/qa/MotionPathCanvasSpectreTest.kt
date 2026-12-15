package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.MOTION_PATH_OVERLAY_TAG
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule

/**
 * Motion path handles on the stage under a real hand, in a Studio window in Edit mode, on the
 * "Path" slide of the `motion-presets` sample deck:
 * - selecting the element on the stage shows its path, with no timeline row selected;
 * - dragging the end point moves the path's end and the build's end frame, in one undo step;
 * - the saved document keeps the edit.
 */
class MotionPathCanvasSpectreTest {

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
        // The sample has a dark theme only; a light one lets the light run show a light stage.
        return deck.copy(themes = deck.themes + ("light" to DeckThemeSpec(preset = "keynoteLight")))
    }

    private fun DeckDocument.wordBuild(): Build.Change =
        slides.first { it.id == slideId }.nodes.first { it.id == nodeId }.builds.filterIsInstance<Build.Change>().first()

    private fun dragTheEndPoint(preset: DeckThemePreset, theme: String): Unit = runSpectreTest(timeout = 180.seconds) {
        val deck = sampleDeck()
        val sceneIndex = deck.slides.indexOfFirst { it.id == slideId }
        val studio = qa.launchStudio(preset = preset, worker = "motion-path-canvas-$theme", documentFactory = { deck to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = sceneIndex, frameIndex = 0)
            settle()
            assertEquals(slideId, onUi { controller.currentPresentedSlideId })

            val keys = inputFor(window)
            val stage: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-direct-edit", timeout = 10.seconds).boundsOnScreen)
            val unitsPerPoint = deck.stage.width.toDouble() / stage.width
            fun at(x: Double, y: Double) = Point(stage.x + (x / unitsPerPoint).roundToInt(), stage.y + (y / unitsPerPoint).roundToInt())

            // The word starts at (160, 640), 480 x 160; its path ends 1120 right and 400 up of its centre.
            val before = deck.wordBuild()
            val start = MotionPath.Point(160.0 + 240.0, 640.0 + 80.0)
            val end = MotionPath.parse(before.path!!)!!.end
            onUi { controller.clearSelection() }
            awtClick(at(start.x - 150.0, start.y))
            settle()
            assertEquals(setOf(nodeId), elementController.selectedNodeIds)
            automator.waitForNode(tag = MOTION_PATH_OVERLAY_TAG, timeout = 5.seconds)
            delay(300)
            saveStageCrop(stage, "motion-path-selected-$theme.png")

            // Drag the end point 120 units down, in human-sized steps.
            val from = at(start.x + end.x, start.y + end.y)
            val to = at(start.x + end.x, start.y + end.y + 120.0)
            keys.mouseMove(from.x, from.y)
            delay(60)
            keys.mousePress()
            delay(60)
            val steps = 16
            for (i in 1..steps) {
                keys.mouseMove(from.x + (to.x - from.x) * i / steps, from.y + (to.y - from.y) * i / steps)
                delay(18)
            }
            delay(120)
            settle()
            saveStageCrop(stage, "motion-path-dragging-$theme.png")
            keys.mouseRelease()
            settle()
            delay(300)

            val after = store.document.wordBuild()
            val moved = MotionPath.parse(after.path!!)!!.end
            assertEquals(end.x, moved.x, 6.0, "the end stays in the same column ($moved)")
            assertTrue(abs(moved.y - (end.y + 120.0)) <= 6.0, "the end moved about 120 units down ($moved)")
            val frame = after.set.getValue("frame") as JsonObject
            assertEquals(240.0 + (moved.y - end.y), frame.getValue("y").jsonPrimitive.double, 0.01, "the end frame follows the path")
            assertEquals(setOf(nodeId), elementController.selectedNodeIds, "the drag did not change the selection")
            assertEquals(
                deck.slides.first { it.id == slideId }.nodes.first { it.id == nodeId }.frame,
                store.document.slides.first { it.id == slideId }.nodes.first { it.id == nodeId }.frame,
                "the element itself did not move",
            )

            // The saved document keeps the edit.
            val saved = DeckDocumentCodec.decode(CanonicalJson.print(store.document))
            val reloaded = checkNotNull((saved as? DeckDecodeResult.Success)?.document) { "the edited deck saves and loads: $saved" }
            assertEquals(after.path, reloaded.wordBuild().path)
            assertTrue(
                DeckDocumentCodec.validate(reloaded).none { it.code == "MOTION_PATH_ENDPOINT_MISMATCH" || it.code == "PATH_ALIGN_END_ROTATION" },
                "the saved path, end frame and end rotation agree",
            )

            // One drag is one undo step.
            onUi { store.undo() }
            settle()
            assertEquals(before, store.document.wordBuild())
            saveStageCrop(stage, "motion-path-after-undo-$theme.png")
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
    fun draggingAPathPointSavesTheEditInTheDarkTheme(): Unit = dragTheEndPoint(DeckThemePreset.StageDark, "dark")

    @Test
    fun draggingAPathPointSavesTheEditInTheLightTheme(): Unit = dragTheEndPoint(DeckThemePreset.KeynoteLight, "light")
}

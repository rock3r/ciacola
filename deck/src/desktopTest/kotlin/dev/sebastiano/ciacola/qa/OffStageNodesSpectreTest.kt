package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * In a real Studio window, a node that is not on stage at the playhead has no outline, handles or
 * hit area on the stage. The playhead is moved with real clicks on the timeline ruler: before a
 * delayed build-in starts, during it, and after a build-out has finished. Real clicks on the stage
 * select what is visible under the off-stage node, and the Layers list still selects it.
 */
class OffStageNodesSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun box(id: String, x: Double, y: Double, color: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = y, w = 360.0, h = 240.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
        builds = builds.toList(),
    )

    private fun fixture(): DeckDocument = DeckDocument(
        id = "off-stage-fixture",
        title = "Off-stage fixture",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Off stage",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = BACKDROP,
                        frame = FrameSpec(x = 160.0, y = 160.0, w = 1600.0, h = 760.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#1F2937")),
                    ),
                    NodeSpec(
                        id = "caption",
                        frame = FrameSpec(x = 220.0, y = 200.0, w = 1400.0, h = 90.0),
                        text = TextPayload(value = RichTextValue.Plain("Build 1: one box enters late, one box leaves"), size = 48.0),
                    ),
                    // Enters on Build 1 after a delay.
                    box(LATE, 360.0, 420.0, "#2563EB", Build.Enter(beat = 1, effect = "dissolve", delayMs = 700, durationMs = 400)),
                    // Leaves on Build 1.
                    box(LEAVING, 1200.0, 420.0, "#DC2626", Build.Exit(beat = 1, effect = "dissolve", durationMs = 300)),
                ),
            ),
        ),
    )

    @Test
    fun offStageNodesHaveNoOutlineAndTakeNoClicks(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "off-stage", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            val ruler = openTimeline()
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            val stage: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-direct-edit", timeout = 10.seconds).boundsOnScreen)
            val unitsPerPoint = 1920.0 / stage.width
            fun at(x: Double, y: Double) = Point(stage.x + (x / unitsPerPoint).roundToInt(), stage.y + (y / unitsPerPoint).roundToInt())
            val lateCenter = at(540.0, 540.0)
            val leavingCenter = at(1380.0, 540.0)
            // The timeline bars of the two builds: the exit starts with Build 1, the build-in 700 ms later.
            val blocks = controller.snapshot.snapshot.tracks.flatMap { it.blocks }
            val exitBar = blocks.first { it.trackId.contains(":$LEAVING:") }
            val enterBar = blocks.first { it.trackId.contains(":$LATE:") }
            println("OFF_STAGE exit=${exitBar.startMs}+${exitBar.durationMs} enter=${enterBar.startMs}+${enterBar.durationMs}")

            suspend fun playheadAt(timeMs: Int) {
                awtClick(rulerPoint(ruler, timeMs))
                settle()
                println("OFF_STAGE playhead=${controller.playheadMs} offStage=${stageInspectionRegistry.offStageIds}")
            }
            suspend fun clickStage(point: Point): Set<String> {
                awtClick(point)
                settle()
                // Leave more than a double-click interval before the next press.
                kotlinx.coroutines.delay(600)
                return elementController.selectedNodeIds
            }
            suspend fun selectInLayers(id: String) {
                automator.click(automator.waitForNode(tag = "ciacola-doc-node-item-$id", timeout = 5.seconds))
                settle()
                assertEquals(id, elementController.selectedNodeId, "the Layers list selects $id")
            }
            fun chromeOf(id: String): AutomatorNode? =
                automator.findOneByTestTag("ciacola-doc-stage-node-$id")
                    ?: automator.findOneByTestTag("ciacola-doc-stage-handles-$id")
                    ?: automator.findOneByTestTag("ciacola-stage-resize-handle-$id-SE")

            // 1. Inside Build 1, before the delayed build-in starts: the box is not on stage yet.
            playheadAt(exitBar.startMs + 100)
            automator.waitUntil(description = "late box off stage", timeout = 5.seconds) { LATE in stageInspectionRegistry.offStageIds }
            selectInLayers(LATE)
            assertNull(chromeOf(LATE), "no outline or handles for a node that has not entered")
            assertNull(automator.findOneByTestTag("ciacola-doc-stage-selection-outline"), "no selection outline on the stage")
            saveScreenshot("off-stage-01-before-entry-selected-in-layers.png")
            assertEquals(setOf(BACKDROP), clickStage(lateCenter), "a click on its area selects the backdrop under it")

            // While the other box leaves, it is still on stage and clickable.
            assertEquals(setOf(LEAVING), clickStage(leavingCenter), "a leaving box is on stage until its exit ends")

            // 2. During the build-in: the box is on stage and interactive again.
            playheadAt(enterBar.startMs + enterBar.durationMs / 2)
            automator.waitUntil(description = "late box on stage", timeout = 5.seconds) { LATE !in stageInspectionRegistry.offStageIds }
            assertEquals(setOf(LATE), clickStage(lateCenter), "a box that is entering takes the click")
            assertNotNull(automator.findOneByTestTag("ciacola-stage-resize-handle-$LATE-SE"), "it shows its handles")
            saveScreenshot("off-stage-02-during-build-in.png")

            // 3. After the build-out has finished: the leaving box is off stage.
            playheadAt(enterBar.startMs + enterBar.durationMs + 150)
            assertTrue(LEAVING in stageInspectionRegistry.offStageIds, "the leaving box has exited")
            selectInLayers(LEAVING)
            assertNull(chromeOf(LEAVING), "no outline or handles for a node that has exited")
            saveScreenshot("off-stage-03-after-exit-selected-in-layers.png")
            assertEquals(setOf(BACKDROP), clickStage(leavingCenter), "a click on its area selects the backdrop under it")
            selectInLayers(LEAVING)

            // 4. Resting on Build 0 (stepping back): the late box is off stage again, live.
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            assertTrue(LATE in stageInspectionRegistry.offStageIds)
            assertEquals(setOf(BACKDROP), clickStage(lateCenter))
            assertEquals(setOf(LEAVING), clickStage(leavingCenter), "before its build-out, the leaving box is on stage")
            saveScreenshot("off-stage-04-rest-build-0.png")
        }
    }

    private companion object {
        const val BACKDROP = "backdrop"
        const val LATE = "late"
        const val LEAVING = "leaving"
    }
}

package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class StageSmartGuidesOverlayTest {

    private fun frameOf(store: DeckDocumentStore, id: String) = store.document.slides.first().nodes.first { it.id == id }.frame!!

    @Test
    fun draggingNearAnotherElementSnapsAndShowsAGuideUntilRelease() = runComposeUiTest {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                }
            }
        }
        waitForIdle()
        val px = density.density
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")
        onNodeWithTag("ciacola-doc-stage-snap-guides", useUnmergedTree = true).assertDoesNotExist()

        // Drag "a" (x 100) right by 296 stage units: its left edge lands 4 units short of "b" (x 400) and snaps.
        overlay.performMouseInput {
            moveTo(Offset(100f * px, 75f * px))
            press()
            repeat(8) { moveBy(Offset(18.5f * px, 0f)) }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-stage-snap-guides", useUnmergedTree = true).assertExists()
        overlay.performMouseInput { release() }
        waitForIdle()
        onNodeWithTag("ciacola-doc-stage-snap-guides", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(400.0, frameOf(store, "a").x)

        // "late" (x 50) has not entered yet at this build, so a left edge 2 units from it does not snap.
        runOnIdle { store.undo() }
        overlay.performMouseInput {
            moveTo(Offset(100f * px, 75f * px))
            press()
            repeat(4) { moveBy(Offset(-6f * px, 0f)) }
            release()
        }
        waitForIdle()
        assertEquals(52.0, frameOf(store, "a").x)
    }

    @Test
    fun cancellingAMoveHidesItsGuidesForTheRestOfTheDrag() = runComposeUiTest {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                }
            }
        }
        waitForIdle()
        val px = density.density
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")
        overlay.performMouseInput {
            moveTo(Offset(100f * px, 75f * px))
            press()
            repeat(8) { moveBy(Offset(18.5f * px, 0f)) }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-stage-snap-guides", useUnmergedTree = true).assertExists()

        // Esc, with the button still down.
        runOnIdle { assertTrue(c.cancelInnermost()) }
        waitForIdle()
        onNodeWithTag("ciacola-doc-stage-snap-guides", useUnmergedTree = true).assertDoesNotExist()

        // One more unit to the right is still within snapping reach of "b".
        overlay.performMouseInput { moveBy(Offset(0.5f * px, 0f)) }
        waitForIdle()
        onNodeWithTag("ciacola-doc-stage-snap-guides", useUnmergedTree = true).assertDoesNotExist()
        overlay.performMouseInput { release() }
        waitForIdle()
        assertEquals(100.0, frameOf(store, "a").x)
    }

    @Test
    fun guidesOnTheEdgesOfTheSlideAreDrawnInsideIt() = runComposeUiTest {
        val edges = SmartGuides(
            alignment = listOf(
                AlignmentGuide(GuideAxis.X, position = 0f, spanStart = 0f, spanEnd = 540f, kind = AlignmentGuideKind.SlideEdge),
                AlignmentGuide(GuideAxis.X, position = 960f, spanStart = 0f, spanEnd = 540f, kind = AlignmentGuideKind.SlideEdge),
                AlignmentGuide(GuideAxis.Y, position = 0f, spanStart = 0f, spanEnd = 960f, kind = AlignmentGuideKind.SlideEdge),
                AlignmentGuide(GuideAxis.Y, position = 540f, spanStart = 0f, spanEnd = 960f, kind = AlignmentGuideKind.SlideEdge),
            ),
        )
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(480.dp, 270.dp).background(Color.White)) {
                    StageSmartGuidesLayer(edges, stageScale = density.density * 0.5f, guideColor = Color.Red, halo = Color.White)
                }
            }
        }
        val pixels = onNodeWithTag("ciacola-doc-stage-snap-guides", useUnmergedTree = true).captureToImage().toPixelMap()
        val (midX, midY) = pixels.width / 2 to pixels.height / 2
        assertEquals(
            List(4) { Color.Red },
            listOf(pixels[0, midY], pixels[pixels.width - 1, midY], pixels[midX, 0], pixels[midX, pixels.height - 1]),
            "left, right, top and bottom",
        )
    }

    @Test
    fun aTinyTargetSnapsByItsRealEdgesNotItsWidenedHitArea() = runComposeUiTest {
        fun rect(id: String, frame: FrameSpec) =
            NodeSpec(id = id, frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FF0000")))
        val doc = DeckDocument(
            id = "tiny-target",
            title = "Tiny",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        rect("a", FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0)),
                        // 10 units wide: at half zoom its hit area widens to 16 overlay px, so 32 / density units.
                        rect("tiny", FrameSpec(x = 600.0, y = 400.0, w = 10.0, h = 10.0)),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                }
            }
        }
        waitForIdle()
        val px = density.density
        // Drag "a" right by 512 units: its left edge lands at 612, 2 units from the tiny node's real right edge (610).
        // The widened hit area would offer a centre at 600 + 8 or 16 and a right edge at 616 or 632 instead.
        onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput {
            moveTo(Offset(100f * px, 75f * px))
            press()
            repeat(8) { moveBy(Offset(32f * px, 0f)) }
            release()
        }
        waitForIdle()
        assertEquals(610.0, frameOf(store, "a").x)
        assertEquals(100.0, frameOf(store, "a").y)
    }
}

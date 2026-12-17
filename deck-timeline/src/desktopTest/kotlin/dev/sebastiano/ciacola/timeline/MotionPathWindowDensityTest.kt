package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.LocalSceneMode
import dev.bnorm.storyboard.easel.SceneMode
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.LocalHostWindowDensity
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * The motion path handles on the stage keep the window's size when Storyboard scales the slide to
 * fit a small window. The "window" has a density of 1, the "scene" a density of 2, and a layer
 * scales the slide by a quarter, as Storyboard's `FixedSize` does at a small window. The path editor
 * is then laid out in window pixels, and a handle takes presses within 12 window dp of its centre.
 */
@OptIn(ExperimentalTestApi::class)
class MotionPathWindowDensityTest {

    private val doc = DeckDocument(
        id = "paths",
        title = "Paths",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "a",
                        frame = FrameSpec(100.0, 100.0, 80.0, 40.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject { put("frame", buildJsonObject { put("x", 500); put("y", 100) }) },
                                path = PATH,
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun DeckDocument.path(): String? = (slides.single().nodes.single().builds.single() as Build.Change).path

    private fun ComposeUiTest.showScaledStage(controller: DocumentTimelineController, hostDensity: Density?) {
        setContent {
            CompositionLocalProvider(
                LocalDensity provides WINDOW,
                LocalHostWindowDensity provides hostDensity,
                LocalSceneMode provides SceneMode.Story,
            ) {
                Box(Modifier.size(800.dp, 600.dp)) {
                    Box(
                        Modifier
                            .wrapContentSize(Alignment.TopStart, unbounded = true)
                            .graphicsLayer {
                                scaleX = SLIDE_SCALE
                                scaleY = SLIDE_SCALE
                                transformOrigin = TransformOrigin(0f, 0f)
                            },
                    ) {
                        CompositionLocalProvider(LocalDensity provides SCENE) {
                            // 960 x 540 dp at 2x: one pixel per stage unit.
                            Box(Modifier.requiredSize(960.dp, 540.dp)) {
                                DocumentTimelineStageOverlay(controller = controller, enabled = true, stageSelectedNodeIds = setOf("a"))
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun controller(): Pair<DeckDocumentStore, DocumentTimelineController> {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s0", 0, 0)
        return store to controller
    }

    /** Presses [distance] window px right of the path's end anchor and drags down. */
    private fun ComposeUiTest.dragNextToTheEndAnchor(distance: Float) {
        // The node's centre is (140, 120) on the stage; the path ends 400 units to its right.
        val end = Offset(540f * SLIDE_SCALE, 120f * SLIDE_SCALE)
        onRoot().performTouchInput {
            down(end + Offset(distance, 0f))
            repeat(8) { moveBy(Offset(0f, 4f), delayMillis = 16L) }
            up()
        }
        waitForIdle()
    }

    @Test
    fun thePathEditorIsLaidOutInWindowPixels() = runComposeUiTest {
        val (_, controller) = controller()
        showScaledStage(controller, hostDensity = WINDOW)
        val size = onNodeWithTag(MOTION_PATH_OVERLAY_TAG, useUnmergedTree = true).fetchSemanticsNode().size
        assertEquals(1920 * SLIDE_SCALE, size.width.toFloat(), 1f, "the editor covers the stage in window pixels")
        assertEquals(1080 * SLIDE_SCALE, size.height.toFloat(), 1f, "the editor covers the stage in window pixels")
    }

    @Test
    fun aHandleTakesPressesWithinTwelveWindowDpOfItsCentre() = runComposeUiTest {
        val (store, controller) = controller()
        showScaledStage(controller, hostDensity = WINDOW)
        // Scaled with the slide, the handle took presses only within 12 dp × 2 (scene) × 0.25 = 6 px.
        dragNextToTheEndAnchor(distance = 10f)
        assertNotEquals(PATH, store.document.path(), "a press 10 window px from the end anchor grabs it")
    }

    @Test
    fun withoutAHostWindowDensityTheHandleKeepsTheSceneScale() = runComposeUiTest {
        // Headless hosts that are not a Studio window keep the old behaviour.
        val (store, controller) = controller()
        showScaledStage(controller, hostDensity = null)
        dragNextToTheEndAnchor(distance = 10f)
        assertEquals(PATH, store.document.path(), "the handle's reach shrinks with the slide")
    }

    private companion object {
        const val PATH = "M 0 0 L 400 0"
        const val SLIDE_SCALE = 0.25f
        val WINDOW = Density(1f)
        val SCENE = Density(2f)
    }
}

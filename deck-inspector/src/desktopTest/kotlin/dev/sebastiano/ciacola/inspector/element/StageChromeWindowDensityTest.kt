package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalHostWindowDensity
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Storyboard draws the slide at the scene's density (2x) and scales it to fit the window. The stage
 * overlay is composed inside the slide, so its chrome was scaled with it: at a small window the text
 * toolbar's buttons were about 10 dp. These tests stand in for that window: the "window" has a
 * density of 1, the "scene" a density of 2, and a layer scales the slide by several factors, as
 * Storyboard's `FixedSize` does. The toolbar and the handles must keep their window size and stay
 * on the selected element.
 */
@OptIn(ExperimentalTestApi::class)
class StageChromeWindowDensityTest {

    private fun controller(): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "chrome-density",
            title = "Chrome density",
            themes = mapOf("dark" to DeckThemeSpec()),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = NODE,
                            frame = FrameSpec(x = FRAME.left.toDouble(), y = FRAME.top.toDouble(), w = FRAME.width.toDouble(), h = FRAME.height.toDouble()),
                            text = TextPayload(value = RichTextValue.Plain("Headline")),
                        ),
                    ),
                ),
            ),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", 0) }
    }

    /** The 1920 x 1080 stage at the scene's density, scaled by [slideScale] into a window of density 1. */
    private fun ComposeUiTest.showScaledStage(controller: DocumentElementInspectorController, slideScale: Float, hostDensity: Density? = WINDOW) {
        setKeymapContent {
            CompositionLocalProvider(LocalDensity provides WINDOW) {
                CiacolaJewelTheme(isDark = true) {
                    CompositionLocalProvider(LocalHostWindowDensity provides hostDensity) {
                        Box(Modifier.size(1000.dp, 700.dp)) {
                            Box(
                                Modifier
                                    .wrapContentSize(Alignment.TopStart, unbounded = true)
                                    .graphicsLayer {
                                        scaleX = slideScale
                                        scaleY = slideScale
                                        transformOrigin = TransformOrigin(0f, 0f)
                                    },
                            ) {
                                CompositionLocalProvider(LocalDensity provides SCENE) {
                                    // 960 x 540 dp at 2x: one pixel per stage unit.
                                    Box(Modifier.requiredSize(960.dp, 540.dp)) {
                                        DocumentStageDirectEditOverlay(controller = controller, stageScale = 1f) {
                                            Box(Modifier.fillMaxSize())
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { controller.selectNode(NODE) }
        waitForIdle()
    }

    @Test
    fun theToolbarAndTheHandlesKeepTheWindowSizeAtEveryStageScale() {
        for (slideScale in listOf(0.2f, 0.35f, 0.5f)) {
            runComposeUiTest {
                showScaledStage(controller(), slideScale)
                val bold = boundsPx("$TOOLBAR-bold")
                val handle = boundsPx(HANDLE_SE)
                assertNear(24f, bold.height, "a toolbar button is 24 dp at slide scale $slideScale")
                assertNear(16f, handle.width, "a handle's hit box is 16 dp at slide scale $slideScale")
                assertNear(16f, handle.height, "a handle's hit box is 16 dp at slide scale $slideScale")
            }
        }
    }

    @Test
    fun theToolbarAndTheHandlesStayOnTheElementAtEveryStageScale() {
        for (slideScale in listOf(0.2f, 0.35f, 0.5f)) {
            runComposeUiTest {
                showScaledStage(controller(), slideScale)
                // The frame in window pixels (window density 1, so dp are pixels).
                val frame = Rect(FRAME.left * slideScale, FRAME.top * slideScale, FRAME.right * slideScale, FRAME.bottom * slideScale)
                val handle = boundsPx(HANDLE_SE)
                // The handle's centre sits 4 dp outside the corner, plus half its 8 dp square.
                assertNear(frame.right + 8f, handle.center.x, "the handle follows the frame's right edge at $slideScale")
                assertNear(frame.bottom + 8f, handle.center.y, "the handle follows the frame's bottom edge at $slideScale")
                val bar = boundsPx(TOOLBAR)
                // A selected element's toolbar sits 14 dp above its frame, clear of the handles. Its tagged
                // row is inside the toolbar's 4 dp padding.
                assertNear(frame.top - 14f - 4f, bar.bottom, "the toolbar sits above the frame at $slideScale")
                assertNear(frame.left + 4f, bar.left, "the toolbar starts at the frame's left edge at $slideScale")
            }
        }
    }

    @Test
    fun withoutAHostWindowDensityTheChromeKeepsTheSceneScale() {
        // Headless hosts that are not a Studio window keep the old behaviour: the chrome scales with the slide.
        runComposeUiTest {
            showScaledStage(controller(), slideScale = 0.25f, hostDensity = null)
            val bold = boundsPx("$TOOLBAR-bold")
            assertNear(24f * 2f * 0.25f, bold.height, "the toolbar button keeps the scene's density and the slide's scale")
        }
    }

    /** A node's bounds in root pixels: window pixels, as the window's density is 1. */
    private fun ComposeUiTest.boundsPx(tag: String): Rect = onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun assertNear(expected: Float, actual: Float, message: String, tolerance: Float = 1.5f) {
        assertTrue(abs(expected - actual) <= tolerance, "$message: expected $expected, got $actual")
    }

    private companion object {
        const val NODE = "s1:headline"
        const val TOOLBAR = "ciacola-text-toolbar"
        const val HANDLE_SE = "ciacola-stage-resize-handle-$NODE-SE"
        val FRAME = Rect(200f, 400f, 1000f, 560f)
        val WINDOW = Density(1f)
        val SCENE = Density(2f)
    }
}

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.bnorm.storyboard.easel.LocalSceneMode
import dev.bnorm.storyboard.easel.SceneMode
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LocalDeckClockProvider
import dev.sebastiano.ciacola.document.LocalRenderSession
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.theme.DeckThemes
import dev.sebastiano.ciacola.theme.LocalDeckTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Empirical proof for Issue #224:
 * - Static paused slide with a selected timeline track produces **0** Canvas redraws over 500ms+ (0 Hz idle).
 * - Updating node bounds in [StageInspectionRegistry] immediately invalidates and redraws the
 *   overlay Canvas at the new bounds.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineStageOverlayIdleTest {

    @Test
    fun selectedTrackOnPausedSlideProducesZeroRedrawsWhenIdleAndRedrawsImmediatelyOnBoundsChange() = runComposeUiTest {
        val doc = DeckDocument(
            id = "overlay-idle-proof",
            title = "Overlay Idle Proof",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "card",
                            frame = FrameSpec(100.0, 100.0, 200.0, 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect),
                            builds = listOf(
                                Build.Enter(beat = 0, id = "enter-card", effect = "dissolve", durationMs = 300),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s0", 0, 0)
        val trackId = controller.snapshot.trackRefsByTrackId.entries
            .single { (_, ref) -> ref is DocumentTimelineTrackRef.SlideBuildTrack && ref.nodeId == "card" }
            .key
        controller.selectTrack(trackId)

        val registry = StageInspectionRegistry()
        val initialSnap = StageNodeSnapshot(
            elementId = "card",
            kind = "shape",
            label = "card",
            sceneIndex = 0,
            beatIndex = 0,
            stageBounds = Rect(100f, 100f, 300f, 200f),
        )
        registry.record(initialSnap)

        var drawCount = 0
        mainClock.autoAdvance = false

        setContent {
            CompositionLocalProvider(
                LocalOverviewOpen provides false,
                LocalPresentingFullscreen provides false,
                LocalSceneMode provides SceneMode.Story,
                LocalDeckTheme provides DeckThemes.stageDark(),
                LocalStageInspectionRegistry provides registry,
                LocalTimelineOverlayDrawObserver provides { drawCount++ },
            ) {
                // 960x540 dp = 0.5x of 1920x1080 stage coordinates.
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentTimelineStageOverlay(
                        controller = controller,
                        enabled = true,
                    )
                }
            }
        }

        mainClock.advanceTimeByFrame()
        waitForIdle()
        val baselineDraws = drawCount
        assertTrue(baselineDraws >= 1, "Initial mount must draw the overlay at least once (got $baselineDraws)")

        // Advance 600 ms across 38 frames with NO mutations -> must stay at 0 additional redraws (0 Hz idle).
        repeat(38) {
            mainClock.advanceTimeBy(16L)
            waitForIdle()
        }
        assertEquals(
            baselineDraws,
            drawCount,
            "Paused slide with selected track must produce 0 overlay Canvas redraws across 608 ms idle " +
                "(baseline=$baselineDraws, afterIdle=$drawCount)",
        )

        // Recording identical bounds must also produce 0 additional redraws.
        runOnUiThread {
            registry.record(initialSnap.copy(effectiveAlpha = 0.8f))
        }
        mainClock.advanceTimeBy(32L)
        waitForIdle()
        assertEquals(
            baselineDraws,
            drawCount,
            "Unchanged stageBounds in StageInspectionRegistry must produce 0 overlay redraws",
        )

        val beforeImg = onNodeWithTag("ciacola-stage-selection-overlay").captureToImage().toPixelMap()
        val oldRectHasAccent = countNonTransparentPixelsInBand(
            pixels = beforeImg,
            left = 40,
            top = 40,
            right = 160,
            bottom = 110,
        )
        assertTrue(oldRectHasAccent > 10, "Expected selection outline around initial bounds (100,100)-(300,200)")

        // Update node bounds in StageInspectionRegistry -> must redraw immediately at new bounds!
        runOnUiThread {
            registry.record(initialSnap.copy(stageBounds = Rect(800f, 400f, 1200f, 700f)))
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(
            drawCount > baselineDraws,
            "Updating stageBounds in StageInspectionRegistry must immediately redraw overlay (before=$baselineDraws, after=$drawCount)",
        )
        val drawsAfterUpdate = drawCount

        val afterImg = onNodeWithTag("ciacola-stage-selection-overlay").captureToImage().toPixelMap()
        val newRectHasAccent = countNonTransparentPixelsInBand(
            pixels = afterImg,
            left = 390,
            top = 190,
            right = 610,
            bottom = 360,
        )
        val oldRectAfterMove = countNonTransparentPixelsInBand(
            pixels = afterImg,
            left = 40,
            top = 40,
            right = 160,
            bottom = 110,
        )
        assertTrue(newRectHasAccent > 10, "Expected selection outline at updated bounds (800,400)-(1200,700), got $newRectHasAccent px")
        assertEquals(0, oldRectAfterMove, "Old bounds region must be clear after move, got $oldRectAfterMove px")

        // Verify returning to idle again produces 0 further redraws.
        repeat(35) {
            mainClock.advanceTimeBy(16L)
            waitForIdle()
        }
        assertEquals(
            drawsAfterUpdate,
            drawCount,
            "Overlay must return to 0 Hz idle after bounds update redraw",
        )
    }

    @Test
    fun selectedNodeWithActiveRestingLoopRedrawsWhenLoopClockAdvancesWhileStaticSiblingStaysIdle() = runComposeUiTest {
        val doc = DeckDocument(
            id = "overlay-loop-proof",
            title = "Overlay Loop Proof",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "looping-card",
                            frame = FrameSpec(100.0, 100.0, 200.0, 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect),
                            builds = listOf(
                                Build.Emphasis(
                                    beat = 1,
                                    id = "pulse-card",
                                    effect = "pulse",
                                    durationMs = 800,
                                    repeat = BuildRepeat.Loop,
                                ),
                            ),
                        ),
                        NodeSpec(
                            id = "static-card",
                            frame = FrameSpec(500.0, 100.0, 200.0, 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect),
                            builds = listOf(
                                Build.Enter(beat = 1, id = "enter-static", effect = "dissolve", durationMs = 300),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s0", 0, 1)
        val loopTrackId = controller.snapshot.trackRefsByTrackId.entries
            .first { (_, ref) -> ref.referencedNodeId() == "looping-card" }
            .key
        val staticTrackId = controller.snapshot.trackRefsByTrackId.entries
            .first { (_, ref) -> ref.referencedNodeId() == "static-card" }
            .key
        controller.selectTrack(loopTrackId)

        var freeClockMs by mutableLongStateOf(0L)
        val session = RenderSession.forPresent(
            documentProvider = { doc },
            freeClockMillis = { freeClockMs },
        )
        val registry = StageInspectionRegistry()
        registry.record(
            StageNodeSnapshot(
                elementId = "looping-card",
                kind = "shape",
                label = "looping-card",
                sceneIndex = 0,
                beatIndex = 0,
                stageBounds = Rect(100f, 100f, 300f, 200f),
            ),
        )
        registry.record(
            StageNodeSnapshot(
                elementId = "static-card",
                kind = "shape",
                label = "static-card",
                sceneIndex = 0,
                beatIndex = 0,
                stageBounds = Rect(500f, 100f, 700f, 200f),
            ),
        )

        var drawCount = 0
        mainClock.autoAdvance = false

        setContent {
            CompositionLocalProvider(
                LocalOverviewOpen provides false,
                LocalPresentingFullscreen provides false,
                LocalSceneMode provides SceneMode.Story,
                LocalDeckTheme provides DeckThemes.stageDark(),
                LocalStageInspectionRegistry provides registry,
                LocalRenderSession provides session,
                LocalDeckClockProvider provides {
                    DeckClock(segment = DocSegment.Rest("s0", 1), t = 0f, effMs = 1f)
                },
                LocalTimelineOverlayDrawObserver provides { drawCount++ },
            ) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentTimelineStageOverlay(
                        controller = controller,
                        enabled = true,
                    )
                }
            }
        }

        mainClock.advanceTimeByFrame()
        waitForIdle()
        val afterMount = drawCount
        assertTrue(afterMount >= 1)

        // Advance loop freeClock -> overlay MUST redraw to track live bounds of the resting loop!
        runOnUiThread { freeClockMs = 120L }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(
            drawCount > afterMount,
            "Selected node with active resting BuildRepeat.Loop must redraw overlay when loop clock advances",
        )

        // Switch selection to non-looping sibling -> advancing freeClockMs MUST NOT redraw!
        controller.selectTrack(staticTrackId)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        val staticBaseline = drawCount
        runOnUiThread { freeClockMs = 240L }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(
            staticBaseline,
            drawCount,
            "Selected non-looping node must stay 0 Hz idle even while sibling resting loop ticks",
        )
    }

    @Test
    fun selectedChildInsideLoopingContainerRedrawsWhenLoopClockAdvances() = runComposeUiTest {
        val doc = DeckDocument(
            id = "overlay-ancestor-loop-proof",
            title = "Overlay Ancestor Loop Proof",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "looping-stack",
                            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
                            stack = dev.sebastiano.ciacola.document.ContainerPayload(
                                children = listOf(
                                    NodeSpec(
                                        id = "nested-child",
                                        frame = FrameSpec(20.0, 20.0, 120.0, 80.0),
                                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                                        builds = listOf(
                                            Build.Enter(beat = 1, id = "enter-child", effect = "dissolve", durationMs = 300),
                                        ),
                                    ),
                                ),
                            ),
                            builds = listOf(
                                Build.Emphasis(
                                    beat = 1,
                                    id = "pulse-parent",
                                    effect = "pulse",
                                    durationMs = 800,
                                    repeat = BuildRepeat.Loop,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s0", 0, 1)
        val childTrackId = controller.snapshot.trackRefsByTrackId.entries
            .first { (_, ref) -> ref.referencedNodeId() == "nested-child" }
            .key
        controller.selectTrack(childTrackId)

        var freeClockMs by mutableLongStateOf(0L)
        val session = RenderSession.forPresent(
            documentProvider = { doc },
            freeClockMillis = { freeClockMs },
        )
        val registry = StageInspectionRegistry()
        registry.record(
            StageNodeSnapshot(
                elementId = "nested-child",
                kind = "shape",
                label = "nested-child",
                sceneIndex = 0,
                beatIndex = 1,
                stageBounds = Rect(120f, 120f, 240f, 200f),
            ),
        )

        var drawCount = 0
        mainClock.autoAdvance = false

        setContent {
            CompositionLocalProvider(
                LocalOverviewOpen provides false,
                LocalPresentingFullscreen provides false,
                LocalSceneMode provides SceneMode.Story,
                LocalDeckTheme provides DeckThemes.stageDark(),
                LocalStageInspectionRegistry provides registry,
                LocalRenderSession provides session,
                LocalDeckClockProvider provides {
                    DeckClock(segment = DocSegment.Rest("s0", 1), t = 0f, effMs = 1f)
                },
                LocalTimelineOverlayDrawObserver provides { drawCount++ },
            ) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentTimelineStageOverlay(
                        controller = controller,
                        enabled = true,
                    )
                }
            }
        }

        mainClock.advanceTimeByFrame()
        waitForIdle()
        val afterMount = drawCount
        assertTrue(afterMount >= 1)

        // Advancing freeClockMs must redraw the child's selection overlay because its ancestor loops.
        runOnUiThread { freeClockMs = 150L }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(
            drawCount > afterMount,
            "Selected child inside a container with active resting BuildRepeat.Loop must redraw when loop clock advances",
        )
    }

    private fun countNonTransparentPixelsInBand(
        pixels: androidx.compose.ui.graphics.PixelMap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ): Int {
        var count = 0
        val x0 = left.coerceIn(0, pixels.width - 1)
        val x1 = right.coerceIn(0, pixels.width - 1)
        val y0 = top.coerceIn(0, pixels.height - 1)
        val y1 = bottom.coerceIn(0, pixels.height - 1)
        for (y in y0..y1) {
            for (x in x0..x1) {
                val c = pixels[x, y]
                if (c != Color.Transparent && c.alpha > 0.05f) count++
            }
        }
        return count
    }
}

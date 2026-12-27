package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.KeyInjectionScope
import androidx.compose.ui.test.ScrollWheel
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme

@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class TimelineScrollZoomAndScrubTest {

    private fun multiEdgeCaseDocument(): DeckDocument {
        val slide0 = SlideSpec(
            id = "s0-single-cut",
            title = "Single Cut",
            beats = listOf(BeatSpec()),
            nodes = listOf(
                NodeSpec(
                    id = "n0",
                    frame = FrameSpec(100.0, 100.0, 400.0, 100.0),
                    text = TextPayload(value = RichTextValue.Plain("Slide 0"), style = "title"),
                ),
            ),
            transition = TransitionSpec(type = TransitionType.None, durationMs = 0),
        )
        val slide1 = SlideSpec(
            id = "s1-entrance-and-dissolve",
            title = "Beat 0 Entrance",
            beats = listOf(BeatSpec(), BeatSpec()),
            nodes = listOf(
                NodeSpec(
                    id = "n1",
                    frame = FrameSpec(100.0, 100.0, 400.0, 100.0),
                    text = TextPayload(value = RichTextValue.Plain("Slide 1"), style = "title"),
                    builds = listOf(
                        Build.Enter(beat = 0, id = "b0-enter", effect = "fadeMove", durationMs = 300),
                        Build.Emphasis(beat = 1, id = "b1-emph", effect = "pulse", durationMs = 250),
                    ),
                ),
            ),
            transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 500),
        )
        val slide2 = SlideSpec(
            id = "s2-incoming-and-cut",
            title = "Incoming Dissolve Cut Out",
            beats = listOf(BeatSpec(), BeatSpec()),
            nodes = listOf(
                NodeSpec(
                    id = "n2",
                    frame = FrameSpec(100.0, 100.0, 400.0, 100.0),
                    text = TextPayload(value = RichTextValue.Plain("Slide 2"), style = "title"),
                    builds = listOf(
                        Build.Enter(beat = 1, id = "n2-b1", effect = "dissolve", durationMs = 220),
                    ),
                ),
            ),
            transition = TransitionSpec(type = TransitionType.None, durationMs = 0),
        )
        val slide3 = SlideSpec(
            id = "s3-last",
            title = "Last Slide",
            beats = listOf(BeatSpec()),
            nodes = listOf(
                NodeSpec(
                    id = "n3",
                    frame = FrameSpec(100.0, 100.0, 400.0, 100.0),
                    text = TextPayload(value = RichTextValue.Plain("Slide 3"), style = "title"),
                ),
            ),
        )
        return DeckDocument(
            id = "edge-case-deck",
            title = "Edge Case Deck",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf(slide0, slide1, slide2, slide3),
        )
    }

    @Test
    fun playCurrentSlideOnlyClampsAllBeatEntranceTransitionCutAndLastSlideCases() {
        val store = DeckDocumentStore(multiEdgeCaseDocument(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        val snap = controller.snapshot.snapshot

        for (sceneIdx in 0..3) {
            controller.playCurrentSlideOnly = false
            val firstBeat = snap.eventBeats.first { it.sceneIndex == sceneIdx }
            controller.seekToMs(firstBeat.timeMs, allowCrossSlide = true)
            assertEquals(sceneIdx, controller.currentPresentedSceneIndex)

            val own = assertNotNull(controller.activeSlideOwnTimeRange())
            controller.playCurrentSlideOnly = true

            // Dragging far left and far right must clamp strictly inside [own.first, own.second]
            // and never switch currentPresentedSceneIndex.
            controller.seekToMs(own.first - 2_000, isTimelineScrub = true)
            assertEquals(own.first, controller.playheadMs)
            assertEquals(sceneIdx, controller.currentPresentedSceneIndex)
            val leftMapped = snap.stateFractionForTimeMs(controller.playheadMs)
            val leftScene = snap.stateSpans.first { it.stateIndex == leftMapped.first }.sceneIndex
            assertEquals(sceneIdx, leftScene, "Left clamp on slide $sceneIdx must map to slide $sceneIdx span")

            controller.seekToMs(own.second + 2_000, isTimelineScrub = true)
            assertEquals(own.second, controller.playheadMs)
            assertEquals(sceneIdx, controller.currentPresentedSceneIndex)
            val rightMapped = snap.stateFractionForTimeMs(controller.playheadMs)
            val rightScene = snap.stateSpans.first { it.stateIndex == rightMapped.first }.sceneIndex
            assertEquals(sceneIdx, rightScene, "Right clamp on slide $sceneIdx must map to slide $sceneIdx span")
        }

        // Toggling playCurrentSlideOnly from false -> true while parked inside an outgoing transition
        // immediately clamps playheadMs into the active slide's own range.
        controller.playCurrentSlideOnly = false
        val s1Bar = snap.slides[1]
        val s1Own = run {
            controller.updatePresentedLocation("s1-entrance-and-dissolve", sceneIndex = 1, beatIndex = 0)
            assertNotNull(controller.activeSlideOwnTimeRange())
        }
        controller.seekToMs(s1Bar.endMs - 100, allowCrossSlide = true)
        assertEquals(1, controller.currentPresentedSceneIndex)
        assertTrue(controller.playheadMs > s1Own.second, "Playhead starts inside outgoing transition")
        controller.playCurrentSlideOnly = true
        assertEquals(1, controller.currentPresentedSceneIndex)
        assertEquals(s1Own.second, controller.playheadMs, "Enabling This slide clamps out of transition")
    }

    @Test
    fun suppressAutoFrameFromScrubFollowsNavigationSource() {
        val controller = TimelineFixtures.controller()
        assertFalse(controller.suppressAutoFrameFromScrub)

        controller.seekToMs(600, isTimelineScrub = true)
        assertTrue(controller.suppressAutoFrameFromScrub)

        // Same-scene sync from stage settle must preserve scrub suppression.
        controller.updatePresentedLocation(
            slideId = controller.currentPresentedSlideId,
            sceneIndex = controller.currentPresentedSceneIndex,
            beatIndex = 1,
        )
        assertTrue(controller.suppressAutoFrameFromScrub)

        // External navigation to another scene clears scrub suppression.
        val nextIdx = (controller.currentPresentedSceneIndex + 1).coerceAtMost(1)
        val nextId = controller.store.document.slides[nextIdx].id
        controller.updatePresentedLocation(slideId = nextId, sceneIndex = nextIdx, beatIndex = 0)
        assertFalse(controller.suppressAutoFrameFromScrub)

        controller.seekToMs(700, isTimelineScrub = true)
        assertTrue(controller.suppressAutoFrameFromScrub)
        controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        assertFalse(controller.suppressAutoFrameFromScrub)

        controller.seekToMs(700, isTimelineScrub = true)
        assertTrue(controller.suppressAutoFrameFromScrub)
        controller.syncPlayheadFromStage(200)
        assertFalse(controller.suppressAutoFrameFromScrub)
    }

    @Test
    fun horizontalScrollAndAltZoomWorkOnStudioPanelAndCollapsedBar() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        setKeymapContent {
            IntUiTheme {
                Box(Modifier.size(1_000.dp, 240.dp)) {
                    DocumentTimelineStudioPanel(
                        controller = controller,
                        surface = TimelineSurface.Docked,
                        showInlineInspector = false,
                    )
                }
            }
        }
        waitForIdle()

        // Zoom in first so there is horizontal scroll headroom.
        runOnIdle {
            controller.viewport.setZoomDpPerMs(0.4f, anchorX = 0f, surface = TimelineSurface.Docked)
            controller.viewport.scrollHorizontallyTo(0f, TimelineSurface.Docked)
        }
        waitForIdle()
        assertTrue(controller.viewport.maxScrollX(TimelineSurface.Docked) > 100f)

        // 1. Horizontal scroll wheel over the ruler scrolls horizontally.
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            scroll(2f, ScrollWheel.Horizontal)
        }
        waitForIdle()
        val afterHorizWheel = controller.viewport.scrollX(TimelineSurface.Docked)
        assertTrue(afterHorizWheel > 50f, "Expected horizontal wheel on ruler to scroll right, got $afterHorizWheel")

        // 2. Horizontal scroll wheel over track list also scrolls horizontally.
        onNodeWithTag("ciacola-doc-timeline-track-list", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            scroll(1.5f, ScrollWheel.Horizontal)
        }
        waitForIdle()
        val afterTrackHorizWheel = controller.viewport.scrollX(TimelineSurface.Docked)
        assertTrue(afterTrackHorizWheel > afterHorizWheel, "Expected horizontal wheel on tracks to scroll right")

        // 3. Shift + vertical scroll scrolls horizontally. The keys go to the panel, not onRoot():
        // the pointer rests on a track bar, so the bar's hover tooltip may already be open as a
        // second root.
        val panelKeyInput: (KeyInjectionScope.() -> Unit) -> Unit = { block ->
            onNodeWithTag("ciacola-doc-timeline-panel", useUnmergedTree = true).performKeyInput(block)
        }
        panelKeyInput { keyDown(Key.ShiftLeft) }
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            scroll(-1.5f, ScrollWheel.Vertical)
        }
        panelKeyInput { keyUp(Key.ShiftLeft) }
        waitForIdle()
        val afterShiftScroll = controller.viewport.scrollX(TimelineSurface.Docked)
        assertTrue(afterShiftScroll < afterTrackHorizWheel, "Expected Shift+scroll left to decrease scrollX")

        // 4. Plain vertical scroll on track list scrolls vertically and does NOT move horizontal scrollX.
        val scrollXBeforeVert = controller.viewport.scrollX(TimelineSurface.Docked)
        val trackListNode = onNodeWithTag("ciacola-doc-timeline-track-list", useUnmergedTree = true)
        val vertBefore = trackListNode.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        trackListNode.performMouseInput {
            moveTo(center)
            scroll(2f, ScrollWheel.Vertical)
        }
        waitForIdle()
        val vertAfter = trackListNode.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue(vertAfter > vertBefore, "Plain vertical wheel on track list must increase vertical scroll ($vertBefore -> $vertAfter)")
        assertEquals(scrollXBeforeVert, controller.viewport.scrollX(TimelineSurface.Docked), 0.1f)

        // 5. Alt + vertical scroll zooms anchored at the pointer's time-canvas X coordinate by exact exp(-steps * 0.15f).
        val rulerBounds = onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val localAnchorX = rulerBounds.width * 0.45f
        val dpBeforeZoom = controller.viewport.dpPerMs
        val timeUnderCursorBefore = controller.viewport.timeForX(localAnchorX, TimelineSurface.Docked)

        panelKeyInput { keyDown(Key.AltLeft) }
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(localAnchorX, rulerBounds.height / 2f))
            scroll(-3f, ScrollWheel.Vertical)
        }
        panelKeyInput { keyUp(Key.AltLeft) }
        waitForIdle()

        val dpAfterZoom = controller.viewport.dpPerMs
        val expectedDpAfterZoom = dpBeforeZoom * exp(3f * 0.15f)
        val timeUnderCursorAfter = controller.viewport.timeForX(localAnchorX, TimelineSurface.Docked)
        assertEquals(
            expectedDpAfterZoom,
            dpAfterZoom,
            absoluteTolerance = expectedDpAfterZoom * 0.01f,
            message = "Alt+scroll(-3) must zoom by exact single-pass exp(0.45) factor (proving zero double-handling)",
        )
        assertEquals(
            timeUnderCursorBefore,
            timeUnderCursorAfter,
            absoluteTolerance = 5f,
            message = "Time under cursor must remain anchored during Alt+scroll zoom",
        )

        // 6. Ctrl + vertical scroll (without Meta/Shift) also zooms anchored at cursor X.
        val dpBeforeCtrlZoom = controller.viewport.dpPerMs
        val ctrlAnchorX = rulerBounds.width * 0.6f
        val timeBeforeCtrl = controller.viewport.timeForX(ctrlAnchorX, TimelineSurface.Docked)
        panelKeyInput { keyDown(Key.CtrlLeft) }
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(ctrlAnchorX, rulerBounds.height / 2f))
            scroll(-2f, ScrollWheel.Vertical)
        }
        panelKeyInput { keyUp(Key.CtrlLeft) }
        waitForIdle()
        assertTrue(controller.viewport.dpPerMs > dpBeforeCtrlZoom, "Ctrl+scroll up must zoom in")
        assertEquals(
            timeBeforeCtrl,
            controller.viewport.timeForX(ctrlAnchorX, TimelineSurface.Docked),
            absoluteTolerance = 5f,
            message = "Time under cursor must remain anchored during Ctrl+scroll zoom",
        )
    }

    @Test
    fun retina2xDensityPreservesScrollStepDpAndAltZoomAnchor() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        setKeymapContent {
            CompositionLocalProvider(LocalDensity provides Density(2f)) {
                IntUiTheme {
                    Box(Modifier.size(1_000.dp, 460.dp)) {
                        DocumentTimelineStudioPanel(
                            controller = controller,
                            surface = TimelineSurface.Docked,
                            showInlineInspector = false,
                        )
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle {
            controller.viewport.setZoomDpPerMs(0.4f, anchorX = 0f, surface = TimelineSurface.Docked)
            controller.viewport.scrollHorizontallyTo(0f, TimelineSurface.Docked)
        }
        waitForIdle()

        // 1 step of horizontal scroll at 2x density must pan 48dp = 96px.
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            scroll(1f, ScrollWheel.Horizontal)
        }
        waitForIdle()
        assertEquals(48f, controller.viewport.scrollDp(TimelineSurface.Docked), 0.5f)
        assertEquals(96f, controller.viewport.scrollX(TimelineSurface.Docked), 1f)

        // Alt+scroll at 2x density must still anchor cursor time using 2x canvasOriginX.
        val rulerBounds = onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val localAnchorX = rulerBounds.width * 0.4f
        val timeBefore = controller.viewport.timeForX(localAnchorX, TimelineSurface.Docked)
        onRoot().performKeyInput { keyDown(Key.AltLeft) }
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(localAnchorX, rulerBounds.height / 2f))
            scroll(-3f, ScrollWheel.Vertical)
        }
        onRoot().performKeyInput { keyUp(Key.AltLeft) }
        waitForIdle()
        assertEquals(
            timeBefore,
            controller.viewport.timeForX(localAnchorX, TimelineSurface.Docked),
            absoluteTolerance = 6f,
            message = "Alt+scroll at 2x Retina density must preserve cursor anchor time",
        )
    }

    @Test
    fun collapsedBarSupportsHorizontalScrollAltZoomAndHeaderDragScrub() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        setKeymapContent {
            IntUiTheme {
                Box(Modifier.size(900.dp, 80.dp)) {
                    DocumentTimelineCollapsedBar(
                        controller = controller,
                        surface = TimelineSurface.Docked,
                    )
                }
            }
        }
        waitForIdle()

        val bandBounds = onNodeWithTag("ciacola-timeline-header-segments", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val anchorX = bandBounds.width * 0.5f

        // Alt + scroll zooms anchored at cursor X inside standalone CollapsedBar, clamped to [-3f, 3f].
        val dpBefore = controller.viewport.dpPerMs
        val timeBeforeZoom = controller.viewport.timeForX(anchorX, TimelineSurface.Docked)
        onRoot().performKeyInput { keyDown(Key.AltLeft) }
        onNodeWithTag("ciacola-timeline-header-band", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(anchorX, bandBounds.height / 2f))
            scroll(-4f, ScrollWheel.Vertical)
        }
        onRoot().performKeyInput { keyUp(Key.AltLeft) }
        waitForIdle()
        val expectedClampedDp = dpBefore * exp(3f * 0.15f)
        assertEquals(
            expectedClampedDp,
            controller.viewport.dpPerMs,
            absoluteTolerance = expectedClampedDp * 0.01f,
            message = "Alt+scroll(-4) must clamp steps to -3 and zoom once",
        )
        assertEquals(
            timeBeforeZoom,
            controller.viewport.timeForX(anchorX, TimelineSurface.Docked),
            absoluteTolerance = 6f,
            message = "CollapsedBar Alt+scroll must preserve cursor anchor time",
        )

        // Horizontal scroll pans inside CollapsedBar.
        runOnIdle { controller.viewport.scrollHorizontallyTo(0f, TimelineSurface.Docked) }
        waitForIdle()
        onNodeWithTag("ciacola-timeline-header-band", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            scroll(2f, ScrollWheel.Horizontal)
        }
        waitForIdle()
        assertTrue(controller.viewport.scrollX(TimelineSurface.Docked) > 40f, "Horizontal wheel on collapsed bar must pan")

        // Dragging >= 3dp on header segments scrubs playhead smoothly without zooming/yanking.
        runOnIdle {
            controller.viewport.zoomToFit(TimelineSurface.Docked)
            controller.seekToMs(0, allowCrossSlide = true)
        }
        waitForIdle()
        val dpBeforeDrag = controller.viewport.dpPerMs
        val scrollBeforeDrag = controller.viewport.scrollX(TimelineSurface.Docked)
        val endX = bandBounds.width * 0.75f
        onNodeWithTag("ciacola-timeline-header-segments", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(8f, bandBounds.height / 2f))
            press()
            for (i in 1..10) {
                moveTo(Offset(8f + (endX - 8f) * i / 10f, bandBounds.height / 2f))
            }
            release()
        }
        waitForIdle()
        assertFalse(controller.isScrubbingRuler)
        assertTrue(controller.playheadMs > 1_000, "Header drag must scrub playhead forward, got ${controller.playheadMs}ms")
        assertTrue(controller.suppressAutoFrameFromScrub, "Header drag must suppress auto-frame")
        assertEquals(dpBeforeDrag, controller.viewport.dpPerMs, 1e-4f)
        assertEquals(scrollBeforeDrag, controller.viewport.scrollX(TimelineSurface.Docked), 0.5f)

        // Regression (<3dp click): clicking slide clip, beat tick (even with playCurrentSlideOnly!),
        // and transition join still selects and seeks across slides normally.
        val s2Bar = controller.snapshot.snapshot.slides[2]
        val s2BodyMs = s2Bar.startMs + s2Bar.overlapInMs + 200
        val s2ClickX = controller.viewport.xForTime(s2BodyMs.toFloat(), TimelineSurface.Docked)
        onNodeWithTag("ciacola-timeline-header-segments", useUnmergedTree = true).performMouseInput {
            click(Offset(s2ClickX, bandBounds.height / 2f))
        }
        waitForIdle()
        assertEquals(2, controller.currentPresentedSceneIndex, "Slide segment click must jump to slide 2")
        assertFalse(controller.suppressAutoFrameFromScrub)

        runOnIdle { controller.playCurrentSlideOnly = true }
        onNodeWithTag("ciacola-header-beat-s001-1", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(0, controller.currentPresentedSceneIndex, "Beat tick click must cross slides even with This slide active")
        assertEquals(DocumentTimelineSelection.BeatHeader("s001", 1), controller.selection)

        onNodeWithTag("ciacola-header-transition-s002-s003", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(DocumentTimelineSelection.TransitionHeader("s002", "s003"), controller.selection)
    }

    @Test
    fun rulerRightClickVerticalAbortSharedLoopAndBoundaryPegBehaveCleanly() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        var playheadNotifications = 0
        controller.onPlayheadChanged = { playheadNotifications++ }

        // Pegged boundary during scrub must not emit redundant 60Hz onPlayheadChanged callbacks.
        controller.updatePresentedLocation("s002", sceneIndex = 1, beatIndex = 0)
        controller.playCurrentSlideOnly = true
        val own = assertNotNull(controller.activeSlideOwnTimeRange())
        controller.seekToMs(own.second)
        playheadNotifications = 0
        controller.seekToMs(own.first - 500, isTimelineScrub = true)
        assertEquals(1, playheadNotifications)
        repeat(10) {
            controller.seekToMs(own.first - 500, isTimelineScrub = true)
        }
        assertEquals(1, playheadNotifications, "Pegged scrub boundary must not re-fire onPlayheadChanged")

        // Select shared Loop and ensure ruler click does not yank scrollX.
        controller.playCurrentSlideOnly = false
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        val sharedLoop = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
            .first()
        controller.selectLoop(sharedLoop.loopId)

        setKeymapContent {
            IntUiTheme {
                Box(Modifier.size(1_000.dp, 240.dp)) {
                    DocumentTimelineStudioPanel(
                        controller = controller,
                        surface = TimelineSurface.Docked,
                        showInlineInspector = false,
                    )
                }
            }
        }
        waitForIdle()

        runOnIdle {
            controller.viewport.setZoomDpPerMs(0.45f, anchorX = 0f, surface = TimelineSurface.Docked)
            controller.viewport.scrollHorizontallyTo(120f, TimelineSurface.Docked)
        }
        waitForIdle()
        val trackListNode = onNodeWithTag("ciacola-doc-timeline-track-list", useUnmergedTree = true)
        trackListNode.performMouseInput {
            moveTo(center)
            scroll(3f, ScrollWheel.Vertical)
        }
        waitForIdle()
        val vertBefore = trackListNode.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue(vertBefore > 0f, "Expected track list to start scrolled vertically before quick click check, got $vertBefore")
        val scrollBefore = controller.viewport.scrollX(TimelineSurface.Docked)
        val msBeforeRightClick = controller.playheadMs

        // Right-click on ruler must not scrub playhead.
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            rightClick(Offset(width * 0.7f, height / 2f))
        }
        waitForIdle()
        assertEquals(msBeforeRightClick, controller.playheadMs, "Right-click on ruler must not scrub")

        // Quick left-click on ruler moves playhead without revealSelection yanking scrollX or listState vertically.
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            click(Offset(width * 0.6f, height / 2f))
        }
        waitForIdle()
        assertTrue(controller.playheadMs != msBeforeRightClick, "Quick ruler click must move playhead")
        assertEquals(scrollBefore, controller.viewport.scrollX(TimelineSurface.Docked), 0.5f)
        val vertAfterQuickClick = trackListNode.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertEquals(vertBefore, vertAfterQuickClick, 0.5f, "Quick ruler click in All mode must not yank listState vertically")
    }

    @Test
    fun currentSlideModeScrubbingAcrossSlidesDoesNotHijackZoomOrScroll() = runComposeUiTest {
        val controller = TimelineFixtures.controller(TimelineFixtures.largeDeck())
        assertEquals(TimelineTrackFilterMode.CurrentSlide, controller.trackFilterMode)

        setKeymapContent {
            IntUiTheme {
                Box(Modifier.size(1_100.dp, 420.dp)) {
                    DocumentTimelineStudioPanel(
                        controller = controller,
                        surface = TimelineSurface.Docked,
                        showInlineInspector = false,
                    )
                }
            }
        }
        waitForIdle()

        // Zoom to a multi-slide window so slides 0..4 are visible on the ruler while in CurrentSlide mode.
        val slide4Start = controller.snapshot.snapshot.slides[4].startMs
        runOnIdle {
            controller.viewport.zoomToRange(0, slide4Start + 1_000, paddingFraction = 0.02f, surface = TimelineSurface.Docked)
        }
        waitForIdle()

        val initialDpPerMs = controller.viewport.dpPerMs
        val initialScrollX = controller.viewport.scrollX(TimelineSurface.Docked)
        val rulerBounds = onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val targetX = controller.viewport.xForTime((slide4Start + 200).toFloat(), TimelineSurface.Docked)
            .coerceIn(30f, rulerBounds.width - 36f)
        val startX = controller.viewport.xForTime(50f, TimelineSurface.Docked).coerceAtLeast(8f)
        val seenScenes = mutableSetOf<Int>()

        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(startX, rulerBounds.height / 2f))
            press()
        }
        waitForIdle()
        seenScenes += controller.currentPresentedSceneIndex
        for (i in 1..20) {
            onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
                moveTo(Offset(startX + (targetX - startX) * i / 20f, rulerBounds.height / 2f))
            }
            waitForIdle()
            seenScenes += controller.currentPresentedSceneIndex
            assertEquals(initialDpPerMs, controller.viewport.dpPerMs, 1e-5f, "Zoom jumped at step $i")
            assertEquals(initialScrollX, controller.viewport.scrollX(TimelineSurface.Docked), 0.5f, "Scroll jumped at step $i")
        }
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            release()
        }
        waitForIdle()

        assertTrue(seenScenes.size >= 3, "Expected drag to cross >= 3 slides, saw $seenScenes")
        assertTrue(controller.currentPresentedSceneIndex >= 2, "Expected scene >= 2, got ${controller.currentPresentedSceneIndex}")
        assertEquals(initialDpPerMs, controller.viewport.dpPerMs, 1e-5f, "Zoom jumped on mouse release")
        assertEquals(initialScrollX, controller.viewport.scrollX(TimelineSurface.Docked), 0.5f, "Scroll jumped on mouse release")
    }

    @Test
    fun allModeScrubbingAcrossSlidesDoesNotYankListStateOrViewport() = runComposeUiTest {
        val controller = TimelineFixtures.controller(TimelineFixtures.largeDeck())
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)

        setKeymapContent {
            IntUiTheme {
                Box(Modifier.size(1_100.dp, 340.dp)) {
                    DocumentTimelineStudioPanel(
                        controller = controller,
                        surface = TimelineSurface.Docked,
                        showInlineInspector = false,
                    )
                }
            }
        }
        waitForIdle()

        val trackListNode = onNodeWithTag("ciacola-doc-timeline-track-list", useUnmergedTree = true)
        trackListNode.performMouseInput {
            moveTo(center)
            scroll(6f, ScrollWheel.Vertical)
        }
        waitForIdle()
        val vertBefore = trackListNode.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue(vertBefore > 0f, "Expected track list to be scrolled down before scrub, got $vertBefore")

        val slide4Start = controller.snapshot.snapshot.slides[4].startMs
        runOnIdle {
            controller.viewport.zoomToRange(0, slide4Start + 1_000, paddingFraction = 0.02f, surface = TimelineSurface.Docked)
        }
        waitForIdle()

        val initialDpPerMs = controller.viewport.dpPerMs
        val initialScrollX = controller.viewport.scrollX(TimelineSurface.Docked)
        val rulerBounds = onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val startX = controller.viewport.xForTime(50f, TimelineSurface.Docked).coerceAtLeast(8f)
        val endX = controller.viewport.xForTime((slide4Start + 200).toFloat(), TimelineSurface.Docked)
            .coerceIn(startX + 40f, rulerBounds.width - 10f)

        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(startX, rulerBounds.height / 2f))
            press()
        }
        waitForIdle()
        for (i in 1..15) {
            onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
                moveTo(Offset(startX + (endX - startX) * i / 15f, rulerBounds.height / 2f))
            }
            waitForIdle()
            val vertDuring = trackListNode.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
            assertEquals(vertBefore, vertDuring, 0.5f, "All mode scrub yanked track list vertically at step $i")
        }
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput { release() }
        waitForIdle()

        val vertAfter = trackListNode.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue(controller.currentPresentedSceneIndex >= 2)
        assertEquals(vertBefore, vertAfter, 0.5f, "All mode scrub yanked track list vertically on release")
        assertEquals(initialDpPerMs, controller.viewport.dpPerMs, 1e-5f)
        assertEquals(initialScrollX, controller.viewport.scrollX(TimelineSurface.Docked), 0.5f)
    }

    @Test
    fun headerDragVerticalAbortDoesNotScrubAndPillsClearLabels() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.seekToMs(400, allowCrossSlide = true)
        setKeymapContent {
            IntUiTheme {
                Box(Modifier.size(900.dp, 120.dp)) {
                    DocumentTimelineCollapsedBar(
                        controller = controller,
                        surface = TimelineSurface.Docked,
                    )
                }
            }
        }
        waitForIdle()

        val msBefore = controller.playheadMs
        val bounds = onNodeWithTag("ciacola-timeline-header-segments", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        onNodeWithTag("ciacola-timeline-header-segments", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(bounds.width * 0.2f, bounds.height / 2f))
            press()
        }
        waitForIdle()
        onNodeWithTag("ciacola-timeline-header-segments", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(bounds.width * 0.2f, bounds.height / 2f + 16f))
        }
        waitForIdle()
        onNodeWithTag("ciacola-timeline-header-segments", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(bounds.width * 0.7f, bounds.height / 2f + 16f))
            release()
        }
        waitForIdle()
        assertEquals(msBefore, controller.playheadMs, "Vertical drag > 3dp must abort header scrub cleanly")

        // Verify slide label bounds reserve space for straddling incoming/outgoing transition pills.
        val unobstructed = assertNotNull(
            slideLabelBoundsPx(
                spanLeftX = 100f,
                spanRightX = 300f,
                inPillHalfPx = 0f,
                outPillHalfPx = 0f,
                canvasWidthPx = 800f,
                leftTitleNudgePx = 0f,
                reservedRightPx = 4f,
                density = 1f,
            ),
        )
        val flanked = assertNotNull(
            slideLabelBoundsPx(
                spanLeftX = 100f,
                spanRightX = 300f,
                inPillHalfPx = 30f,
                outPillHalfPx = 35f,
                canvasWidthPx = 800f,
                leftTitleNudgePx = 0f,
                reservedRightPx = 4f,
                density = 1f,
            ),
        )
        assertTrue(flanked.first >= 134f, "Label left must clear incoming pill right edge, got ${flanked.first}")
        assertTrue(flanked.first + flanked.second <= 261f, "Label right must clear outgoing pill left edge, got ${flanked.first + flanked.second}")
        assertTrue(flanked.second < unobstructed.second)
        assertNull(
            slideLabelBoundsPx(
                spanLeftX = 100f,
                spanRightX = 160f,
                inPillHalfPx = 28f,
                outPillHalfPx = 28f,
                canvasWidthPx = 800f,
                leftTitleNudgePx = 0f,
                reservedRightPx = 4f,
                density = 1f,
            ),
        )
        // Edge cases: zero width, negative width, pills wider than span, and off-canvas spans.
        assertNull(slideLabelBoundsPx(200f, 200f, 0f, 0f, 800f, 0f, 4f, 1f))
        assertNull(slideLabelBoundsPx(220f, 200f, 0f, 0f, 800f, 0f, 4f, 1f))
        assertNull(slideLabelBoundsPx(100f, 180f, 60f, 60f, 800f, 0f, 4f, 1f))
        assertNull(slideLabelBoundsPx(-200f, -10f, 0f, 0f, 800f, 0f, 4f, 1f))
        assertNull(slideLabelBoundsPx(810f, 950f, 0f, 0f, 800f, 0f, 4f, 1f))
    }

    @Test
    fun diagonalScrollModifierRejectionTwoWayAxisLockAndStepClamp() {
        val controller = TimelineFixtures.controller()
        val vp = controller.viewport
        vp.contentDurationMs = 40_000
        vp.updateSurfaceMetrics(TimelineSurface.Docked, widthPx = 800f, surfaceDensity = 1f)
        vp.setZoomDpPerMs(0.3f, anchorX = 0f, surface = TimelineSurface.Docked)
        vp.scrollHorizontallyTo(1_000f, TimelineSurface.Docked)

        // 1. Diagonal ratio |dx| < |dy| * 0.35 over tracks: ignored horizontally and sets vertical state.
        val rVertDom = handleTimelineScrollDelta(
            viewport = vp,
            surface = TimelineSurface.Docked,
            delta = Offset(0.2f, 1.0f),
            positionX = 400f,
            originX = 0f,
            canvasWidthPx = 800f,
            onHeaderOrRuler = false,
            altPressed = false,
            ctrlPressed = false,
            metaPressed = false,
            shiftPressed = false,
            uptimeMillis = 1_000L,
            axisState = TimelineScrollAxisState(),
            panStepPx = 48f,
        )
        assertFalse(rVertDom.consumed)
        assertEquals(1_000L, rVertDom.axisState.lastVerticalUptimeMs)
        assertEquals(1_000f, vp.scrollX(TimelineSurface.Docked), 0.1f)

        // 2. Small Shift-flagged trackpad noise (0.2 < 4.0 * 0.35) within <= 80ms of large vertical scroll (4.0) is suppressed,
        //    including exact 80ms boundary, and unlocks immediately at 81ms!
        val rBigVert = handleTimelineScrollDelta(
            viewport = vp,
            surface = TimelineSurface.Docked,
            delta = Offset(0f, 4.0f),
            positionX = 400f,
            originX = 0f,
            canvasWidthPx = 800f,
            onHeaderOrRuler = false,
            altPressed = false,
            ctrlPressed = false,
            metaPressed = false,
            shiftPressed = false,
            uptimeMillis = 1_000L,
            axisState = TimelineScrollAxisState(),
            panStepPx = 48f,
        )
        assertFalse(rBigVert.consumed)

        val rAt80Ms = handleTimelineScrollDelta(
            viewport = vp,
            surface = TimelineSurface.Docked,
            delta = Offset(0.2f, 0f),
            positionX = 400f,
            originX = 0f,
            canvasWidthPx = 800f,
            onHeaderOrRuler = false,
            altPressed = false,
            ctrlPressed = false,
            metaPressed = false,
            shiftPressed = true,
            uptimeMillis = 1_080L,
            axisState = rBigVert.axisState,
            panStepPx = 48f,
        )
        assertFalse(rAt80Ms.consumed)
        assertEquals(1_000f, vp.scrollX(TimelineSurface.Docked), 0.1f)

        // Header/ruler is completely exempt even at 10ms after vertical scroll!
        val rHeaderExempt = handleTimelineScrollDelta(
            viewport = vp,
            surface = TimelineSurface.Docked,
            delta = Offset(0.2f, 0f),
            positionX = 400f,
            originX = 0f,
            canvasWidthPx = 800f,
            onHeaderOrRuler = true,
            altPressed = false,
            ctrlPressed = false,
            metaPressed = false,
            shiftPressed = true,
            uptimeMillis = 1_010L,
            axisState = rBigVert.axisState,
            panStepPx = 48f,
        )
        assertTrue(rHeaderExempt.consumed)
        assertEquals(1_000f + 0.2f * 48f, vp.scrollX(TimelineSurface.Docked), 0.2f)

        // At 81ms (> 80ms window) over tracks, small Shift horizontal event is no longer blocked.
        val beforeAt81 = vp.scrollX(TimelineSurface.Docked)
        val rAt81Ms = handleTimelineScrollDelta(
            viewport = vp,
            surface = TimelineSurface.Docked,
            delta = Offset(0.2f, 0f),
            positionX = 400f,
            originX = 0f,
            canvasWidthPx = 800f,
            onHeaderOrRuler = false,
            altPressed = false,
            ctrlPressed = false,
            metaPressed = false,
            shiftPressed = true,
            uptimeMillis = 1_081L,
            axisState = rBigVert.axisState,
            panStepPx = 48f,
        )
        assertTrue(rAt81Ms.consumed)
        assertEquals(beforeAt81 + 0.2f * 48f, vp.scrollX(TimelineSurface.Docked), 0.2f)

        // 3. P1 regression: paired macOS horizontal swipe stream with small vertical jitter (0, 0.05) + Shift(2.0, 0)
        //    at same timestamp must accumulate horizontal pan cleanly AND swallow vertical jitter without scrolling LazyColumn!
        var macState = TimelineScrollAxisState()
        val macStartScroll = vp.scrollX(TimelineSurface.Docked)
        repeat(10) { idx ->
            val t = 2_000L + idx * 16L
            val rVertJitter = handleTimelineScrollDelta(
                viewport = vp,
                surface = TimelineSurface.Docked,
                delta = Offset(0f, 0.05f),
                positionX = 400f,
                originX = 0f,
                canvasWidthPx = 800f,
                onHeaderOrRuler = false,
                altPressed = false,
                ctrlPressed = false,
                metaPressed = false,
                shiftPressed = false,
                uptimeMillis = t,
                axisState = macState,
                panStepPx = 48f,
            )
            macState = rVertJitter.axisState
            if (idx > 0) {
                assertTrue(rVertJitter.consumed, "Small vertical jitter ($idx) during horizontal pan must be consumed")
            }
            val rHorizPan = handleTimelineScrollDelta(
                viewport = vp,
                surface = TimelineSurface.Docked,
                delta = Offset(2.0f, 0f),
                positionX = 400f,
                originX = 0f,
                canvasWidthPx = 800f,
                onHeaderOrRuler = false,
                altPressed = false,
                ctrlPressed = false,
                metaPressed = false,
                shiftPressed = true,
                uptimeMillis = t,
                axisState = macState,
                panStepPx = 48f,
            )
            macState = rHorizPan.axisState
            assertTrue(rHorizPan.consumed, "Horizontal swipe step $idx must NOT be blocked by 0.05 vertical jitter")
        }
        assertEquals(macStartScroll + 10f * 2.0f * 48f, vp.scrollX(TimelineSurface.Docked), 0.5f)

        // Normal vertical scroll (dy = 2.0 >= lastHorizontalAbs * 0.35 = 0.7) within < 80ms after horizontal pan
        // MUST pass cleanly to LazyColumn (unconsumed) and arm the vertical state immediately.
        val rNormalVertSoon = handleTimelineScrollDelta(
            viewport = vp,
            surface = TimelineSurface.Docked,
            delta = Offset(0f, 2.0f),
            positionX = 400f,
            originX = 0f,
            canvasWidthPx = 800f,
            onHeaderOrRuler = false,
            altPressed = false,
            ctrlPressed = false,
            metaPressed = false,
            shiftPressed = false,
            uptimeMillis = 2_000L + 9 * 16L + 20L,
            axisState = macState,
            panStepPx = 48f,
        )
        assertFalse(rNormalVertSoon.consumed, "Normal vertical scroll >= 0.35x horizontal must pass cleanly even within < 80ms")
        assertEquals(2.0f, rNormalVertSoon.axisState.lastVerticalAbs)

        // 4. Vertical-dominant stream (0, 4.0) + Shift(0.2, 0) over track rows suppresses all 10 horizontal events.
        var vertState = TimelineScrollAxisState()
        val vertStreamStartScroll = vp.scrollX(TimelineSurface.Docked)
        repeat(10) { idx ->
            val t = 3_000L + idx * 16L
            val rVert = handleTimelineScrollDelta(
                viewport = vp,
                surface = TimelineSurface.Docked,
                delta = Offset(0f, 4.0f),
                positionX = 400f,
                originX = 0f,
                canvasWidthPx = 800f,
                onHeaderOrRuler = false,
                altPressed = false,
                ctrlPressed = false,
                metaPressed = false,
                shiftPressed = false,
                uptimeMillis = t,
                axisState = vertState,
                panStepPx = 48f,
            )
            assertFalse(rVert.consumed)
            vertState = rVert.axisState

            val rSmallHoriz = handleTimelineScrollDelta(
                viewport = vp,
                surface = TimelineSurface.Docked,
                delta = Offset(0.2f, 0f),
                positionX = 400f,
                originX = 0f,
                canvasWidthPx = 800f,
                onHeaderOrRuler = false,
                altPressed = false,
                ctrlPressed = false,
                metaPressed = false,
                shiftPressed = true,
                uptimeMillis = t,
                axisState = vertState,
                panStepPx = 48f,
            )
            assertFalse(rSmallHoriz.consumed)
            vertState = rSmallHoriz.axisState
        }
        assertEquals(vertStreamStartScroll, vp.scrollX(TimelineSurface.Docked), 0.1f)

        // 5. Diagonal ratios: [0.35, 1.2] pans horizontally without consuming; > 1.2 consumes.
        val beforeMid = vp.scrollX(TimelineSurface.Docked)
        val rMidDiag = handleTimelineScrollDelta(
            viewport = vp,
            surface = TimelineSurface.Docked,
            delta = Offset(0.8f, 1.0f),
            positionX = 400f,
            originX = 0f,
            canvasWidthPx = 800f,
            onHeaderOrRuler = false,
            altPressed = false,
            ctrlPressed = false,
            metaPressed = false,
            shiftPressed = false,
            uptimeMillis = 4_000L,
            axisState = TimelineScrollAxisState(),
            panStepPx = 48f,
        )
        assertFalse(rMidDiag.consumed)
        assertEquals(beforeMid + 0.8f * 48f, vp.scrollX(TimelineSurface.Docked), 0.2f)

        val beforeDom = vp.scrollX(TimelineSurface.Docked)
        val rHorizDom = handleTimelineScrollDelta(
            viewport = vp,
            surface = TimelineSurface.Docked,
            delta = Offset(2.0f, 1.0f),
            positionX = 400f,
            originX = 0f,
            canvasWidthPx = 800f,
            onHeaderOrRuler = false,
            altPressed = false,
            ctrlPressed = false,
            metaPressed = false,
            shiftPressed = false,
            uptimeMillis = 4_500L,
            axisState = TimelineScrollAxisState(),
            panStepPx = 48f,
        )
        assertTrue(rHorizDom.consumed)
        assertEquals(beforeDom + 2.0f * 48f, vp.scrollX(TimelineSurface.Docked), 0.2f)

        // 6. Rejected modifiers (Alt+Shift and Ctrl+Meta) neither zoom nor pan.
        val dpSaved = vp.dpPerMs
        val scrollSaved = vp.scrollX(TimelineSurface.Docked)
        val rAltShift = handleTimelineScrollDelta(
            viewport = vp,
            surface = TimelineSurface.Docked,
            delta = Offset(1f, -2f),
            positionX = 400f,
            originX = 0f,
            canvasWidthPx = 800f,
            onHeaderOrRuler = true,
            altPressed = true,
            ctrlPressed = false,
            metaPressed = false,
            shiftPressed = true,
            uptimeMillis = 5_000L,
            axisState = TimelineScrollAxisState(),
            panStepPx = 48f,
        )
        assertFalse(rAltShift.consumed)
        val rCtrlMeta = handleTimelineScrollDelta(
            viewport = vp,
            surface = TimelineSurface.Docked,
            delta = Offset(1f, -2f),
            positionX = 400f,
            originX = 0f,
            canvasWidthPx = 800f,
            onHeaderOrRuler = true,
            altPressed = false,
            ctrlPressed = true,
            metaPressed = true,
            shiftPressed = false,
            uptimeMillis = 5_100L,
            axisState = TimelineScrollAxisState(),
            panStepPx = 48f,
        )
        assertFalse(rCtrlMeta.consumed)
        assertEquals(dpSaved, vp.dpPerMs, 1e-6f)
        assertEquals(scrollSaved, vp.scrollX(TimelineSurface.Docked), 0.1f)

        // 7. Large momentum pan & Alt+scroll zoom steps both clamp to [-3f, 3f].
        val rBigPan = handleTimelineScrollDelta(
            viewport = vp,
            surface = TimelineSurface.Docked,
            delta = Offset(10f, 0f),
            positionX = 400f,
            originX = 0f,
            canvasWidthPx = 800f,
            onHeaderOrRuler = true,
            altPressed = false,
            ctrlPressed = false,
            metaPressed = false,
            shiftPressed = false,
            uptimeMillis = 5_200L,
            axisState = TimelineScrollAxisState(),
            panStepPx = 48f,
        )
        assertTrue(rBigPan.consumed)
        assertEquals(scrollSaved + 3f * 48f, vp.scrollX(TimelineSurface.Docked), 0.2f)

        val rMomentum = handleTimelineScrollDelta(
            viewport = vp,
            surface = TimelineSurface.Docked,
            delta = Offset(0f, -12f),
            positionX = 400f,
            originX = 0f,
            canvasWidthPx = 800f,
            onHeaderOrRuler = true,
            altPressed = true,
            ctrlPressed = false,
            metaPressed = false,
            shiftPressed = false,
            uptimeMillis = 5_500L,
            axisState = TimelineScrollAxisState(),
            panStepPx = 48f,
        )
        assertTrue(rMomentum.consumed)
        assertEquals(dpSaved * exp(3f * 0.15f), vp.dpPerMs, dpSaved * 0.01f)
    }

    /**
     * #506: a scrub that starts while Fit is still animating stops the move where it is drawn, so
     * the time under a held pointer does not change and the playhead stays under the pointer.
     */
    @Test
    fun aScrubPressedDuringAFitAnimationStopsTheMoveAndKeepsThePlayheadUnderThePointer() = runComposeUiTest {
        mainClock.autoAdvance = false
        val surface = TimelineSurface.Docked
        val store = DeckDocumentStore(multiEdgeCaseDocument(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        setKeymapContent {
            IntUiTheme {
                Box(Modifier.size(900.dp, 360.dp)) {
                    DocumentTimelineStudioPanel(controller = controller, surface = surface, showInlineInspector = false)
                }
            }
        }
        mainClock.advanceTimeBy(200)
        runOnIdle {
            controller.viewport.setZoomDpPerMs(0.6f, anchorX = 0f, surface = surface)
            controller.viewport.scrollHorizontallyTo(0f, surface)
        }
        mainClock.advanceTimeBy(100)
        val ruler = onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true)
        val rulerBounds = ruler.fetchSemanticsNode().boundsInRoot
        val pointerX = rulerBounds.width * 0.5f

        runOnIdle { controller.fitCurrentScope(surface) }
        mainClock.advanceTimeBy(64)
        assertTrue(controller.viewport.isMoving(surface), "Fit must still be animating when the scrub starts")
        val fitDp = controller.viewport.targetDpPerMs(surface)

        ruler.performMouseInput {
            moveTo(Offset(pointerX, rulerBounds.height / 2f))
            press()
        }
        mainClock.advanceTimeByFrame()
        assertFalse(controller.viewport.isMoving(surface), "A scrub press must stop the running move")
        val heldDp = controller.viewport.dpPerMs
        val heldScroll = controller.viewport.scrollDp(surface)
        assertTrue(heldDp > fitDp * 1.01f, "The move stopped mid-way, not at the Fit zoom ($heldDp vs $fitDp)")

        // Hold the pointer still for longer than the Layout animation.
        mainClock.advanceTimeBy(400)
        assertEquals(heldDp, controller.viewport.dpPerMs, 1e-7f, "The zoom kept moving under a held scrub")
        assertEquals(heldScroll, controller.viewport.scrollDp(surface), 1e-3f, "The scroll kept moving under a held scrub")
        val playheadX = controller.viewport.xForTime(controller.playheadMs.toFloat(), surface)
        assertEquals(pointerX, playheadX, 2f, "The playhead drifted away from the held pointer")
        val heldPlayheadMs = controller.playheadMs

        // Releasing must not re-apply the stopped Fit (sticky Fit, a frame or a reveal).
        ruler.performMouseInput { release() }
        mainClock.advanceTimeBy(400)
        assertFalse(controller.viewport.isMoving(surface), "Nothing may start moving after the release")
        assertFalse(controller.viewport.isFitLocked, "A Fit stopped part way must not stay sticky")
        assertEquals(heldDp, controller.viewport.dpPerMs, 1e-7f, "The zoom changed after the release")
        assertEquals(heldScroll, controller.viewport.scrollDp(surface), 1e-3f, "The scroll changed after the release")
        assertEquals(heldPlayheadMs, controller.playheadMs, "The playhead moved after the release")
    }

    @Test
    fun frameClockEdgeAutoPanStreamsInHotZoneCancelsOnReleaseAndClampsUnderThisSlideLock() = runComposeUiTest {
        mainClock.autoAdvance = false
        val store = DeckDocumentStore(multiEdgeCaseDocument(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)

        setKeymapContent {
            IntUiTheme {
                Box(Modifier.size(900.dp, 360.dp)) {
                    DocumentTimelineStudioPanel(
                        controller = controller,
                        surface = TimelineSurface.Docked,
                        showInlineInspector = false,
                    )
                }
            }
        }
        mainClock.advanceTimeBy(200)

        runOnIdle {
            controller.viewport.setZoomDpPerMs(0.6f, anchorX = 0f, surface = TimelineSurface.Docked)
            controller.viewport.scrollHorizontallyTo(0f, TimelineSurface.Docked)
        }
        mainClock.advanceTimeBy(100)

        val rulerBounds = onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val scrollBefore = controller.viewport.scrollX(TimelineSurface.Docked)
        val msBefore = controller.playheadMs

        // 1. Inner 24dp hot-zone check: hold pointer INSIDE the canvas at (width - 8dp) without overshooting!
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(rulerBounds.width * 0.5f, rulerBounds.height / 2f))
            press()
            moveTo(Offset(rulerBounds.width - 8f, rulerBounds.height / 2f))
        }
        mainClock.advanceTimeBy(240)
        val scrollHotZone = controller.viewport.scrollX(TimelineSurface.Docked)
        val msHotZone = controller.playheadMs
        assertTrue(scrollHotZone > scrollBefore + 10f, "24dp inner right hot zone must auto-pan smoothly ($scrollBefore -> $scrollHotZone)")
        assertTrue(msHotZone > msBefore + 10, "Playhead must stream forward inside 24dp right hot zone ($msBefore -> $msHotZone)")
        val playXHotZone = controller.viewport.xForTime(msHotZone.toFloat(), TimelineSurface.Docked)
        assertTrue(playXHotZone in -2f..(rulerBounds.width + 2f), "Playhead must stay inside visible canvas during hot-zone pan, got $playXHotZone")

        // Also test overshooting past right edge, then cancelling cleanly on release.
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(rulerBounds.width + 60f, rulerBounds.height / 2f))
        }
        mainClock.advanceTimeBy(180)
        val scrollOvershoot = controller.viewport.scrollX(TimelineSurface.Docked)
        assertTrue(scrollOvershoot > scrollHotZone + 10f)
        val playXOvershoot = controller.viewport.xForTime(controller.playheadMs.toFloat(), TimelineSurface.Docked)
        assertTrue(playXOvershoot in -2f..(rulerBounds.width + 2f), "Clamped seek must keep playhead inside [0, width], got $playXOvershoot")

        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput { release() }
        mainClock.advanceTimeBy(240)
        assertEquals(scrollOvershoot, controller.viewport.scrollX(TimelineSurface.Docked), 0.1f, "Edge auto-pan must cancel cleanly on release")

        // 2. Under playCurrentSlideOnly lock when slide 1 IS zoomed wider than the viewport:
        //    holding right hot zone pans up to slide 1's ownEnd, stops there, and never jumps to slide 2.
        runOnIdle {
            controller.updatePresentedLocation("s1-entrance-and-dissolve", sceneIndex = 1, beatIndex = 0)
            controller.playCurrentSlideOnly = true
        }
        val s1Own = assertNotNull(controller.activeSlideOwnTimeRange())
        runOnIdle {
            controller.viewport.zoomToRange(s1Own.first, s1Own.first + ((s1Own.second - s1Own.first) / 2), paddingFraction = 0.05f, surface = TimelineSurface.Docked)
            controller.seekToMs(s1Own.first + 50)
        }
        mainClock.advanceTimeBy(100)
        val zoomedLockStartScroll = controller.viewport.scrollX(TimelineSurface.Docked)
        assertTrue(controller.viewport.xForTime(s1Own.second.toFloat(), TimelineSurface.Docked) > rulerBounds.width, "ownEnd must start off-screen right")

        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(rulerBounds.width * 0.4f, rulerBounds.height / 2f))
            press()
            moveTo(Offset(rulerBounds.width + 80f, rulerBounds.height / 2f))
        }
        mainClock.advanceTimeBy(1_500)
        val zoomedLockEndScroll = controller.viewport.scrollX(TimelineSurface.Docked)
        assertTrue(zoomedLockEndScroll > zoomedLockStartScroll + 30f, "Zoomed This-slide edge pan must scroll toward ownEnd")
        assertEquals(1, controller.currentPresentedSceneIndex, "Zoomed This-slide edge pan must never escape slide 1")
        assertEquals(s1Own.second, controller.playheadMs, "Zoomed This-slide edge pan must settle at exact ownEnd")
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput { release() }
        mainClock.advanceTimeBy(100)

        // 3. Under playCurrentSlideOnly lock when slide 0 fits on screen, dragging past edge does NOT pan neighbor slides into view.
        runOnIdle {
            controller.updatePresentedLocation("s0-single-cut", sceneIndex = 0, beatIndex = 0)
            controller.playCurrentSlideOnly = true
            controller.viewport.zoomToRange(0, 600, paddingFraction = 0.2f, surface = TimelineSurface.Docked)
        }
        // The slide change reveals the slide with a 200 ms Layout animation; let it finish first.
        mainClock.advanceTimeBy(300)
        assertFalse(controller.viewport.isMovingAnywhere)
        val lockedScrollBefore = controller.viewport.scrollX(TimelineSurface.Docked)
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(rulerBounds.width * 0.4f, rulerBounds.height / 2f))
            press()
            moveTo(Offset(rulerBounds.width + 80f, rulerBounds.height / 2f))
        }
        mainClock.advanceTimeBy(200)
        assertEquals(lockedScrollBefore, controller.viewport.scrollX(TimelineSurface.Docked), 0.5f)
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput { release() }
        mainClock.advanceTimeBy(100)

        // 4. Plain click inside the 24dp left hot zone (no drag) AND dragging INWARD from inside the left hot zone
        //    must NEVER trigger leftward edge auto-pan.
        runOnIdle {
            controller.playCurrentSlideOnly = false
            controller.viewport.setZoomDpPerMs(0.6f, anchorX = 0f, surface = TimelineSurface.Docked)
            controller.viewport.scrollHorizontallyTo(120f, TimelineSurface.Docked)
        }
        mainClock.advanceTimeBy(100)
        val clickHotZoneScrollBefore = controller.viewport.scrollX(TimelineSurface.Docked)
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(10f, rulerBounds.height / 2f))
            press()
        }
        mainClock.advanceTimeBy(200)
        assertEquals(clickHotZoneScrollBefore, controller.viewport.scrollX(TimelineSurface.Docked), 0.1f, "Plain press inside 24dp hot zone must never auto-pan")
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput { release() }
        mainClock.advanceTimeBy(60)
        val expectedClickedMs = controller.viewport.timeForX(10f, TimelineSurface.Docked).roundToInt().coerceAtLeast(0)
        assertTrue(abs(controller.playheadMs - expectedClickedMs) <= 2, "Expected ~$expectedClickedMs, got ${controller.playheadMs}")

        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(10f, rulerBounds.height / 2f))
            press()
            moveTo(Offset(20f, rulerBounds.height / 2f))
        }
        mainClock.advanceTimeBy(200)
        assertEquals(clickHotZoneScrollBefore, controller.viewport.scrollX(TimelineSurface.Docked), 0.1f, "Dragging inward from left hot zone must never pan left")
        onNodeWithTag("ciacola-doc-timeline-ruler", useUnmergedTree = true).performMouseInput { release() }
        mainClock.advanceTimeBy(60)
    }

    @Test
    fun edgeAutoPanHelpersAndStageOverlaySlideFilterBehaveCleanly() {
        // 1. Direct unit checks for computeEdgeAutoPanSpeedPxPerSec (hotZone=24, min=96, max=1200).
        assertEquals(0f, computeEdgeAutoPanSpeedPxPerSec(24f, 800f, 24f, 96f, 1200f), 0.01f)
        assertEquals(0f, computeEdgeAutoPanSpeedPxPerSec(776f, 800f, 24f, 96f, 1200f), 0.01f)
        assertEquals(-96f, computeEdgeAutoPanSpeedPxPerSec(24f - 0.001f, 800f, 24f, 96f, 1200f), 0.5f)
        assertEquals(96f, computeEdgeAutoPanSpeedPxPerSec(776f + 0.001f, 800f, 24f, 96f, 1200f), 0.5f)
        assertEquals(-1200f, computeEdgeAutoPanSpeedPxPerSec(-500f, 800f, 24f, 96f, 1200f), 0.1f)
        assertEquals(1200f, computeEdgeAutoPanSpeedPxPerSec(1500f, 800f, 24f, 96f, 1200f), 0.1f)

        // 2. Direct unit checks for canEdgeAutoPanInDirection.
        val store = DeckDocumentStore(multiEdgeCaseDocument(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.viewport.contentDurationMs = controller.snapshot.snapshot.totalDurationMs.coerceAtLeast(1)
        controller.viewport.updateSurfaceMetrics(TimelineSurface.Docked, widthPx = 800f, surfaceDensity = 1f)
        controller.viewport.setZoomDpPerMs(0.6f, anchorX = 0f, surface = TimelineSurface.Docked)
        controller.viewport.scrollHorizontallyTo(0f, TimelineSurface.Docked)
        val oneX = Density(1f)
        assertFalse(canEdgeAutoPanInDirection(controller, TimelineSurface.Docked, oneX, 800f, -100f))
        assertTrue(canEdgeAutoPanInDirection(controller, TimelineSurface.Docked, oneX, 800f, 100f))
        controller.viewport.scrollHorizontallyTo(controller.viewport.maxScrollX(TimelineSurface.Docked), TimelineSurface.Docked)
        assertFalse(canEdgeAutoPanInDirection(controller, TimelineSurface.Docked, oneX, 800f, 100f))
        assertTrue(canEdgeAutoPanInDirection(controller, TimelineSurface.Docked, oneX, 800f, -100f))

        // 3. Stage overlay off-slide suppression.
        val s2BuildRef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.sceneIndex == 1 }
        assertFalse(isTrackRefVisibleOnPresentedSlide(s2BuildRef, presentedSceneIndex = 0, presentedSlideId = "s0-single-cut"))
        assertTrue(isTrackRefVisibleOnPresentedSlide(s2BuildRef, presentedSceneIndex = 1, presentedSlideId = "s1-entrance-and-dissolve"))
    }

    @Test
    fun locationBadgeFormatsEntranceUnderThisSlideLock() {
        val store = DeckDocumentStore(multiEdgeCaseDocument(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("s1-entrance-and-dissolve", sceneIndex = 1, beatIndex = 0)
        val own = assertNotNull(controller.activeSlideOwnTimeRange())

        val unlockedBadge = timelinePlayheadLocation(
            snapshot = controller.snapshot.snapshot,
            timeMs = own.first,
            activeSubLoopId = null,
            fallbackIndex = Storyboard.Index(1, 0),
            sceneBeatsCountProvider = { idx -> controller.snapshot.snapshot.slides[idx].beatCount },
            playCurrentSlideOnly = false,
        ).readoutLabel()
        assertTrue(unlockedBadge == "Slide 1 → 2", "Unlocked entrance badge must name both slides, got $unlockedBadge")

        val lockedBadge = timelinePlayheadLocation(
            snapshot = controller.snapshot.snapshot,
            timeMs = own.first,
            activeSubLoopId = null,
            fallbackIndex = Storyboard.Index(1, 0),
            sceneBeatsCountProvider = { idx -> controller.snapshot.snapshot.slides[idx].beatCount },
            playCurrentSlideOnly = true,
        ).readoutLabel()
        assertTrue(lockedBadge == "Slide 2 · entrance", "Locked entrance badge must stay on slide 2, got $lockedBadge")
    }
}

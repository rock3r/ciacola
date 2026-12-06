package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.qa.findSkiaLayer
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.EventQueue
import java.awt.Point
import java.awt.Window as AwtWindow
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseWheelEvent
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Realistic Spectre E2E verification on `not-just-plain-text-2024` (136 slides, >80 tracks,
 * auto-defaulted to `Slide` scope, with MagicMove transitions and beat-0 entrances).
 */
class NjptTimelineScrubbingSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun QaStudio.rulerScreenPoint(ruler: AutomatorNode, timeMs: Int): Point =
        rulerPoint(ruler, timeMs, targetWindow = window, surface = TimelineSurface.Docked)

    private suspend fun QaStudio.dragElementAndSample(
        targetWindow: AwtWindow,
        startScreen: Point,
        endScreen: Point,
        steps: Int = 28,
        stepDelayMs: Long = 16L,
        onStep: suspend (stepIndex: Int) -> Unit,
    ) {
        val input = inputFor(targetWindow)
        input.mouseMove(startScreen.x, startScreen.y)
        delay(24)
        input.mousePress(InputEvent.BUTTON1_DOWN_MASK)
        try {
            delay(20)
            onStep(0)
            for (i in 1..steps) {
                val x = startScreen.x + (endScreen.x - startScreen.x) * i / steps
                val y = startScreen.y + (endScreen.y - startScreen.y) * i / steps
                input.mouseMove(x, y)
                delay(stepDelayMs)
                onStep(i)
            }
        } finally {
            input.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
        }
        delay(80)
    }

    private suspend fun QaStudio.dragRulerAndSample(
        startScreen: Point,
        endScreen: Point,
        steps: Int = 28,
        stepDelayMs: Long = 16L,
        onStep: suspend (stepIndex: Int) -> Unit,
    ) = dragElementAndSample(
        targetWindow = window,
        startScreen = startScreen,
        endScreen = endScreen,
        steps = steps,
        stepDelayMs = stepDelayMs,
        onStep = onStep,
    )

    @Test
    fun altScrollZoomAndHorizontalScrollOnNotJustPlainText2024(): Unit =
        runSpectreTest(timeout = 180.seconds) {
            val studio = qa.launchStudio(
                deckId = "not-just-plain-text-2024",
                timelineDocked = true,
                timelineExpanded = true,
            )
            with(studio) {
                val ruler = openTimeline()
                assertEquals("not-just-plain-text-2024", activeDeck.id)
                assertEquals(TimelineTrackFilterMode.CurrentSlide, controller.trackFilterMode)

                // Switch to `All` scope so the whole 136-slide deck is laid out for zoom + pan checks.
                automator.click(automator.waitForNode(tag = "ciacola-timeline-filter-all", timeout = 5.seconds))
                settle()
                assertEquals(TimelineTrackFilterMode.AllSlides, controller.trackFilterMode)

                val rulerBounds = checkNotNull(ruler.boundsOnScreen)
                val anchorScreen = Point(
                    rulerBounds.x + (rulerBounds.width * 0.42f).roundToInt(),
                    rulerBounds.y + rulerBounds.height / 2,
                )
                val scale = pixelScale(window).toFloat()
                val localAnchorPx = (anchorScreen.x - rulerBounds.x) * scale

                // Anchor time near ~40% across the deck by scrolling into the interior first.
                onUi {
                    controller.viewport.zoomToRange(12_000, 32_000, paddingFraction = 0.05f, surface = TimelineSurface.Docked)
                }
                settle()

                val dpBeforeZoomIn = controller.viewport.dpPerMs
                val anchorTimeBeforeZoomIn = controller.viewport.timeForX(localAnchorPx, TimelineSurface.Docked)
                capture("njpt-01a-before-alt-zoom.png")
                repeat(4) {
                    awtWheel(anchorScreen, KeyEvent.VK_ALT, -1)
                    delay(35)
                }
                settle()

                val dpAfterZoomIn = controller.viewport.dpPerMs
                val anchorTimeAfterZoomIn = controller.viewport.timeForX(localAnchorPx, TimelineSurface.Docked)
                val expectedDpAfterZoomIn = dpBeforeZoomIn * exp(4f * 0.15f)
                assertEquals(
                    expectedDpAfterZoomIn,
                    dpAfterZoomIn,
                    absoluteTolerance = expectedDpAfterZoomIn * 0.06f,
                    message = "4x Alt+scroll(-1) must zoom by exact single-pass exp(0.6) factor ($dpBeforeZoomIn -> $dpAfterZoomIn)",
                )
                assertTrue(
                    abs(anchorTimeAfterZoomIn - anchorTimeBeforeZoomIn) <= 60f,
                    "Cursor anchor time drifted during Alt+scroll zoom-in: $anchorTimeBeforeZoomIn -> $anchorTimeAfterZoomIn",
                )
                capture("njpt-01b-after-alt-zoom.png")

                // Alt+scroll down zooms back out smoothly while preserving anchor time.
                repeat(3) {
                    awtWheel(anchorScreen, KeyEvent.VK_ALT, 1)
                    delay(35)
                }
                settle()
                val dpAfterZoomOut = controller.viewport.dpPerMs
                val expectedDpAfterZoomOut = dpAfterZoomIn * exp(-3f * 0.15f)
                assertEquals(
                    expectedDpAfterZoomOut,
                    dpAfterZoomOut,
                    absoluteTolerance = expectedDpAfterZoomOut * 0.06f,
                    message = "3x Alt+scroll(+1) zoom-out must match single-pass exp(-0.45) factor ($dpAfterZoomIn -> $dpAfterZoomOut)",
                )
                assertTrue(
                    abs(controller.viewport.timeForX(localAnchorPx, TimelineSurface.Docked) - anchorTimeBeforeZoomIn) <= 60f,
                    "Cursor anchor time drifted during Alt+scroll zoom-out",
                )

                // Shift+scroll pans horizontally over the ruler AND over the track list.
                val scrollBeforeShiftRight = controller.viewport.scrollX(TimelineSurface.Docked)
                repeat(3) {
                    awtWheel(anchorScreen, KeyEvent.VK_SHIFT, 1)
                    delay(30)
                }
                settle()
                val scrollAfterShiftRight = controller.viewport.scrollX(TimelineSurface.Docked)
                assertTrue(
                    scrollAfterShiftRight > scrollBeforeShiftRight + 50f,
                    "Shift+scroll right must increase scrollX ($scrollBeforeShiftRight -> $scrollAfterShiftRight)",
                )

                val trackList = automator.waitForNode(tag = "ciacola-doc-timeline-track-list", timeout = 5.seconds)
                val trackBounds = checkNotNull(trackList.boundsOnScreen)
                val trackPoint = Point(
                    trackBounds.x + trackBounds.width / 2,
                    trackBounds.y + (trackBounds.height / 2).coerceAtMost(40),
                )
                repeat(2) {
                    awtWheel(trackPoint, KeyEvent.VK_SHIFT, -1)
                    delay(30)
                }
                settle()
                val scrollAfterTrackShiftLeft = controller.viewport.scrollX(TimelineSurface.Docked)
                assertTrue(
                    scrollAfterTrackShiftLeft < scrollAfterShiftRight,
                    "Shift+scroll left over tracks must decrease scrollX ($scrollAfterShiftRight -> $scrollAfterTrackShiftLeft)",
                )

                // Direct AWT MouseWheelEvent horizontal wheel (Shift-encoded horizontal scroll in AWT).
                val skiaLayer = checkNotNull(findSkiaLayer(window))
                val scrollBeforeAwtWheel = controller.viewport.scrollX(TimelineSurface.Docked)
                EventQueue.invokeAndWait {
                    val localPt = Point(anchorScreen).also { SwingUtilities.convertPointFromScreen(it, skiaLayer) }
                    skiaLayer.dispatchEvent(
                        MouseWheelEvent(
                            skiaLayer,
                            MouseWheelEvent.MOUSE_WHEEL,
                            System.currentTimeMillis(),
                            InputEvent.SHIFT_DOWN_MASK,
                            localPt.x,
                            localPt.y,
                            0,
                            false,
                            MouseWheelEvent.WHEEL_UNIT_SCROLL,
                            1,
                            2,
                        ),
                    )
                }
                settle()
                assertTrue(
                    controller.viewport.scrollX(TimelineSurface.Docked) > scrollBeforeAwtWheel,
                    "Direct AWT MouseWheelEvent horizontal scroll must pan timeline forward",
                )

                // Plain vertical wheel over the track list scrolls tracks vertically and leaves horizontal scrollX untouched.
                val scrollBeforeTrackVert = controller.viewport.scrollX(TimelineSurface.Docked)
                val visibleRowIds = controller.snapshot.snapshot.tracks.mapNotNull { row ->
                    val tag = "ciacola-doc-track-row-${row.trackId}"
                    val y = automator.findOneByTestTag(tag)?.boundsOnScreen?.y
                    if (y != null) tag to y else null
                }
                assertTrue(visibleRowIds.size >= 2, "Expected >= 2 visible track rows in All mode before vertical scroll")
                val (firstVisibleRowId, firstRowBeforeY) = visibleRowIds.first()
                val (lowerVisibleRowId, lowerRowBeforeY) = visibleRowIds.last()
                val storyIn = inputFor(window)
                storyIn.mouseMove(trackPoint.x, trackPoint.y)
                delay(20)
                repeat(4) {
                    storyIn.mouseWheel(2)
                    delay(24)
                }
                settle()
                assertEquals(
                    scrollBeforeTrackVert,
                    controller.viewport.scrollX(TimelineSurface.Docked),
                    0.5f,
                    "Plain vertical wheel over tracks must not pan horizontally",
                )
                val lowerAfterY = automator.findOneByTestTag(lowerVisibleRowId)?.boundsOnScreen?.y
                assertTrue(
                    lowerAfterY != null && lowerAfterY < lowerRowBeforeY,
                    "Plain vertical wheel must scroll visible lower row '$lowerVisibleRowId' upward ($lowerRowBeforeY -> $lowerAfterY)",
                )
                val firstRowAfterY = automator.findOneByTestTag(firstVisibleRowId)?.boundsOnScreen?.y
                assertTrue(
                    firstRowAfterY == null || firstRowAfterY < firstRowBeforeY,
                    "Plain vertical wheel must scroll top row '$firstVisibleRowId' upward ($firstRowBeforeY -> $firstRowAfterY)",
                )

                capture("njpt-01-zoom-and-scroll.png")

                // Exercise detached F6 Timeline window surface (Alt+scroll zoom + Shift+scroll pan).
                val detachedWin = openDetachedTimeline()
                val detachedRuler = automator.waitForNode(tag = "ciacola-doc-timeline-ruler", timeout = 5.seconds)
                val detachedBounds = checkNotNull(detachedRuler.boundsOnScreen)
                val detachedAnchor = Point(
                    detachedBounds.x + (detachedBounds.width * 0.45f).roundToInt(),
                    detachedBounds.y + detachedBounds.height / 2,
                )
                val detachedScale = pixelScale(detachedWin).toFloat()
                val detachedLocalX = (detachedAnchor.x - detachedBounds.x) * detachedScale
                val detachedDpBefore = controller.viewport.dpPerMs
                val detachedAnchorTimeBefore = controller.viewport.timeForX(detachedLocalX, TimelineSurface.Detached)
                repeat(4) {
                    awtWheel(detachedAnchor, KeyEvent.VK_ALT, -1)
                    delay(35)
                }
                settle()
                assertEquals(TimelineSurface.Detached, controller.viewport.activeSurface)
                val expectedDetachedDp = detachedDpBefore * exp(4f * 0.15f)
                assertEquals(
                    expectedDetachedDp,
                    controller.viewport.dpPerMs,
                    absoluteTolerance = expectedDetachedDp * 0.06f,
                    message = "Detached 4x Alt+scroll(-1) must match single-pass exp(0.6) factor",
                )
                assertTrue(
                    abs(controller.viewport.timeForX(detachedLocalX, TimelineSurface.Detached) - detachedAnchorTimeBefore) <= 80f,
                    "Detached Alt+scroll must preserve cursor anchor time",
                )
                val detachedScrollBefore = controller.viewport.scrollX(TimelineSurface.Detached)
                repeat(3) {
                    awtWheel(detachedAnchor, KeyEvent.VK_SHIFT, 1)
                    delay(30)
                }
                settle()
                assertTrue(
                    controller.viewport.scrollX(TimelineSurface.Detached) > detachedScrollBefore + 40f,
                    "Detached Shift+scroll must pan horizontally",
                )
                closeDetachedTimeline()
            }
        }

    @Test
    fun continuousScrubAcrossSlidesAndTransitionsInSlideAndAllModesHasZeroJumps(): Unit =
        runSpectreTest(timeout = 180.seconds) {
            val studio = qa.launchStudio(
                deckId = "not-just-plain-text-2024",
                timelineDocked = true,
                timelineExpanded = true,
            )
            with(studio) {
                val ruler = openTimeline()
                val snap = controller.snapshot.snapshot
                assertEquals(TimelineTrackFilterMode.CurrentSlide, controller.trackFilterMode)

                // Frame slides 12..16 (including s014 -> s015 -> s016 MagicMove transitions) while in Slide mode.
                val startMs = snap.slides[12].startMs + 60
                val endMs = snap.slides[16].endMs - 60
                restOnBeat(sceneIndex = 12, frameIndex = 0)
                onUi {
                    controller.viewport.zoomToRange(snap.slides[12].startMs, snap.slides[16].endMs, paddingFraction = 0.06f, surface = TimelineSurface.Docked)
                }
                settle()

                suspend fun verifyForwardAndBackScrub(
                    modeLabel: String,
                    screenshotName: String,
                    midDragScreenshotName: String? = null,
                    lockedVertTag: String? = null,
                ) {
                    val lockedDpPerMs = controller.viewport.dpPerMs
                    val lockedScrollX = controller.viewport.scrollX(TimelineSurface.Docked)
                    val lockedVertY = lockedVertTag?.let {
                        checkNotNull(automator.waitForNode(tag = it, timeout = 5.seconds).boundsOnScreen).y
                    }
                    val pStart = rulerScreenPoint(ruler, startMs)
                    val pEnd = rulerScreenPoint(ruler, endMs)
                    assertTrue(pEnd.x - pStart.x >= 120, "$modeLabel: expected wide drag span, got ${pStart.x}..${pEnd.x}")

                    var prevMs = Int.MIN_VALUE
                    val seenScenes = mutableSetOf<Int>()
                    dragRulerAndSample(pStart, pEnd, steps = 28, stepDelayMs = 16L) { step ->
                        val ms = controller.playheadMs
                        seenScenes += controller.currentPresentedSceneIndex
                        assertTrue(
                            ms >= prevMs,
                            "$modeLabel forward step $step went backward: $prevMs -> $ms",
                        )
                        prevMs = ms
                        assertEquals(lockedDpPerMs, controller.viewport.dpPerMs, 1e-5f, "$modeLabel forward zoom jumped at step $step")
                        assertEquals(lockedScrollX, controller.viewport.scrollX(TimelineSurface.Docked), 0.5f, "$modeLabel forward scroll jumped at step $step")
                        if (lockedVertY != null && lockedVertTag != null) {
                            val currentY = checkNotNull(automator.findOneByTestTag(lockedVertTag)?.boundsOnScreen).y
                            assertTrue(
                                abs(currentY - lockedVertY) <= 2,
                                "$modeLabel forward step $step yanked list state ($lockedVertY -> $currentY)",
                            )
                        }
                        if (midDragScreenshotName != null && step == 14) {
                            capture(midDragScreenshotName)
                        }
                    }
                    assertTrue(seenScenes.size >= 3, "$modeLabel forward scrub must cross >= 3 slides, saw $seenScenes")

                    // Pause briefly while released, verify no release-teleportation.
                    delay(200)
                    settle()
                    assertEquals(lockedDpPerMs, controller.viewport.dpPerMs, 1e-5f, "$modeLabel post-forward zoom jumped")
                    assertEquals(lockedScrollX, controller.viewport.scrollX(TimelineSurface.Docked), 0.5f, "$modeLabel post-forward scroll jumped")
                    if (lockedVertY != null && lockedVertTag != null) {
                        val postY = checkNotNull(automator.findOneByTestTag(lockedVertTag)?.boundsOnScreen).y
                        assertTrue(abs(postY - lockedVertY) <= 2, "$modeLabel post-forward yanked list state ($lockedVertY -> $postY)")
                    }

                    // Now drag backward across those slides & transitions.
                    var prevBackMs = Int.MAX_VALUE
                    val seenBackScenes = mutableSetOf<Int>()
                    dragRulerAndSample(pEnd, pStart, steps = 28, stepDelayMs = 16L) { step ->
                        val ms = controller.playheadMs
                        seenBackScenes += controller.currentPresentedSceneIndex
                        assertTrue(
                            ms <= prevBackMs,
                            "$modeLabel backward step $step went forward: $prevBackMs -> $ms",
                        )
                        prevBackMs = ms
                        assertEquals(lockedDpPerMs, controller.viewport.dpPerMs, 1e-5f, "$modeLabel backward zoom jumped at step $step")
                        assertEquals(lockedScrollX, controller.viewport.scrollX(TimelineSurface.Docked), 0.5f, "$modeLabel backward scroll jumped at step $step")
                        if (lockedVertY != null && lockedVertTag != null) {
                            val currentY = checkNotNull(automator.findOneByTestTag(lockedVertTag)?.boundsOnScreen).y
                            assertTrue(
                                abs(currentY - lockedVertY) <= 2,
                                "$modeLabel backward step $step yanked list state ($lockedVertY -> $currentY)",
                            )
                        }
                    }
                    assertTrue(seenBackScenes.size >= 3, "$modeLabel backward scrub must cross >= 3 slides, saw $seenBackScenes")
                    delay(220)
                    settle()
                    assertEquals(lockedDpPerMs, controller.viewport.dpPerMs, 1e-5f, "$modeLabel post-release zoom jumped")
                    assertEquals(lockedScrollX, controller.viewport.scrollX(TimelineSurface.Docked), 0.5f, "$modeLabel post-release scroll jumped")
                    if (lockedVertY != null && lockedVertTag != null) {
                        val postY = checkNotNull(automator.findOneByTestTag(lockedVertTag)?.boundsOnScreen).y
                        assertTrue(abs(postY - lockedVertY) <= 2, "$modeLabel post-release yanked list state ($lockedVertY -> $postY)")
                    }
                    capture(screenshotName)
                }

                verifyForwardAndBackScrub(
                    modeLabel = "SlideMode",
                    screenshotName = "njpt-02-slide-mode-scrub.png",
                    midDragScreenshotName = "njpt-02a-mid-drag-slide-mode.png",
                )

                // Slide mode boundary check: drop & settle mid-way inside a MagicMove transition (s014 -> s015)
                // and verify ZERO release teleportation / zero suppressAutoFrameFromScrub clearing.
                val s13Trans = controller.snapshot.transitionHeaders.first { it.fromSceneIndex == 13 && it.segmentMs > 0 }
                val transMidMs = s13Trans.startMs + s13Trans.segmentMs / 2
                val dpBeforeTransDrop = controller.viewport.dpPerMs
                val scrollBeforeTransDrop = controller.viewport.scrollX(TimelineSurface.Docked)
                dragRulerAndSample(
                    rulerScreenPoint(ruler, snap.slides[12].startMs + 80),
                    rulerScreenPoint(ruler, transMidMs),
                    steps = 16,
                    stepDelayMs = 16L,
                ) {}
                delay(300)
                settle()
                assertEquals(13, controller.currentPresentedSceneIndex, "Mid-transition release must keep scene 13")
                assertTrue(
                    controller.playheadMs in s13Trans.startMs..(s13Trans.startMs + s13Trans.segmentMs),
                    "Mid-transition playhead must not snap after release (got ${controller.playheadMs})",
                )
                assertEquals(dpBeforeTransDrop, controller.viewport.dpPerMs, 1e-5f, "Mid-transition release teleported zoom")
                assertEquals(scrollBeforeTransDrop, controller.viewport.scrollX(TimelineSurface.Docked), 0.5f, "Mid-transition release teleported scroll")

                // Slide mode boundary check: drop & settle at exact Frame.Start (ownStart, frac == 0f) on Slide 2 (s003).
                // Zoom in close enough around the seam (~1dp/ms) and advance 1pt if needed so integer screen
                // rounding never drops onto ownStart - 1ms (the tail of Slide 1).
                val s2Bar = snap.slides[2]
                val s2OwnStart = s2Bar.startMs + s2Bar.overlapInMs
                onUi {
                    controller.viewport.zoomToRange((s2OwnStart - 250).coerceAtLeast(0), s2OwnStart + 450, paddingFraction = 0.04f, surface = TimelineSurface.Docked)
                }
                settle()
                val dpAtS2Drop = controller.viewport.dpPerMs
                val scrollAtS2Drop = controller.viewport.scrollX(TimelineSurface.Docked)
                val targetDropPt = rulerScreenPoint(ruler, s2OwnStart).let { pt ->
                    val bounds = checkNotNull(ruler.boundsOnScreen)
                    val scale = studio.pixelScale(studio.window)
                    if (controller.viewport.timeForX(((pt.x - bounds.x) * scale).toFloat(), TimelineSurface.Docked) < s2OwnStart.toFloat()) {
                        java.awt.Point(pt.x + 1, pt.y)
                    } else {
                        pt
                    }
                }
                dragRulerAndSample(
                    rulerScreenPoint(ruler, s2OwnStart + 250),
                    targetDropPt,
                    steps = 14,
                    stepDelayMs = 16L,
                ) {}
                delay(300)
                settle()
                assertEquals(2, controller.currentPresentedSceneIndex, "Exact Frame.Start release must keep scene 2")
                assertEquals("s003", elementController.activeSlideId, "Element inspector must stay on s003 at Frame.Start")
                assertEquals(dpAtS2Drop, controller.viewport.dpPerMs, 1e-5f, "Exact Frame.Start release teleported zoom")
                assertEquals(scrollAtS2Drop, controller.viewport.scrollX(TimelineSurface.Docked), 0.5f, "Exact Frame.Start release teleported scroll")

                // Switch to `All` mode and verify multi-slide scrub neither teleports viewport nor yanks listState.
                automator.click(automator.waitForNode(tag = "ciacola-timeline-filter-all", timeout = 5.seconds))
                settle()
                assertEquals(TimelineTrackFilterMode.AllSlides, controller.trackFilterMode)
                val trackListBoundsAll = checkNotNull(
                    automator.waitForNode(tag = "ciacola-doc-timeline-track-list", timeout = 5.seconds).boundsOnScreen,
                )
                val anchoredRowTag = checkNotNull(
                    controller.snapshot.snapshot.tracks.firstNotNullOfOrNull { row ->
                        val tag = "ciacola-doc-track-row-${row.trackId}"
                        val b = automator.findOneByTestTag(tag)?.boundsOnScreen
                        if (b != null && b.y >= trackListBoundsAll.y && b.y + b.height <= trackListBoundsAll.y + trackListBoundsAll.height) {
                            tag
                        } else {
                            null
                        }
                    },
                ) { "Expected a fully visible track row in All mode to assert listState stability" }
                onUi {
                    controller.viewport.zoomToRange(snap.slides[12].startMs, snap.slides[16].endMs, paddingFraction = 0.06f, surface = TimelineSurface.Docked)
                }
                settle()
                verifyForwardAndBackScrub(
                    modeLabel = "AllMode",
                    screenshotName = "njpt-03-all-mode-scrub.png",
                    lockedVertTag = anchoredRowTag,
                )

                // Verify frame-clock edge auto-pan when holding pointer in the 24dp inner left hot zone.
                onUi {
                    controller.viewport.zoomToRange(snap.slides[13].startMs, snap.slides[14].endMs, paddingFraction = 0.04f, surface = TimelineSurface.Docked)
                }
                settle()
                val rulerBounds = checkNotNull(ruler.boundsOnScreen)
                val insidePt = rulerScreenPoint(ruler, snap.slides[13].startMs + 200)
                val holdInnerHotZonePt = Point(rulerBounds.x + 8, insidePt.y)
                val panIn = inputFor(window)
                panIn.mouseMove(insidePt.x, insidePt.y)
                delay(20)
                panIn.mousePress(InputEvent.BUTTON1_DOWN_MASK)
                try {
                    delay(40)
                    val scrollBeforeHold = controller.viewport.scrollX(TimelineSurface.Docked)
                    val msAtPress = controller.playheadMs
                    panIn.mouseMove(holdInnerHotZonePt.x, holdInnerHotZonePt.y)
                    automator.waitUntil(
                        description = "Holding still inside 24dp left hot zone auto-pans left via frame clock",
                        timeout = 3.seconds,
                    ) {
                        controller.viewport.scrollX(TimelineSurface.Docked) < scrollBeforeHold - 25f &&
                            controller.playheadMs < msAtPress - 60
                    }
                    capture("njpt-08-edge-auto-pan-mid-drag.png")
                } finally {
                    panIn.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
                }
                settle()
            }
        }

    @Test
    fun thisSlideLockClampsAcrossTransitionsAndBeat0EntranceWithoutTeleporting(): Unit =
        runSpectreTest(timeout = 180.seconds) {
            val studio = qa.launchStudio(
                deckId = "not-just-plain-text-2024",
                timelineDocked = true,
                timelineExpanded = true,
            )
            with(studio) {
                val ruler = openTimeline()
                val snap = controller.snapshot.snapshot

                suspend fun verifyLockedSlideBounds(
                    sceneIndex: Int,
                    screenshotName: String,
                ) {
                    onUi { controller.playCurrentSlideOnly = false }
                    settle()
                    restOnBeat(sceneIndex = sceneIndex, frameIndex = 0)
                    assertEquals(sceneIndex, controller.currentPresentedSceneIndex)

                    val own = assertNotNull(controller.activeSlideOwnTimeRange())
                    val slideBar = snap.slides[sceneIndex]
                    // Frame neighboring slides on both sides so dragging past ownStart / ownEnd crosses
                    // incoming/outgoing transitions and reaches outside the slide's bounds on the ruler.
                    val windowStart = (slideBar.startMs - 800).coerceAtLeast(0)
                    val windowEnd = (slideBar.endMs + 800).coerceAtMost(snap.totalDurationMs)
                    onUi {
                        controller.viewport.zoomToRange(windowStart, windowEnd, paddingFraction = 0.02f, surface = TimelineSurface.Docked)
                    }
                    settle()

                    automator.click(automator.waitForNode(tag = "ciacola-timeline-this-slide-only", timeout = 5.seconds))
                    settle()
                    assertTrue(controller.playCurrentSlideOnly, "This slide lock must be active")

                    val rulerBounds = checkNotNull(ruler.boundsOnScreen)
                    val midPoint = rulerScreenPoint(ruler, (own.first + own.second) / 2)
                    val farLeftPoint = Point(rulerBounds.x - 100, midPoint.y)
                    val farRightPoint = Point(rulerBounds.x + rulerBounds.width + 100, midPoint.y)
                    val expectedSlideId = store.document.slides.filterNot { it.skipped }[sceneIndex].id

                    // Drag ~100px past left edge (across incoming transition / beat-0 entrance & ruler bound).
                    dragRulerAndSample(midPoint, farLeftPoint, steps = 24, stepDelayMs = 16L) { step ->
                        assertEquals(
                            sceneIndex,
                            controller.currentPresentedSceneIndex,
                            "Slide $sceneIndex left drag teleported at step $step (playhead=${controller.playheadMs})",
                        )
                        assertTrue(
                            controller.playheadMs in own.first..own.second,
                            "Slide $sceneIndex left drag escaped own range $own: ${controller.playheadMs}",
                        )
                    }
                    delay(280)
                    settle()
                    assertEquals(sceneIndex, controller.currentPresentedSceneIndex, "Slide $sceneIndex teleported after left release")
                    assertEquals(own.first, controller.playheadMs, "100px past left edge must clamp to exact ownStart")
                    assertEquals(expectedSlideId, elementController.activeSlideId, "Inspector must stay on $expectedSlideId at ownStart")
                    assertTrue(
                        automator.findByText("Slide ${sceneIndex + 1} of", exact = false).isNotEmpty(),
                        "App Bar / Timeline must stay on Slide ${sceneIndex + 1} at ownStart",
                    )
                    if (sceneIndex == 2) {
                        assertTrue(
                            // The playhead readout says where it is in words (#250).
                            automator.findByText("Slide 3 · entrance", exact = false).isNotEmpty(),
                            "Locked beat-0 entrance readout must say 'Slide 3 · entrance'",
                        )
                        capture("njpt-05-this-slide-locked-beat0-entrance-left.png")

                        // Transport checks while clamped at Frame.Start (ownStart) on Slide 3 (s003):
                        // Prev beat must stay blocked; Next beat must step into Beat 0; Play must play Slide 3!
                        automator.click(automator.waitForNode(tag = "ciacola-timeline-prev-beat", timeout = 5.seconds))
                        delay(200)
                        settle()
                        assertEquals(2, controller.currentPresentedSceneIndex, "Prev beat at ownStart must not escape to Slide 2")
                        assertEquals(own.first, controller.playheadMs)

                        automator.click(automator.waitForNode(tag = "ciacola-timeline-next-beat", timeout = 5.seconds))
                        automator.waitUntil(description = "Next beat advances into Beat 0 of Slide 3", timeout = 5.seconds) {
                            controller.playheadMs > own.first && controller.currentPresentedSceneIndex == 2
                        }
                        settle()
                        assertEquals(2, controller.currentPresentedSceneIndex)
                        assertEquals(0, controller.currentPresentedBeatIndex)

                        // Drag back to ownStart, press Play, and verify playback stays inside Slide 3.
                        dragRulerAndSample(midPoint, farLeftPoint, steps = 16, stepDelayMs = 16L) {}
                        delay(200)
                        settle()
                        assertEquals(own.first, controller.playheadMs)
                        automator.click(automator.waitForNode(tag = "ciacola-timeline-play", timeout = 5.seconds))
                        automator.waitUntil(description = "This-slide Play reaches Beat 2 on Slide 3", timeout = 6.seconds) {
                            !controller.isPlaying && controller.currentPresentedBeatIndex >= 1
                        }
                        settle()
                        assertEquals(2, controller.currentPresentedSceneIndex, "Play from ownStart must stay on Slide 3")
                    }

                    // Drag ~100px past right edge (across outgoing transition & ruler bound).
                    dragRulerAndSample(midPoint, farRightPoint, steps = 24, stepDelayMs = 16L) { step ->
                        assertEquals(
                            sceneIndex,
                            controller.currentPresentedSceneIndex,
                            "Slide $sceneIndex right drag teleported at step $step (playhead=${controller.playheadMs})",
                        )
                        assertTrue(
                            controller.playheadMs in own.first..own.second,
                            "Slide $sceneIndex right drag escaped own range $own: ${controller.playheadMs}",
                        )
                    }
                    delay(280)
                    settle()
                    assertEquals(sceneIndex, controller.currentPresentedSceneIndex, "Slide $sceneIndex teleported after right release")
                    assertEquals(own.second, controller.playheadMs, "100px past right edge must clamp to exact ownEnd")
                    assertEquals(expectedSlideId, elementController.activeSlideId)
                    assertFalse(controller.isScrubbingRuler)

                    capture(screenshotName)

                    // Verify Next beat, Prev beat, and Play stay locked inside this slide even when resting at ownEnd.
                    automator.click(automator.waitForNode(tag = "ciacola-timeline-next-beat", timeout = 5.seconds))
                    delay(200)
                    settle()
                    assertEquals(sceneIndex, controller.currentPresentedSceneIndex, "Next beat at ownEnd must not cross into next slide")
                    assertEquals(own.second, controller.playheadMs, "Next beat at ownEnd must remain clamped at ownEnd")

                    automator.click(automator.waitForNode(tag = "ciacola-timeline-prev-beat", timeout = 5.seconds))
                    automator.waitUntil(description = "Prev beat from ownEnd steps backward inside Slide $sceneIndex", timeout = 5.seconds) {
                        controller.playheadMs < own.second && controller.currentPresentedSceneIndex == sceneIndex
                    }
                    settle()
                    assertEquals(sceneIndex, controller.currentPresentedSceneIndex)

                    dragRulerAndSample(midPoint, farRightPoint, steps = 16, stepDelayMs = 16L) {}
                    delay(200)
                    settle()
                    assertEquals(own.second, controller.playheadMs)
                    automator.click(automator.waitForNode(tag = "ciacola-timeline-play", timeout = 5.seconds))
                    automator.waitUntil(description = "Play from ownEnd stays within Slide $sceneIndex", timeout = 6.seconds) {
                        !controller.isPlaying
                    }
                    settle()
                    assertEquals(sceneIndex, controller.currentPresentedSceneIndex, "Play from ownEnd must not advance into next slide")
                }

                // 1. Slide 14 (s015): 4 beats + incoming 500ms magicMove + outgoing 600ms magicMove.
                verifyLockedSlideBounds(sceneIndex = 14, screenshotName = "njpt-04-this-slide-locked-s015.png")

                // 2. Slide 2 (s003): multi-beat + beat-0 entrance (Frame.Start -> Value(0)).
                verifyLockedSlideBounds(sceneIndex = 2, screenshotName = "njpt-06-this-slide-locked-beat0-entrance-right.png")
            }
        }

    @Test
    fun collapsedBarScrollZoomAndHeaderDragScrubOnNotJustPlainText2024(): Unit =
        runSpectreTest(timeout = 180.seconds) {
            val studio = qa.launchStudio(
                deckId = "not-just-plain-text-2024",
                timelineDocked = true,
                timelineExpanded = false,
            )
            with(studio) {
                settle()
                val segments = automator.waitForNode(tag = "ciacola-timeline-header-segments", timeout = 5.seconds)
                // The collapsed bar has no scope control (#185); frame the whole deck directly.
                onUi { controller.setTrackFilter(TimelineTrackFilterMode.AllSlides) }
                settle()

                val bounds = checkNotNull(segments.boundsOnScreen)
                val anchorScreen = Point(bounds.x + (bounds.width * 0.45f).roundToInt(), bounds.y + bounds.height / 2)
                val scale = pixelScale(window).toFloat()
                val localAnchorPx = (anchorScreen.x - bounds.x) * scale

                onUi {
                    controller.viewport.zoomToRange(10_000, 35_000, paddingFraction = 0.04f, surface = TimelineSurface.Docked)
                }
                settle()

                val dpBefore = controller.viewport.dpPerMs
                val anchorTimeBefore = controller.viewport.timeForX(localAnchorPx, TimelineSurface.Docked)
                repeat(4) {
                    awtWheel(anchorScreen, KeyEvent.VK_ALT, -1)
                    delay(35)
                }
                settle()
                val expectedCollapsedDp = dpBefore * exp(4f * 0.15f)
                assertEquals(
                    expectedCollapsedDp,
                    controller.viewport.dpPerMs,
                    absoluteTolerance = expectedCollapsedDp * 0.06f,
                    message = "Collapsed bar 4x Alt+scroll(-1) must match single-pass exp(0.6) factor",
                )
                assertTrue(
                    abs(controller.viewport.timeForX(localAnchorPx, TimelineSurface.Docked) - anchorTimeBefore) <= 80f,
                    "Collapsed bar Alt+scroll must preserve cursor anchor time",
                )

                val scrollBefore = controller.viewport.scrollX(TimelineSurface.Docked)
                repeat(3) {
                    awtWheel(anchorScreen, KeyEvent.VK_SHIFT, 1)
                    delay(30)
                }
                settle()
                assertTrue(controller.viewport.scrollX(TimelineSurface.Docked) > scrollBefore + 40f, "Collapsed bar Shift+scroll must pan")

                val startPt = Point(bounds.x + 40, bounds.y + bounds.height / 2)
                val endPt = Point(bounds.x + (bounds.width * 0.72f).roundToInt(), bounds.y + bounds.height / 2)
                var prevMs = Int.MIN_VALUE
                dragRulerAndSample(startPt, endPt, steps = 20, stepDelayMs = 16L) { step ->
                    assertTrue(controller.playheadMs >= prevMs, "Collapsed header scrub step $step went backward")
                    prevMs = controller.playheadMs
                }
                delay(200)
                settle()
                assertTrue(controller.playheadMs > 10_000, "Collapsed header drag must scrub forward, got ${controller.playheadMs}")
                capture("njpt-07-collapsed-bar-scrub.png")
            }
        }
}

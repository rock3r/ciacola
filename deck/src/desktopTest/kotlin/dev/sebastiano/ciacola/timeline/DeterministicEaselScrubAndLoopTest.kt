package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.studio.TimelineAnimaticSyncEffects
import dev.sebastiano.ciacola.studio.isLiveLoopPreviewActive
import dev.sebastiano.ciacola.studio.rememberFreeLoopClockMillis
import dev.sebastiano.ciacola.studio.timelineLoopActivationOriginMillis
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(ExperimentalTestApi::class)
class DeterministicEaselScrubAndLoopTest {

    private fun ComposeUiTest.scrubTo(
        uiScope: CoroutineScope,
        animatic: Animatic,
        stateIndex: Int,
        fraction: Float,
    ) {
        lateinit var job: Job
        runOnIdle {
            job = uiScope.launch {
                animatic.seekToSegment(stateIndex, fraction)
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            mainClock.advanceTimeByFrame()
            job.isCompleted
        }
        waitForIdle()
    }

    @Test
    fun animaticSeekToSegmentScrubsCrossSlideOverlapAndSharedCardForwardAndBackwardDeterministically() =
        runComposeUiTest {
            lateinit var animatic: Animatic
            lateinit var uiScope: CoroutineScope
            val deck = buildFoundationTestStoryboard()

            setContent {
                uiScope = rememberCoroutineScope()
                animatic = rememberAnimatic(storyboard = { deck })
                Box(Modifier.size(960.dp, 540.dp)) {
                    Easel(animatic)
                }
            }

            waitForIdle()
            assertTrue(animatic.stateDescriptors.isNotEmpty(), "Expected populated stateDescriptors")

            val scene0EndIdx = animatic.stateDescriptors.first {
                it.sceneIndex == 0 && it.isBoundaryEnd
            }.stateIndex

            // Early in cross-slide MagicMove (0.10f), outgoing eyebrow is visible; late (0.90f), incoming eyebrow is visible.
            scrubTo(uiScope, animatic, scene0EndIdx, 0.10f)
            assertEquals(scene0EndIdx, animatic.activeFromStateIndex)
            assertEquals(0.10f, animatic.activeFraction, absoluteTolerance = 0.02f)
            onNodeWithText("FOUNDATION / PROVISIONAL").assertIsDisplayed()

            scrubTo(uiScope, animatic, scene0EndIdx, 0.90f)
            onNodeWithText("SHARED ELEMENT / PROVISIONAL").assertIsDisplayed()

            // Settling to Scene 1 Frame 0 unmounts Scene 0 cleanly without residual nodes.
            val scene1Frame0Idx = animatic.stateDescriptors.first {
                it.sceneIndex == 1 && it.frameIndex == 0 && !it.isBoundaryStart && !it.isBoundaryEnd
            }.stateIndex
            scrubTo(uiScope, animatic, scene1Frame0Idx, 0f)
            assertEquals(0, onAllNodesWithText("FOUNDATION / PROVISIONAL").fetchSemanticsNodes().size)

            // Scrub S2:B0 -> B1 shared-card segment forward to 25%, forward to 75%, then BACKWARD to 25%!
            scrubTo(uiScope, animatic, scene1Frame0Idx, 0.25f)
            val boundsAt25Forward: Rect = onNodeWithTag("doc-node-foundation-shared-card").fetchSemanticsNode().boundsInRoot

            scrubTo(uiScope, animatic, scene1Frame0Idx, 0.75f)
            val boundsAt75: Rect = onNodeWithTag("doc-node-foundation-shared-card").fetchSemanticsNode().boundsInRoot
            assertNotEquals(boundsAt25Forward.left, boundsAt75.left, "Shared card should move/expand between 25% and 75%")

            // Scrub BACKWARD to 25% without settling — must match 25% forward!
            scrubTo(uiScope, animatic, scene1Frame0Idx, 0.25f)
            val boundsAt25Backward: Rect = onNodeWithTag("doc-node-foundation-shared-card").fetchSemanticsNode().boundsInRoot
            assertEquals(boundsAt25Forward.left, boundsAt25Backward.left, absoluteTolerance = 2f)
        }

    @Test
    fun renderSessionScrubsAmbientMeshDeterministicallyViaMasterPlayheadMillis() = runComposeUiTest {
        var playheadMs by mutableLongStateOf(0L)
        val store = createLoadedTestDeckStore()

        setContent {
            val session = remember {
                RenderSession.forPresent(
                    store = store,
                    freeClockMillis = { 999L },
                    masterPlayheadMillis = { playheadMs },
                )
            }
            val sb = rememberDocumentStoryboard(
                session = session,
                config = DocumentRenderConfig(
                    themeName = "dark",
                    specimens = AllDocumentDecks.foundation.specimens,
                ),
            )
            Box(Modifier.size(320.dp, 180.dp).testTag("mesh-scrub")) {
                Easel(
                    rememberAnimatic(
                        initialIndex = Storyboard.Index(2, 0),
                        storyboard = { sb },
                    ),
                )
            }
        }
        waitForIdle()
        val atZero = onNodeWithTag("mesh-scrub").captureToImage().toPixelMap()

        runOnIdle { playheadMs = 1_500L }
        waitForIdle()
        val atQuarter = onNodeWithTag("mesh-scrub").captureToImage().toPixelMap()

        runOnIdle { playheadMs = 0L }
        waitForIdle()
        val backToZero = onNodeWithTag("mesh-scrub").captureToImage().toPixelMap()

        var diffZeroQuarter = 0
        var diffZeroReturn = 0
        for (y in 0 until atZero.height step 4) {
            for (x in 0 until atZero.width step 4) {
                val c0 = atZero[x, y]
                val cq = atQuarter[x, y]
                val cr = backToZero[x, y]
                if (abs(c0.red - cq.red) > 0.02f || abs(c0.green - cq.green) > 0.02f || abs(c0.blue - cq.blue) > 0.02f) {
                    diffZeroQuarter++
                }
                if (abs(c0.red - cr.red) > 0.01f || abs(c0.green - cr.green) > 0.01f || abs(c0.blue - cr.blue) > 0.01f) {
                    diffZeroReturn++
                }
            }
        }
        assertTrue(diffZeroQuarter > 10, "Scrubbing masterPlayheadMillis 0 -> 1500ms must move ambient mesh")
        assertEquals(0, diffZeroReturn, "Scrubbing masterPlayheadMillis back to 0ms must reproduce exact frame")
    }

    @Test
    fun rememberFreeLoopClockMillis_advancesRememberedRenderSessionWithoutRecreatingIt() = runComposeUiTest {
        mainClock.autoAdvance = false
        val store = createLoadedTestDeckStore()
        var sessionCreations = 0
        var liveSession: RenderSession? = null

        setContent {
            val freeClockState = rememberFreeLoopClockMillis(deckKey = "deck-a", animate = true)
            liveSession = remember(store) {
                sessionCreations++
                RenderSession.forPresent(
                    store = store,
                    freeClockMillis = { freeClockState.longValue },
                )
            }
        }

        mainClock.advanceTimeByFrame()
        val session = requireNotNull(liveSession)
        assertEquals(0L, session.loopMillis("demo/loop", declaredPeriodMs = 5_000L))

        mainClock.advanceTimeBy(300L)
        mainClock.advanceTimeByFrame()
        val elapsed = session.loopMillis("demo/loop", declaredPeriodMs = 5_000L)
        assertTrue(elapsed >= 200L, "Remembered RenderSession must observe live free-clock ticks, got ${elapsed}ms")
        assertEquals(1, sessionCreations, "Advancing the free clock must not recreate the RenderSession")
    }

    @Test
    fun singleBeatSlideLoopPlaybackRemainsControllableByTransportToggle() = runComposeUiTest {
        mainClock.autoAdvance = false
        val observedLoopMs = mutableListOf<Long>()
        val registry = deckSpecimens {
            specimen("demo.singleBeatLoop", label = "Single Beat Loop") {
                val pulse = loop(name = "pulse", label = "Pulse", periodMs = 2_000L)
                content {
                    observedLoopMs += pulse()
                }
            }
        }
        val doc = DeckDocument(
            id = "single-beat-loop",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "spec1",
                            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
                            specimen = SpecimenPayload(ref = "demo.singleBeatLoop"),
                        ),
                    ),
                ),
            ),
        )
        val store = createLoadedTestDeckStore(doc)
        val controller = DocumentTimelineController(store = store, specimens = registry).apply {
            playCurrentSlideOnly = true
        }

        setContent {
            val freeClock = rememberFreeLoopClockMillis(
                deckKey = doc.id,
                animate = isLiveLoopPreviewActive(isStudioOpen = true, timelineController = controller),
            )
            val session = remember(store) {
                RenderSession.forPresent(
                    store = store,
                    freeClockMillis = { freeClock.longValue },
                    masterPlayheadMillis = {
                        if (isLiveLoopPreviewActive(isStudioOpen = true, timelineController = controller)) {
                            null
                        } else {
                            controller.playheadMs.toLong()
                        }
                    },
                    loopActivationOriginMillis = { loopId, rawMs ->
                        timelineLoopActivationOriginMillis(
                            isStudioOpen = true,
                            timelineController = controller,
                            loopId = loopId,
                            rawMs = rawMs,
                        )
                    },
                )
            }
            val sb = rememberDocumentStoryboard(
                session = session,
                config = DocumentRenderConfig(specimens = registry),
            )
            val animatic = rememberAnimatic(
                initialIndex = Storyboard.Index(0, 0),
                storyboard = { sb },
            )
            val scope = rememberCoroutineScope()
            TimelineAnimaticSyncEffects(
                timelineController = controller,
                animatic = animatic,
                appScope = scope,
            )
            Box(Modifier.size(480.dp, 270.dp)) {
                Easel(animatic)
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        val ownRange = controller.activeSlideOwnTimeRange()!!
        assertEquals(0 to 2_000, ownRange, "Single-beat 2000ms loop slide should expand to 2000ms")
        assertFalse(controller.isPlaying)
        assertFalse(controller.previewLoopsLive)

        // Pressing Play advances playheadMs smoothly along the 2000ms timeline span first (without skipping into previewLoopsLive).
        observedLoopMs.clear()
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(1_000L)
        mainClock.advanceTimeByFrame()
        waitForIdle()

        assertTrue(controller.isPlaying, "Transport must stay Playing mid-sweep")
        assertFalse(controller.previewLoopsLive, "Must drive loop via master playhead during timeline sweep, not previewLoopsLive")
        assertTrue(
            controller.playheadMs in 800..1_200,
            "Playhead must advance at ~1x speed through single-beat slide span, got ${controller.playheadMs}ms",
        )
        assertTrue(
            observedLoopMs.any { it in 200L..1_300L },
            "Loop must observe intermediate masterPlayheadMillis samples during sweep: $observedLoopMs",
        )

        // Advancing past endMs completes the timeline sweep and transitions cleanly into continuous previewLoopsLive.
        mainClock.advanceTimeBy(1_200L)
        mainClock.advanceTimeByFrame()
        waitForIdle()

        assertEquals(2_000, controller.playheadMs, "Playhead must reach slide endMs cleanly")
        assertTrue(
            observedLoopMs.any { it >= 1_800L },
            "Loop must cover the full [0..periodMs] cycle during timeline sweep: $observedLoopMs",
        )
        assertTrue(controller.isPlaying, "Transport must stay in Playing state for infinite loop after endMs")
        assertTrue(controller.previewLoopsLive, "Infinite loop must transition into previewLoopsLive after endMs")

        // Pressing Play/Pause again pauses playback and stops the loop preview it started without snapping playheadMs back.
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertFalse(controller.isPlaying, "Second transport click must pause single-beat loop playback")
        assertFalse(controller.previewLoopsLive, "Pausing transport must stop the loop preview it started")
        assertEquals(2_000, controller.playheadMs, "Pausing must not snap playheadMs backwards")
    }

    @Test
    fun multiBeatSlideLoopPlaybackContinuesLoopPreviewPastLastBeatUntilPausedOrNavigated() = runComposeUiTest {
        mainClock.autoAdvance = false
        val observedLoopMs = mutableListOf<Long>()
        val registry = deckSpecimens {
            specimen("demo.multiBeatLoop", label = "Multi Beat Loop") {
                val pulse = loop(name = "pulse", label = "Pulse", periodMs = 2_000L)
                content {
                    observedLoopMs += pulse()
                }
            }
        }
        val doc = DeckDocument(
            id = "multi-beat-loop",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(
                        BeatSpec(),
                        BeatSpec(),
                    ),
                    nodes = listOf(
                        NodeSpec(
                            id = "spec1",
                            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
                            specimen = SpecimenPayload(ref = "demo.multiBeatLoop"),
                            builds = listOf(
                                Build.Enter(
                                    beat = 1,
                                    effect = "fade",
                                    durationMs = 500,
                                ),
                            ),
                        ),
                    ),
                ),
                SlideSpec(
                    id = "s2",
                    beats = listOf(BeatSpec()),
                ),
            ),
        )
        val store = createLoadedTestDeckStore(doc)
        val controller = DocumentTimelineController(store = store, specimens = registry).apply {
            playCurrentSlideOnly = true
        }
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope

        setContent {
            val freeClock = rememberFreeLoopClockMillis(
                deckKey = doc.id,
                animate = isLiveLoopPreviewActive(isStudioOpen = true, timelineController = controller),
            )
            val session = remember(store) {
                RenderSession.forPresent(
                    store = store,
                    freeClockMillis = { freeClock.longValue },
                    masterPlayheadMillis = {
                        if (isLiveLoopPreviewActive(isStudioOpen = true, timelineController = controller)) {
                            null
                        } else {
                            controller.playheadMs.toLong()
                        }
                    },
                    loopActivationOriginMillis = { loopId, rawMs ->
                        timelineLoopActivationOriginMillis(
                            isStudioOpen = true,
                            timelineController = controller,
                            loopId = loopId,
                            rawMs = rawMs,
                        )
                    },
                )
            }
            val sb = rememberDocumentStoryboard(
                session = session,
                config = DocumentRenderConfig(specimens = registry),
            )
            animatic = rememberAnimatic(
                initialIndex = Storyboard.Index(0, 0),
                storyboard = { sb },
            )
            scope = rememberCoroutineScope()
            TimelineAnimaticSyncEffects(
                timelineController = controller,
                animatic = animatic,
                appScope = scope,
            )
            Box(Modifier.size(480.dp, 270.dp)) {
                Easel(animatic)
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        val ownRange = controller.activeSlideOwnTimeRange()!!
        // Beat 0 hold (1500) + Beat 1 fade (500) + Beat 1 hold (1500) - 1 (non-last slide) = 3499ms.
        assertEquals(0 to 3_499, ownRange)

        // Press Play in `This slide` mode on Beat 0: Beat 0 hold must NOT be skipped!
        observedLoopMs.clear()
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(800L)
        mainClock.advanceTimeByFrame()
        waitForIdle()

        assertTrue(controller.isPlaying)
        assertFalse(controller.previewLoopsLive, "previewLoopsLive must stay false during Beat 0 hold")
        assertTrue(
            controller.playheadMs in 650..950,
            "Play must play through Beat 0 hold rather than skipping, got ${controller.playheadMs}ms",
        )
        assertEquals(Storyboard.Index(0, 0), animatic.currentIndex, "Stage must still be on Beat 0 during Beat 0 hold")

        // Advance into Beat 1's 500ms build [1500..2000): stage must scrub mid-build rather than jumping!
        mainClock.advanceTimeBy(950L)
        mainClock.advanceTimeByFrame()
        waitForIdle()

        assertTrue(controller.isPlaying)
        assertFalse(controller.previewLoopsLive)
        assertTrue(
            controller.playheadMs in 1_600..1_900,
            "Playhead must glide through Beat 1 build [1500..2000), got ${controller.playheadMs}ms",
        )
        assertEquals(0, animatic.activeFromStateIndex)
        assertTrue(
            animatic.activeFraction in 0.1f..0.9f,
            "Stage must render Beat 1 build mid-segment, got fraction=${animatic.activeFraction}",
        )

        // Advance into Beat 1's 1500ms hold [2000..3499]: playhead glides along Beat 1 hold, NOT frozen on Beat 1 start.
        mainClock.advanceTimeBy(1_000L)
        mainClock.advanceTimeByFrame()
        waitForIdle()

        assertTrue(controller.isPlaying)
        assertFalse(controller.previewLoopsLive)
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "Stage must settle on Beat 1 during Beat 1 hold")
        assertTrue(
            controller.playheadMs in 2_500..2_950,
            "Playhead must glide through Beat 1 hold without snapping backwards, got ${controller.playheadMs}ms",
        )

        // Advance past ownRange.second (3499ms): full loop [0..2000] observed, then transitions into previewLoopsLive.
        mainClock.advanceTimeBy(1_000L)
        mainClock.advanceTimeByFrame()
        waitForIdle()

        assertEquals(ownRange.second, controller.playheadMs)
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex)
        assertTrue(observedLoopMs.any { it >= 1_800L }, "Must observe full [0..periodMs] loop sweep: $observedLoopMs")
        assertTrue(controller.isPlaying, "Play on multi-beat infinite-loop slide must stay Playing past endMs")
        assertTrue(controller.previewLoopsLive, "Multi-beat infinite-loop slide must enable previewLoopsLive after endMs")

        // Pausing stops playback and disables the loop preview it turned on without snapping playheadMs back.
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertFalse(controller.isPlaying)
        assertFalse(controller.previewLoopsLive)
        assertEquals(ownRange.second, controller.playheadMs)

        // Starting again at endMs rewinds to startMs (Beat 0), sweeps to endMs, and navigating to s2 stops preview cleanly.
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(400L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(controller.isPlaying)
        assertFalse(controller.previewLoopsLive)
        assertTrue(
            controller.playheadMs in 250..600,
            "Restarting Play at endMs must rewind to Beat 0 and sweep forward, got ${controller.playheadMs}ms",
        )

        mainClock.advanceTimeBy(3_500L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(controller.isPlaying)
        assertTrue(controller.previewLoopsLive)

        lateinit var navJob: Job
        runOnIdle {
            navJob = scope.launch {
                animatic.advance(AdvanceDirection.Forward)
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            mainClock.advanceTimeByFrame()
            navJob.isCompleted
        }
        waitForIdle()
        assertEquals(1, animatic.currentIndex.sceneIndex)
        assertFalse(controller.isPlaying, "Navigating off slide must stop This-slide loop playback")
        assertFalse(controller.previewLoopsLive, "Navigating off slide must restore previewLoopsLive = false")
    }

    @Test
    fun allModePlaybackAdvancesSmoothlyAcrossSlidesHoldsAndTransitionsWithoutSkipping() = runComposeUiTest {
        mainClock.autoAdvance = false
        val registry = deckSpecimens { }
        val doc = DeckDocument(
            id = "all-mode-playback",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "card1",
                            frame = FrameSpec(100.0, 100.0, 300.0, 200.0),
                            builds = listOf(Build.Enter(beat = 1, effect = "fade", durationMs = 400)),
                        ),
                    ),
                    transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 500),
                ),
                SlideSpec(
                    id = "s2",
                    beats = listOf(BeatSpec()),
                ),
            ),
        )
        val store = createLoadedTestDeckStore(doc)
        val controller = DocumentTimelineController(store = store, specimens = registry).apply {
            playCurrentSlideOnly = false
        }
        lateinit var animatic: Animatic

        setContent {
            val session = remember(store) { RenderSession.forPresent(store) }
            val sb = rememberDocumentStoryboard(
                session = session,
                config = DocumentRenderConfig(specimens = registry),
            )
            animatic = rememberAnimatic(
                initialIndex = Storyboard.Index(0, 0),
                storyboard = { sb },
            )
            val scope = rememberCoroutineScope()
            TimelineAnimaticSyncEffects(
                timelineController = controller,
                animatic = animatic,
                appScope = scope,
            )
            Box(Modifier.size(480.dp, 270.dp)) {
                Easel(animatic)
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        val snap = controller.snapshot.snapshot
        val totalMs = snap.totalDurationMs
        val transitionSpan = snap.stateSpans.first { it.isBoundary && it.sceneIndex == 0 }
        assertTrue(totalMs > transitionSpan.startMs + transitionSpan.durationMs)

        // Start playback in All mode from t = 0.
        runOnIdle { controller.togglePlayback() }

        // 1. Inside Slide 0 Beat 0 hold [0..1500): must NOT skip straight to Beat 1 or Slide 2.
        mainClock.advanceTimeBy(800L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(controller.isPlaying)
        assertTrue(controller.playheadMs in 650..950, "Expected Beat 0 hold playhead ~800ms, got ${controller.playheadMs}")
        assertEquals(Storyboard.Index(0, 0), animatic.currentIndex)

        // 2. Inside Slide 0 Beat 1 build [1500..1900): must scrub the build smoothly.
        mainClock.advanceTimeBy(900L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(controller.isPlaying)
        assertTrue(controller.playheadMs in 1_550..1_850, "Expected Beat 1 build playhead ~1700ms, got ${controller.playheadMs}")
        assertEquals(0, animatic.activeFromStateIndex)
        assertTrue(animatic.activeFraction in 0.05f..0.95f)

        // 3. Inside Slide 0 Beat 1 hold [1900..3400): must advance smoothly along the hold.
        mainClock.advanceTimeBy(900L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(controller.isPlaying)
        assertTrue(controller.playheadMs in 2_400..2_800, "Expected Beat 1 hold playhead ~2600ms, got ${controller.playheadMs}")
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex)

        // 4. Inside cross-slide transition: must scrub across Slide 0 -> Slide 1 transition.
        val targetInTrans = transitionSpan.startMs + transitionSpan.durationMs / 2
        mainClock.advanceTimeBy((targetInTrans - controller.playheadMs).toLong())
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(controller.isPlaying)
        assertTrue(
            controller.playheadMs in transitionSpan.startMs until (transitionSpan.startMs + transitionSpan.durationMs),
            "Expected playhead inside transition [${transitionSpan.startMs}..${transitionSpan.startMs + transitionSpan.durationMs}), got ${controller.playheadMs}",
        )
        assertEquals(transitionSpan.stateIndex, animatic.activeFromStateIndex)
        assertTrue(animatic.activeFraction > 0f)

        // 5. Complete playback through Slide 1 hold to totalDurationMs: must stop cleanly at totalMs.
        mainClock.advanceTimeBy((totalMs - controller.playheadMs + 300).toLong())
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertFalse(controller.isPlaying, "All-mode playback must stop cleanly at totalDurationMs")
        assertEquals(totalMs, controller.playheadMs)
        assertEquals(Storyboard.Index(1, 0), animatic.currentIndex)

        // 6. Pressing Play again at totalMs rewinds to 0 and starts smoothly; pausing stops cleanly.
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(300L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(controller.isPlaying)
        assertTrue(controller.playheadMs in 150..450, "Replaying from totalMs must rewind to 0, got ${controller.playheadMs}")
        assertEquals(0, animatic.currentIndex.sceneIndex)

        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertFalse(controller.isPlaying)
    }

    @Test
    fun slideTwoInfiniteLoopStartsAtZeroInComposeAndSharedLoopMaintainsContinuityAndClockSwitchSafety() =
        runComposeUiTest {
            var freeClockMs by mutableLongStateOf(2_953L)
            var masterPlayheadMs by mutableStateOf<Long?>(null)
            val observedLocal = mutableListOf<Long>()
            val observedShared = mutableListOf<Long>()

            val registry = dev.sebastiano.ciacola.document.deckSpecimens {
                specimen("demo.localInf", label = "Local Infinite") {
                    val pulse = loop(name = "pulse", label = "Pulse", periodMs = 2_000L, perNode = true)
                    content {
                        observedLocal += pulse()
                    }
                }
                specimen("demo.sharedInf", label = "Shared Infinite") {
                    val flow = loop(name = "flow", label = "Flow", periodMs = 4_000L, perNode = false)
                    content {
                        observedShared += flow()
                    }
                }
            }
            val doc = dev.sebastiano.ciacola.document.DeckDocument(
                id = "slide2-inf-loop",
                slides = listOf(
                    dev.sebastiano.ciacola.document.SlideSpec(
                        id = "s1",
                        beats = listOf(dev.sebastiano.ciacola.document.BeatSpec()),
                    ),
                    dev.sebastiano.ciacola.document.SlideSpec(
                        id = "s2",
                        beats = listOf(dev.sebastiano.ciacola.document.BeatSpec()),
                        nodes = listOf(
                            dev.sebastiano.ciacola.document.NodeSpec(
                                id = "n-local",
                                frame = dev.sebastiano.ciacola.document.FrameSpec(0.0, 0.0, 200.0, 200.0),
                                specimen = dev.sebastiano.ciacola.document.SpecimenPayload("demo.localInf"),
                            ),
                            dev.sebastiano.ciacola.document.NodeSpec(
                                id = "n-shared",
                                frame = dev.sebastiano.ciacola.document.FrameSpec(220.0, 0.0, 200.0, 200.0),
                                specimen = dev.sebastiano.ciacola.document.SpecimenPayload("demo.sharedInf"),
                            ),
                        ),
                    ),
                    dev.sebastiano.ciacola.document.SlideSpec(
                        id = "s3",
                        beats = listOf(dev.sebastiano.ciacola.document.BeatSpec()),
                        nodes = listOf(
                            dev.sebastiano.ciacola.document.NodeSpec(
                                id = "n-shared",
                                frame = dev.sebastiano.ciacola.document.FrameSpec(220.0, 0.0, 200.0, 200.0),
                                specimen = dev.sebastiano.ciacola.document.SpecimenPayload("demo.sharedInf"),
                            ),
                        ),
                    ),
                ),
            )
            val store = createLoadedTestDeckStore(doc)
            lateinit var animatic: Animatic
            lateinit var scope: CoroutineScope

            setContent {
                scope = rememberCoroutineScope()
                val session = remember(store) {
                    RenderSession.forPresent(
                        store = store,
                        freeClockMillis = { freeClockMs },
                        masterPlayheadMillis = { masterPlayheadMs },
                    )
                }
                val sb = rememberDocumentStoryboard(
                    session = session,
                    config = DocumentRenderConfig(specimens = registry),
                )
                animatic = rememberAnimatic(
                    initialIndex = Storyboard.Index(0, 0),
                    storyboard = { sb },
                )
                Box(Modifier.size(480.dp, 270.dp)) {
                    Easel(animatic)
                }
            }
            waitForIdle()
            assertEquals(0, animatic.currentIndex.sceneIndex)

            // Navigate to Slide 2 while freeClockMs is already 2953ms -> both infinite loops must start at 0ms!
            observedLocal.clear()
            observedShared.clear()
            val slide2Idx = animatic.stateDescriptors.first {
                it.sceneIndex == 1 && !it.isBoundaryStart && !it.isBoundaryEnd
            }.stateIndex
            scrubTo(scope, animatic, slide2Idx, 0f)
            assertEquals(0L, observedLocal.last(), "Slide 2 local infinite loop must start at 0ms, not freeClock 2953ms")
            assertEquals(0L, observedShared.last(), "Slide 2 shared infinite loop must start at 0ms")

            // Advance free clock by 600ms -> both read 600ms.
            runOnIdle { freeClockMs = 3_553L }
            waitForIdle()
            assertEquals(600L, observedLocal.last())
            assertEquals(600L, observedShared.last())

            // Navigate to Slide 3: shared loop stays mounted across transition overlap and continues at 600ms!
            val slide3Idx = animatic.stateDescriptors.first {
                it.sceneIndex == 2 && !it.isBoundaryStart && !it.isBoundaryEnd
            }.stateIndex
            scrubTo(scope, animatic, slide3Idx, 0f)
            assertEquals(600L, observedShared.last(), "Shared infinite loop must continue across Slide 2 -> Slide 3 without resetting")

            // Switch clock domain MasterPlayhead -> FreeClock: must start cleanly at 0ms, not subtract stale origin.
            runOnIdle { masterPlayheadMs = 1_200L }
            waitForIdle()
            assertEquals(0L, observedShared.last())
            runOnIdle { masterPlayheadMs = 1_500L }
            waitForIdle()
            assertEquals(300L, observedShared.last())
            runOnIdle {
                masterPlayheadMs = null
                freeClockMs = 9_000L
            }
            waitForIdle()
            // Reusing the old origin would read 3_800ms. The loop re-bases and keeps the 300ms it showed.
            assertEquals(300L, observedShared.last(), "Switching MasterPlayhead -> FreeClock must not reuse old origin")
        }

    @Test
    fun thisSlidePlaybackStopsCleanlyForFiniteLoopAndWhenSwitchingScope() = runComposeUiTest {
        mainClock.autoAdvance = false
        val registry = deckSpecimens {
            specimen("demo.finiteLoop", label = "Finite Loop") {
                loop(name = "once", label = "Once", periodMs = 2_000L, iterations = 1)
                content {}
            }
        }
        val doc = DeckDocument(
            id = "finite-loop-playback",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "spec1",
                            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
                            specimen = SpecimenPayload(ref = "demo.finiteLoop"),
                        ),
                    ),
                ),
            ),
        )
        val store = createLoadedTestDeckStore(doc)
        val controller = DocumentTimelineController(store = store, specimens = registry).apply {
            playCurrentSlideOnly = true
        }

        setContent {
            val session = remember(store) { RenderSession.forPresent(store) }
            val sb = rememberDocumentStoryboard(
                session = session,
                config = DocumentRenderConfig(specimens = registry),
            )
            val animatic = rememberAnimatic(
                initialIndex = Storyboard.Index(0, 0),
                storyboard = { sb },
            )
            val scope = rememberCoroutineScope()
            TimelineAnimaticSyncEffects(
                timelineController = controller,
                animatic = animatic,
                appScope = scope,
            )
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        // Finite loop (iterations = 1) sweeps [0..2000] and stops cleanly at endMs without enabling previewLoopsLive.
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(2_200L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(2_000, controller.playheadMs)
        assertFalse(controller.isPlaying, "Finite loop slide must stop playing at endMs")
        assertFalse(controller.previewLoopsLive, "Finite loop slide must not enter continuous previewLoopsLive")

        // Toggling playCurrentSlideOnly mid-playback cancels playback cleanly.
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(500L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(controller.isPlaying)
        runOnIdle { controller.playCurrentSlideOnly = false }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertFalse(controller.isPlaying, "Toggling playCurrentSlideOnly mid-playback must stop playback cleanly")
        assertFalse(controller.previewLoopsLive)
    }

    @Test
    fun nonFirstSlideWithBeatZeroEntrancePlaysEntranceAndHoldOnInitialAndReplay() = runComposeUiTest {
        mainClock.autoAdvance = false
        val registry = deckSpecimens { }
        val doc = DeckDocument(
            id = "slide2-beat0-entrance",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                ),
                SlideSpec(
                    id = "s2",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "card2",
                            frame = FrameSpec(100.0, 100.0, 300.0, 200.0),
                            builds = listOf(Build.Enter(beat = 0, effect = "fade", durationMs = 400)),
                        ),
                    ),
                ),
            ),
        )
        val store = createLoadedTestDeckStore(doc)
        val controller = DocumentTimelineController(store = store, specimens = registry).apply {
            playCurrentSlideOnly = true
        }
        lateinit var animatic: Animatic

        setContent {
            val session = remember(store) { RenderSession.forPresent(store) }
            val sb = rememberDocumentStoryboard(
                session = session,
                config = DocumentRenderConfig(specimens = registry),
            )
            animatic = rememberAnimatic(
                initialIndex = Storyboard.Index(1, 0),
                storyboard = { sb },
            )
            val scope = rememberCoroutineScope()
            TimelineAnimaticSyncEffects(
                timelineController = controller,
                animatic = animatic,
                appScope = scope,
            )
            Box(Modifier.size(480.dp, 270.dp)) {
                Easel(animatic)
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        val s2Range = controller.activeSlideOwnTimeRange()!!
        val s2StartStateIdx = animatic.stateDescriptors.first {
            it.sceneIndex == 1 && it.isBoundaryStart
        }.stateIndex

        // Park directly at Slide 2's Beat 0 entrance start (activeFrom = Frame.Start(s2), currentIndex.sceneIndex = 0!).
        runOnIdle { controller.seekToMs(s2Range.first, allowCrossSlide = true) }
        repeat(6) { mainClock.advanceTimeByFrame() }
        waitForIdle()
        assertEquals(s2StartStateIdx, animatic.activeFromStateIndex)

        // Pressing Play must sweep Slide 2's Beat 0 entrance [s2Start .. s2Start+400) -> Beat 0 hold, NOT play Slide 1 or abort!
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(220L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(controller.isPlaying, "Slide 2 Beat 0 entrance playback must stay active mid-entrance")
        assertTrue(
            controller.playheadMs in (s2Range.first + 100)..(s2Range.first + 350),
            "Playhead must sweep inside Slide 2 Beat 0 entrance, got ${controller.playheadMs}",
        )
        assertEquals(s2StartStateIdx, animatic.activeFromStateIndex)
        assertTrue(animatic.activeFraction in 0.1f..0.9f)

        // Finish Slide 2's Beat 0 hold to s2Range.second.
        mainClock.advanceTimeBy((s2Range.second - controller.playheadMs + 150).toLong())
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertFalse(controller.isPlaying)
        assertEquals(s2Range.second, controller.playheadMs)
        assertEquals(Storyboard.Index(1, 0), animatic.currentIndex)

        // Replaying from s2Range.second must rewind to s2Range.first and sweep Beat 0 entrance cleanly again.
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(220L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(controller.isPlaying, "Replaying Slide 2 from endMs must not abort at Frame.Start")
        assertTrue(
            controller.playheadMs in (s2Range.first + 100)..(s2Range.first + 350),
            "Replay must sweep Slide 2 Beat 0 entrance, got ${controller.playheadMs}",
        )
        assertEquals(s2StartStateIdx, animatic.activeFromStateIndex)
    }

    @Test
    fun manualSeekOrRulerScrubStopsSweepAndPostEndLiveLoopPlayback() = runComposeUiTest {
        mainClock.autoAdvance = false
        val registry = deckSpecimens {
            specimen("demo.scrubInterrupt", label = "Scrub Interrupt") {
                loop(name = "pulse", label = "Pulse", periodMs = 2_000L)
                content {}
            }
        }
        val doc = DeckDocument(
            id = "scrub-interrupt",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "spec1",
                            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
                            specimen = SpecimenPayload(ref = "demo.scrubInterrupt"),
                            builds = listOf(Build.Enter(beat = 1, effect = "fade", durationMs = 400)),
                        ),
                    ),
                ),
            ),
        )
        val store = createLoadedTestDeckStore(doc)
        val controller = DocumentTimelineController(store = store, specimens = registry).apply {
            playCurrentSlideOnly = true
        }
        lateinit var animatic: Animatic

        setContent {
            val session = remember(store) { RenderSession.forPresent(store) }
            val sb = rememberDocumentStoryboard(
                session = session,
                config = DocumentRenderConfig(specimens = registry),
            )
            animatic = rememberAnimatic(
                initialIndex = Storyboard.Index(0, 0),
                storyboard = { sb },
            )
            val scope = rememberCoroutineScope()
            TimelineAnimaticSyncEffects(
                timelineController = controller,
                animatic = animatic,
                appScope = scope,
            )
            Box(Modifier.size(480.dp, 270.dp)) {
                Easel(animatic)
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        // 1. Scrubbing during active sweep stops playback and keeps user's seek position.
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(600L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(controller.isPlaying)

        runOnIdle {
            controller.isScrubbingRuler = true
            controller.seekToMs(2_400)
        }
        mainClock.advanceTimeBy(200L)
        mainClock.advanceTimeByFrame()
        runOnIdle { controller.isScrubbingRuler = false }
        mainClock.advanceTimeBy(200L)
        mainClock.advanceTimeByFrame()
        waitForIdle()

        assertFalse(controller.isPlaying, "Ruler scrub mid-sweep must cancel playback")
        assertFalse(controller.isSweepingTimeline)
        assertEquals(2_400, controller.playheadMs, "Playback must not overwrite user's scrubbed playheadMs")

        // 2. Seeking during post-endMs previewLoopsLive cancels playback and turns off the previewLoopsLive it enabled.
        val endMs = controller.activeSlideOwnTimeRange()!!.second
        runOnIdle { controller.seekToMs(0) }
        repeat(6) { mainClock.advanceTimeByFrame() }
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy((endMs + 200).toLong())
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(controller.isPlaying)
        assertTrue(controller.previewLoopsLive)

        runOnIdle { controller.seekToMs(300) }
        repeat(6) { mainClock.advanceTimeByFrame() }
        waitForIdle()
        assertFalse(controller.isPlaying, "Header/ruler seek during post-endMs live loop must stop playback")
        assertFalse(controller.previewLoopsLive, "Seek after post-endMs must turn off playback-enabled previewLoopsLive")
        assertEquals(300, controller.playheadMs)
    }

    @Test
    fun playWithPreEnabledLiveLoopsSuspendsFreeClockDuringSweepAndHonorsMidSweepToggleOff() = runComposeUiTest {
        mainClock.autoAdvance = false
        val observedFiniteLoopMs = mutableListOf<Long>()
        val registry = deckSpecimens {
            specimen("demo.preLiveFinite", label = "Pre-Live Finite") {
                val once = loop(name = "once", label = "Once", periodMs = 2_000L, iterations = 1)
                content { observedFiniteLoopMs += once() }
            }
            specimen("demo.preLiveInf", label = "Pre-Live Infinite") {
                loop(name = "pulse", label = "Pulse", periodMs = 2_000L)
                content {}
            }
        }
        val doc = DeckDocument(
            id = "pre-live-loops",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "spec-fin",
                            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
                            specimen = SpecimenPayload(ref = "demo.preLiveFinite"),
                        ),
                    ),
                ),
                SlideSpec(
                    id = "s2",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "spec-inf",
                            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
                            specimen = SpecimenPayload(ref = "demo.preLiveInf"),
                        ),
                    ),
                ),
            ),
        )
        val store = createLoadedTestDeckStore(doc)
        val controller = DocumentTimelineController(store = store, specimens = registry).apply {
            playCurrentSlideOnly = true
            previewLoopsLive = true
        }
        lateinit var animatic: Animatic

        setContent {
            val freeClock = rememberFreeLoopClockMillis(
                deckKey = doc.id,
                animate = isLiveLoopPreviewActive(isStudioOpen = true, timelineController = controller),
            )
            val session = remember(store) {
                RenderSession.forPresent(
                    store = store,
                    freeClockMillis = { freeClock.longValue },
                    masterPlayheadMillis = {
                        if (isLiveLoopPreviewActive(isStudioOpen = true, timelineController = controller)) {
                            null
                        } else {
                            controller.playheadMs.toLong()
                        }
                    },
                    loopActivationOriginMillis = { loopId, rawMs ->
                        timelineLoopActivationOriginMillis(
                            isStudioOpen = true,
                            timelineController = controller,
                            loopId = loopId,
                            rawMs = rawMs,
                        )
                    },
                )
            }
            val sb = rememberDocumentStoryboard(
                session = session,
                config = DocumentRenderConfig(specimens = registry),
            )
            animatic = rememberAnimatic(
                initialIndex = Storyboard.Index(0, 0),
                storyboard = { sb },
            )
            val scope = rememberCoroutineScope()
            TimelineAnimaticSyncEffects(
                timelineController = controller,
                animatic = animatic,
                appScope = scope,
            )
            Box(Modifier.size(480.dp, 270.dp)) {
                Easel(animatic)
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        // Exhaust the finite loop under freeClock first while previewLoopsLive = true.
        mainClock.advanceTimeBy(2_200L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(1_999L, observedFiniteLoopMs.last())

        // Pressing Play on s1 (finite loop) with previewLoopsLive = true must suspend freeClock and replay 0..2000ms!
        observedFiniteLoopMs.clear()
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(500L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(controller.isPlaying)
        assertTrue(controller.isSweepingTimeline)
        assertFalse(isLiveLoopPreviewActive(isStudioOpen = true, timelineController = controller))
        assertTrue(
            observedFiniteLoopMs.any { it in 100L..800L },
            "Finite loop must replay from 0ms under masterPlayheadMillis during sweep even when previewLoopsLive=true: $observedFiniteLoopMs",
        )

        mainClock.advanceTimeBy(1_700L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertFalse(controller.isPlaying, "Finite loop slide must stop at endMs")
        assertFalse(controller.isSweepingTimeline)
        assertTrue(controller.previewLoopsLive, "Pre-enabled previewLoopsLive must be preserved when finite slide stops")

        // Switch to s2 (infinite loop) with previewLoopsLive=true, turn Loops OFF mid-sweep, then Pause after endMs -> no leak!
        val s2Range = controller.snapshot.snapshot.slides[1].let { it.startMs + it.overlapInMs to it.endMs }
        runOnIdle { controller.seekToMs(s2Range.first, allowCrossSlide = true) }
        repeat(6) { mainClock.advanceTimeByFrame() }
        waitForIdle()

        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(400L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(controller.isPlaying)

        runOnIdle { controller.previewLoopsLive = false }
        mainClock.advanceTimeBy(1_800L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertTrue(controller.isPlaying)
        assertTrue(controller.previewLoopsLive, "Infinite loop re-enters previewLoopsLive after endMs")

        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertFalse(controller.isPlaying)
        assertFalse(controller.previewLoopsLive, "Must not leak previewLoopsLive=true after user toggled Loops off mid-sweep")
    }

    @Test
    fun playbackSurvivesRapidSubCompTransitionAndCancelsOnStepBeatOrExternalStageAdvance() = runComposeUiTest {
        mainClock.autoAdvance = false
        val registry = deckSpecimens {
            specimen("demo.subCompTransition", label = "SubComp Transition") {
                loop(name = "pulse", label = "Pulse", periodMs = 2_000L)
                content {}
            }
        }
        val doc = DeckDocument(
            id = "subcomp-and-external-nav",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "spec1",
                            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
                            specimen = SpecimenPayload(ref = "demo.subCompTransition"),
                            builds = listOf(Build.Enter(beat = 1, effect = "fade", durationMs = 400)),
                        ),
                    ),
                ),
                SlideSpec(
                    id = "s2",
                    beats = listOf(BeatSpec()),
                ),
            ),
        )
        val store = createLoadedTestDeckStore(doc)
        val controller = DocumentTimelineController(store = store, specimens = registry).apply {
            playCurrentSlideOnly = false
        }
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope

        setContent {
            val session = remember(store) { RenderSession.forPresent(store) }
            val sb = rememberDocumentStoryboard(
                session = session,
                config = DocumentRenderConfig(specimens = registry),
            )
            animatic = rememberAnimatic(
                initialIndex = Storyboard.Index(0, 0),
                storyboard = { sb },
            )
            scope = rememberCoroutineScope()
            TimelineAnimaticSyncEffects(
                timelineController = controller,
                animatic = animatic,
                appScope = scope,
            )
            Box(Modifier.size(480.dp, 270.dp)) {
                Easel(animatic)
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        // 1. Rapid master playback -> enterLoopSubComp -> togglePlayback must NOT be killed by old master job's finally.
        val loopId = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
            .first()
            .loopId
        runOnIdle {
            controller.togglePlayback()
            controller.enterLoopSubComp(loopId)
            controller.togglePlayback()
        }
        repeat(4) { mainClock.advanceTimeByFrame() }
        waitForIdle()
        assertEquals(loopId, controller.activeSubCompLoopId)
        assertTrue(controller.isPlaying, "Loop Sub-Comp playback must survive async teardown of previous master playbackJob")

        // The loop's element enters on Beat 1, so opening the loop went there. Go back to the start.
        runOnIdle {
            controller.exitLoopSubComp()
            controller.seekToMs(0, allowCrossSlide = true)
        }
        repeat(6) { mainClock.advanceTimeByFrame() }
        waitForIdle()

        // 2. Step beat mid-playback cancels playback cleanly and advances stage to Beat 1 without queued scrub reverting it.
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(300L)
        mainClock.advanceTimeByFrame()
        assertTrue(controller.isPlaying)
        runOnIdle { controller.stepBeat(1) }
        mainClock.advanceTimeBy(600L)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertFalse(controller.isPlaying, "stepBeat mid-playback must stop playback")
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "stepBeat must complete advancing to Beat 1")

        // 3. External animatic.advance in All mode cancels playback cleanly without being yanked back.
        runOnIdle { controller.seekToMs(0, allowCrossSlide = true) }
        repeat(6) { mainClock.advanceTimeByFrame() }
        waitForIdle()
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(300L)
        mainClock.advanceTimeByFrame()
        assertTrue(controller.isPlaying)

        lateinit var advJob: Job
        runOnIdle {
            advJob = scope.launch { animatic.advance(AdvanceDirection.Forward) }
        }
        waitUntil(timeoutMillis = 5_000) {
            mainClock.advanceTimeByFrame()
            advJob.isCompleted
        }
        waitForIdle()
        assertFalse(controller.isPlaying, "External animatic.advance in All mode must stop playback")
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "Playback must not yank stage back from external advance")

        // 4. External animatic.advance(Forward) mid-build (same activeFromStateIndex/activeToStateIndex endpoints!)
        //    must still be detected via fraction divergence and stop playback rather than getting cancelled.
        val midBuildMs = controller.snapshot.beatHeader("s1", 1)!!.startMs + 200
        runOnIdle {
            controller.playCurrentSlideOnly = false
            controller.seekToMs(midBuildMs, allowCrossSlide = true)
        }
        repeat(6) { mainClock.advanceTimeByFrame() }
        waitForIdle()
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(50L)
        mainClock.advanceTimeByFrame()
        assertTrue(controller.isPlaying)

        lateinit var midBuildAdvJob: Job
        runOnIdle {
            midBuildAdvJob = scope.launch { animatic.advance(AdvanceDirection.Forward) }
        }
        waitUntil(timeoutMillis = 5_000) {
            mainClock.advanceTimeByFrame()
            midBuildAdvJob.isCompleted
        }
        waitForIdle()
        assertFalse(controller.isPlaying, "External animatic.advance mid-build with identical endpoints must stop playback")
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "Mid-build external advance must finish reaching Beat 1")
    }
}

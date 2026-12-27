package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Slot
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.resolveTransitionDirection
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

@OptIn(ExperimentalTestApi::class)
class TimelineUxPolishTest {

    private fun multiSlideDeckWithStaticAndMotionSlides(): DeckDocument {
        val slide1 = SlideSpec(
            id = "slide-motion",
            title = "Motion Slide",
            beats = listOf(
                BeatSpec(notes = "Intro"),
                BeatSpec(
                    notes = "Morph words",
                    phases = Phases(
                        exit = Timing(delayMs = 0, durationMs = 200, curve = Curve.Preset("easeIn")),
                        move = Timing(delayMs = 80, durationMs = 420, curve = Curve.Preset("easeOut")),
                        enter = Timing(delayMs = 150, durationMs = 350, curve = Curve.Preset("easeInOut")),
                    ),
                ),
            ),
            nodes = listOf(
                NodeSpec(
                    id = "headline",
                    frame = FrameSpec(x = 120.0, y = 100.0, w = 960.0, h = 120.0),
                    text = TextPayload(
                        value = RichTextValue.Plain("Story begins with text"),
                        style = "title",
                        morph = TextMorphSpec(by = MorphBy.Word),
                    ),
                    builds = listOf(
                        Build.Change(
                            beat = 1,
                            id = "headline-morph",
                            set = buildJsonObject {
                                putJsonObject("text") { put("value", "Story live with motion") }
                            },
                            morph = TextMorphSpec(by = MorphBy.Word),
                        ),
                    ),
                ),
            ),
            transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 500),
        )
        val slide2 = SlideSpec(
            id = "slide-static",
            title = "Static Slide",
            beats = listOf(BeatSpec(notes = "No motion here")),
            nodes = listOf(
                NodeSpec(
                    id = "static-label",
                    frame = FrameSpec(x = 120.0, y = 100.0, w = 600.0, h = 80.0),
                    text = TextPayload(value = RichTextValue.Plain("Pure static slide")),
                ),
            ),
            transition = TransitionSpec(type = TransitionType.None),
        )
        val slide3 = SlideSpec(
            id = "slide-late",
            title = "Late Motion Slide",
            beats = listOf(BeatSpec(), BeatSpec()),
            nodes = listOf(
                NodeSpec(
                    id = "late-card",
                    frame = FrameSpec(x = 160.0, y = 180.0, w = 500.0, h = 200.0),
                    text = TextPayload(value = RichTextValue.Plain("Late reveal")),
                    builds = listOf(Build.Enter(beat = 1, id = "late-in", effect = "fade")),
                ),
            ),
        )
        return DeckDocument(
            id = "timeline-ux-test",
            title = "Timeline UX Test",
            slides = listOf(slide1, slide2, slide3),
        )
    }

    @Test
    fun humanFragmentLabelsCleanRawAddressesAndDisambiguateDuplicates() {
        val slots = listOf(
            Slot(address = "-begins#0", startMs = 0, durationMs = 200, curve = Curve.EaseOut, phase = SlotPhase.Exit),
            Slot(address = "with#0", startMs = 80, durationMs = 400, curve = Curve.EaseOut, phase = SlotPhase.Move),
            Slot(address = "live#0", startMs = 150, durationMs = 350, curve = Curve.EaseOut, phase = SlotPhase.Enter),
            Slot(address = "the#0", startMs = 100, durationMs = 300, curve = Curve.EaseOut, phase = SlotPhase.Move),
            Slot(address = "the#1", startMs = 160, durationMs = 300, curve = Curve.EaseOut, phase = SlotPhase.Move),
        )
        val leaving = listOf("-begins#0")
        val counts = computeFragmentBaseTokenCounts(slots, leaving)

        fun fmt(slot: Slot) = formatHumanFragmentLabel(
            address = slot.address,
            phase = slot.phase,
            isLeaving = slot.address in leaving,
            duplicateCountForBaseToken = counts[extractFragmentBaseToken(slot.address, slot.address in leaving)] ?: 1,
        )

        val exitFmt = fmt(slots[0])
        assertEquals("\"begins\" (exit)", exitFmt.displayLabel)
        assertEquals("-begins#0", exitFmt.rawAddress)

        val moveFmt = fmt(slots[1])
        assertEquals("\"with\" (move)", moveFmt.displayLabel)

        val enterFmt = fmt(slots[2])
        assertEquals("\"live\" (enter)", enterFmt.displayLabel)

        val dup1 = fmt(slots[3])
        val dup2 = fmt(slots[4])
        assertEquals("\"the\" #1 (move)", dup1.displayLabel)
        assertEquals("\"the\" #2 (move)", dup2.displayLabel)
    }

    @Test
    fun syncSelectionOnSlideChangeUpdatesStaleCrossSlideSelectionWhilePreservingNoneAndSharedTransitions() {
        val store = DeckDocumentStore(multiSlideDeckWithStaticAndMotionSlides(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)

        // 1. Selecting a track on slide 1 then advancing to slide 3 syncs selection to slide 3's beat header.
        val firstTrackId = controller.snapshot.snapshot.tracks.first { it.sceneIndex == 0 }.trackId
        controller.selectTrack(firstTrackId)
        controller.updatePresentedLocation("slide-late", sceneIndex = 2, beatIndex = 0)
        val synced = assertIs<DocumentTimelineSelection.BeatHeader>(controller.selection)
        assertEquals("slide-late", synced.slideId)
        assertEquals(0, synced.beatIndex)

        // 2. Explicit Esc -> None stays None across slide changes.
        controller.clearSelection()
        controller.updatePresentedLocation("slide-static", sceneIndex = 1, beatIndex = 0)
        assertEquals(DocumentTimelineSelection.None, controller.selection)

        // 3. Selecting TransitionHeader(slide-motion -> slide-static) stays valid on both endpoints!
        val transSel = DocumentTimelineSelection.TransitionHeader("slide-motion", "slide-static")
        controller.selectTransitionHeader("slide-motion", "slide-static")
        controller.updatePresentedLocation("slide-static", sceneIndex = 1, beatIndex = 0)
        assertEquals(transSel, controller.selection)

        // Advancing further to slide-late replaces stale transition selection.
        controller.updatePresentedLocation("slide-late", sceneIndex = 2, beatIndex = 0)
        val replaced = assertIs<DocumentTimelineSelection.BeatHeader>(controller.selection)
        assertEquals("slide-late", replaced.slideId)
    }

    @Test
    fun aRowSelectedOnAnotherSlideStaysSelectedUntilPlaybackChangesTheSlide() {
        for (keepOnSlide in listOf(false, true)) {
            val store = DeckDocumentStore(multiSlideDeckWithStaticAndMotionSlides(), initialLoad = DeckLoadState.Loaded)
            val controller = DocumentTimelineController(store)
            val spans = controller.snapshot.snapshot.stateSpans
            val lateStep = spans.first { it.isHold && it.sceneIndex == 2 && it.frameIndex == 1 }
            controller.seekToMs(lateStep.startMs + 100, allowCrossSlide = true)
            controller.playCurrentSlideOnly = keepOnSlide

            val trackId = controller.snapshot.trackRefsByTrackId.values
                .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .first { it.slideId == "slide-motion" }.trackId
            controller.selectTrack(trackId)
            val picked = controller.selection
            // The next frame of playback, and the sync from the stage that follows it.
            controller.seekToMs(controller.playheadMs + 16, allowCrossSlide = !keepOnSlide)
            controller.updatePresentedLocation("slide-late", sceneIndex = 2, beatIndex = 1)
            assertEquals(picked, controller.selection, "The click stays while the slide stays (Keep on Slide: $keepOnSlide)")

            val staticHold = spans.first { it.isHold && it.sceneIndex == 1 }
            controller.seekToMs(staticHold.startMs + 1, allowCrossSlide = true)
            val replaced = assertIs<DocumentTimelineSelection.BeatHeader>(controller.selection, "A new slide replaces the selection")
            assertEquals("slide-static", replaced.slideId)
        }
    }

    @Test
    fun aSelectionOnASlideThatLeftTheTimelineIsReplacedOnTheSameSlide() {
        val document = multiSlideDeckWithStaticAndMotionSlides()
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("slide-late", sceneIndex = 2, beatIndex = 0)
        controller.selectBeatHeader("slide-motion", 1)

        // The first slide is skipped, so the presented slide gets another index but is the same slide.
        store.applyExternalChange(document.copy(slides = document.slides.map { if (it.id == "slide-motion") it.copy(skipped = true) else it }))
        controller.refreshSnapshot()
        assertEquals(1, controller.currentPresentedSceneIndex)
        controller.updatePresentedLocation("slide-late", sceneIndex = 1, beatIndex = 0)

        assertEquals(DocumentTimelineSelection.BeatHeader("slide-late", 0), controller.selection)
    }

    @Test
    fun fitCurrentScopeFramesActiveSlideInCurrentSlideModeAndFullDeckInAllSlidesMode() {
        val store = DeckDocumentStore(multiSlideDeckWithStaticAndMotionSlides(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.viewport.updateSurfaceMetrics(TimelineSurface.Docked, widthPx = 1000f, surfaceDensity = 1f)
        controller.updatePresentedLocation("slide-motion", sceneIndex = 0, beatIndex = 1)

        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        controller.fitCurrentScope(TimelineSurface.Docked)
        val allSlidesDpPerMs = controller.viewport.dpPerMs

        controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        controller.fitCurrentScope(TimelineSurface.Docked)
        val currentSlideDpPerMs = controller.viewport.dpPerMs

        assertTrue(
            currentSlideDpPerMs > allSlidesDpPerMs * 1.15f,
            "Fit in CurrentSlide mode ($currentSlideDpPerMs dp/ms) must zoom closer than AllSlides ($allSlidesDpPerMs dp/ms)",
        )
        assertTrue(controller.activeSlideTimeRange() != null)
    }

    @Test
    fun fitCurrentScopeZoomsIntoShortSingleBeatSlideWithoutThousandMsFloor() {
        val store = DeckDocumentStore(multiSlideDeckWithStaticAndMotionSlides(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.viewport.updateSurfaceMetrics(TimelineSurface.Docked, widthPx = 800f, surfaceDensity = 1f)
        // slide-static is a single 350ms hold slide with no outgoing animation overlap.
        controller.updatePresentedLocation("slide-static", sceneIndex = 1, beatIndex = 0)
        controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)

        // Zoom far out first, then press Fit.
        controller.viewport.zoomToFit(TimelineSurface.Docked)
        val zoomedOutDpPerMs = controller.viewport.dpPerMs
        controller.fitCurrentScope(TimelineSurface.Docked)
        val fittedDpPerMs = controller.viewport.dpPerMs

        val (startMs, endMs) = controller.activeSlideTimeRange()!!
        val slideSpanMs = (endMs - startMs).coerceAtLeast(1)
        val renderedWidthDp = slideSpanMs * fittedDpPerMs
        assertTrue(fittedDpPerMs > zoomedOutDpPerMs, "Fit must zoom in from deck-fit")
        assertTrue(
            renderedWidthDp >= 450f,
            "Fit on short ${slideSpanMs}ms slide should fill most of 800dp viewport, got ${renderedWidthDp}dp (dpPerMs=$fittedDpPerMs)",
        )
    }

    @Test
    fun playCurrentSlideOnlyLocksScrubbingAndSteppingInsideActiveSlideWhileAllowingExplicitSlideJumps() {
        val store = DeckDocumentStore(multiSlideDeckWithStaticAndMotionSlides(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("slide-motion", sceneIndex = 0, beatIndex = 0)
        val ownRange = controller.activeSlideOwnTimeRange()!!

        controller.playCurrentSlideOnly = true
        // Scrubbing far past slide 0's end must stay strictly inside slide 0!
        controller.seekToMs(ownRange.second + 5_000)
        assertEquals(0, controller.currentPresentedSceneIndex, "Locked scrub must not cross into slide 1")
        assertEquals(ownRange.second, controller.playheadMs)

        // Stepping forward repeatedly must stop on slide 0's last beat without advancing to slide 1.
        repeat(5) { controller.stepBeat(+1) }
        assertEquals(0, controller.currentPresentedSceneIndex)
        assertEquals(1, controller.currentPresentedBeatIndex)

        // Explicit slide jump (e.g., clicking another slide header) still switches slides cleanly.
        val slide1Start = controller.snapshot.beatHeader("slide-static", 0)!!.startMs
        controller.seekToMs(slide1Start, allowCrossSlide = true)
        assertEquals(1, controller.currentPresentedSceneIndex)
    }

    @Test
    fun aLoopPauseLeavesTheTimeThatThePauseFieldLeaves() {
        val controller = TimelineFixtures.controller()
        val loopId = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first().loopId
        fun pause() = controller.store.document.loopConfigs[loopId]?.pauseMs
        assertTrue(controller.setLoopPeriodMs(loopId, 1_000L))
        assertTrue(controller.setLoopPauseMs(loopId, 5_000L))
        assertEquals(950L, pause())
        assertTrue(controller.setLoopPeriodMs(loopId, 960L))
        assertEquals(910L, pause(), "a shorter loop takes the pause along")
    }

    @Test
    fun loopPauseAndIterationsOverridesPersistClampAndResetUndoably() {
        val controller = TimelineFixtures.controller()
        val loopRef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
            .first()
        val loopId = loopRef.loopId

        assertTrue(controller.setLoopPauseMs(loopId, 1_500L))
        assertEquals(1_500L, controller.store.document.loopConfigs[loopId]?.pauseMs)
        assertTrue(controller.setLoopIterations(loopId, 3))
        assertEquals(3, controller.store.document.loopConfigs[loopId]?.iterations)

        val updatedRef = controller.snapshot.trackRefsByTrackId[loopRef.trackId] as DocumentTimelineTrackRef.LoopTrackBar
        assertEquals(1_500L, updatedRef.effectivePauseMs)
        assertEquals(3, updatedRef.effectiveIterations)

        // Shrinking period below pause automatically clamps pause < period so the document stays valid.
        assertTrue(controller.setLoopPeriodMs(loopId, 1_000L))
        assertEquals(1_000L, controller.store.document.loopPeriodsMs[loopId])
        val clampedPause = controller.store.document.loopConfigs[loopId]?.pauseMs ?: -1L
        assertTrue(clampedPause in 0L until 1_000L, "Pause $clampedPause must stay strictly less than period 1000ms")

        // Reset clears both period and loopConfig overrides cleanly.
        assertTrue(controller.resetLoopConfig(loopId))
        assertTrue(loopId !in controller.store.document.loopPeriodsMs)
        assertTrue(loopId !in controller.store.document.loopConfigs)
    }

    @Test
    fun finiteDeclaredLoopCanBeOverriddenToInfiniteAndReset() {
        val registry = dev.sebastiano.ciacola.document.deckSpecimens {
            specimen("demo.finitePulse", label = "Finite Pulse") {
                loop(name = "pulse", label = "Pulse", periodMs = 2_000L, iterations = 2)
                content {}
            }
        }
        val doc = DeckDocument(
            id = "finite-loop-deck",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "spec1",
                            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
                            specimen = dev.sebastiano.ciacola.document.SpecimenPayload(ref = "demo.finitePulse"),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store, specimens = registry)
        val initialRef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
            .single()
        assertEquals(2, initialRef.defaultIterations)
        assertEquals(2, initialRef.effectiveIterations)

        // Switching to ∞ persists LoopConfigSpec.INFINITE_ITERATIONS (0) so it does not fall back to default 2.
        assertTrue(controller.setLoopIterations(initialRef.loopId, null))
        assertEquals(
            dev.sebastiano.ciacola.document.LoopConfigSpec.INFINITE_ITERATIONS,
            controller.store.document.loopConfigs[initialRef.loopId]?.iterations,
        )
        val infiniteRef = controller.snapshot.trackRefsByTrackId[initialRef.trackId] as DocumentTimelineTrackRef.LoopTrackBar
        assertEquals(null, infiniteRef.effectiveIterations)

        // Reset restores the specimen's declared 2× count.
        assertTrue(controller.resetLoopConfig(initialRef.loopId))
        val resetRef = controller.snapshot.trackRefsByTrackId[initialRef.trackId] as DocumentTimelineTrackRef.LoopTrackBar
        assertEquals(2, resetRef.effectiveIterations)
    }

    @Test
    fun resolveTransitionDirectionMatchesRendererDefaultsAndAliases() {
        // Wipe defaults to LeftToRight ("right"), while Push/Slide/Reveal default to RightToLeft ("left").
        assertEquals("right" to "Right", resolveTransitionDirection(TransitionType.Wipe, null))
        assertEquals("left" to "Left", resolveTransitionDirection(TransitionType.Push, null))
        assertEquals("left" to "Left", resolveTransitionDirection(TransitionType.Slide, null))
        assertEquals("left" to "Left", resolveTransitionDirection(TransitionType.Reveal, null))

        // Persisted aliases map cleanly to their rendered directions.
        assertEquals("up" to "Up", resolveTransitionDirection(TransitionType.Wipe, "bottomToTop"))
        assertEquals("right" to "Right", resolveTransitionDirection(TransitionType.Push, "leftToRight"))
        assertEquals("down" to "Down", resolveTransitionDirection(TransitionType.Slide, "top-to-bottom"))
        assertEquals("left" to "Left", resolveTransitionDirection(TransitionType.Reveal, "fromRight"))

        // Iris defaults to In and recognizes Out aliases.
        assertEquals("in" to "In", resolveTransitionDirection(TransitionType.Iris, null))
        assertEquals("out" to "Out", resolveTransitionDirection(TransitionType.Iris, "close"))
        assertEquals(null, resolveTransitionDirection(TransitionType.Dissolve, null))
    }

    @Test
    fun animateTabWithNothingSelectedShowsTheSlideAndOpensItsTransitionFromTheSummary() = runComposeUiTest {
        val store = DeckDocumentStore(multiSlideDeckWithStaticAndMotionSlides(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("slide-motion", sceneIndex = 0, beatIndex = 0)
        controller.clearSelection()

        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 600.dp)) {
                    DocumentTimelineRightInspector(controller = controller)
                }
            }
        }
        waitForIdle()

        // Nothing selected: a labelled slide view with a transition summary, not a silent transition editor (#175).
        onNodeWithTag("ciacola-animate-slide-header", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-empty", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-transition-header", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-animate-slide-transition", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-animate-transition-header", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-transition-type-dropdown", useUnmergedTree = true).assertIsDisplayed()

        // Switch to Push and verify direction + duration controls mutate the slide cleanly and undoably.
        runOnIdle {
            assertTrue(controller.updateTransitionType("slide-motion", TransitionType.Push))
            assertTrue(controller.updateTransitionDirection("slide-motion", "up"))
            assertTrue(controller.updateTransitionDuration("slide-motion", 650))
        }
        waitForIdle()
        onNodeWithTag("ciacola-transition-direction-dropdown", useUnmergedTree = true).assertIsDisplayed()
        val tr = store.document.slides[0].transition!!
        assertEquals(TransitionType.Push, tr.type)
        assertEquals("up", tr.direction)
        assertEquals(650, tr.durationMs)
    }

    @Test
    fun singleAxisPhaseUpdatePreservesResolvedCurveWithoutFlickeringToDefault() {
        val store = DeckDocumentStore(multiSlideDeckWithStaticAndMotionSlides(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        val before = controller.resolvedBeatPhases("slide-motion", 1)
        assertEquals(Curve.Preset("easeOut"), before.move.curve)

        // Simulate dragging only the Move phase delay while preserving existing duration & curve.
        val ok = controller.updateBeatPhaseTiming(
            slideId = "slide-motion",
            beatIndex = 1,
            phase = SlotPhase.Move,
            delayMs = 140,
            durationMs = before.move.durationMs,
            curve = before.move.curve,
        )
        assertTrue(ok)
        val after = controller.resolvedBeatPhases("slide-motion", 1)
        assertEquals(140, after.move.delayMs)
        assertEquals(before.move.durationMs, after.move.durationMs)
        assertEquals(Curve.Preset("easeOut"), after.move.curve)
    }

    @Test
    fun staticSlideEmptyStateShowsActionableShowAllTracksButton() = runComposeUiTest {
        val store = DeckDocumentStore(multiSlideDeckWithStaticAndMotionSlides(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        controller.updatePresentedLocation("slide-static", sceneIndex = 1, beatIndex = 0)

        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_100.dp, 420.dp)) {
                    DocumentTimelineStudioPanel(
                        controller = controller,
                        showInlineInspector = false,
                    )
                }
            }
        }
        waitForIdle()

        // Empty state shows slide-specific message + 1-click Show All Tracks button.
        onNodeWithText("No motion tracks on slide 2.", substring = true, useUnmergedTree = true)
            .assertIsDisplayed()
        onNodeWithTag("ciacola-timeline-empty-show-all", useUnmergedTree = true)
            .assertIsDisplayed()
            .performClick()
        waitForIdle()

        assertEquals(TimelineTrackFilterMode.AllSlides, controller.trackFilterMode)
        assertTrue(controller.snapshot.snapshot.tracks.isNotEmpty(), "Switching to AllSlides must reveal deck tracks")
    }

    @Test
    fun animateFragmentsShowRuleAndCountWithoutDuplicatingPerFragmentRows() = runComposeUiTest {
        val store = DeckDocumentStore(multiSlideDeckWithStaticAndMotionSlides(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("slide-motion", sceneIndex = 0, beatIndex = 1)
        val morphRef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == "headline" }
        controller.selectTrack(morphRef.trackId)

        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 620.dp)) {
                    IntraTextFragmentStaggerEditor(controller = controller, trackRef = morphRef)
                }
            }
        }
        waitForIdle()

        val slots = controller.fragmentSlotsFor(morphRef)
        assertTrue(slots.isNotEmpty())
        // The summary states the count; per-fragment bars live only in the timeline sub-rows.
        onNodeWithTag("ciacola-fragment-summary", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("${slots.size} words", substring = true, useUnmergedTree = true).assertIsDisplayed()
        for (slot in slots) {
            onNodeWithTag("ciacola-fragment-row-${slot.address}", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("ciacola-fragment-tick-${slot.address}", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun animateHeaderNamesTheElementAsTheStageShowsItAtThisBuild() = runComposeUiTest {
        val store = DeckDocumentStore(multiSlideDeckWithStaticAndMotionSlides(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("slide-motion", sceneIndex = 0, beatIndex = 1)
        val base = DocumentTimelineMutationSupport.findNodeOnSlide(store.document, "slide-motion", "headline")!!
        val onStage = TimelineDisplayNames.nodeName(dev.sebastiano.ciacola.document.JsonMergePatch.resolveNodeAtBeat(base, 1), "headline")
        assertTrue(onStage != TimelineDisplayNames.nodeName(base, "headline"), "the fixture's headline changes text on Build 1")
        val morphRef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == "headline" }
        controller.selectTrack(morphRef.trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 800.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        // The same text the Design tab's header and the stage show on Build 1, not the base text.
        onNodeWithTag("ciacola-animate-track-header-title", useUnmergedTree = true).assertTextEquals(onStage)
        // And the same subtitle: the element's type, as in Design, not the build's effect ("Text morph").
        onNodeWithTag("ciacola-animate-track-header-subtitle", useUnmergedTree = true).assertTextEquals("Text")
    }

    @Test
    fun animateLabelsAboveTheirControlsStartInTheRowsLabelColumn() = runComposeUiTest {
        val store = DeckDocumentStore(multiSlideDeckWithStaticAndMotionSlides(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("slide-motion", sceneIndex = 0, beatIndex = 1)
        val morphRef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == "headline" }
        controller.selectTrack(morphRef.trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 2_000.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        // Each control is scrolled into view first: the pane clips what lies below it (#486 made it longer).
        fun left(node: androidx.compose.ui.test.SemanticsNodeInteraction) =
            node.also { it.performScrollTo() }.fetchSemanticsNode().boundsInRoot.left
        val column = left(onNodeWithTag("ciacola-scrub-label-track-delay", useUnmergedTree = true))
        assertEquals(column, left(onNodeWithText("Shape", useUnmergedTree = true)), "Shape")
        assertEquals(column, left(onNodeWithText("Order", useUnmergedTree = true)), "Order")
        assertEquals(column, left(onNodeWithTag("ciacola-fragment-summary", useUnmergedTree = true)), "fragment summary")
    }

    @Test
    fun animateInspectorHasBottomScrollFadeAndScrollClearance() = runComposeUiTest {
        val store = DeckDocumentStore(multiSlideDeckWithStaticAndMotionSlides(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("slide-motion", sceneIndex = 0, beatIndex = 1)
        val morphRef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == "headline" }
        controller.selectTrack(morphRef.trackId)

        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(320.dp, 260.dp)) {
                    DocumentTimelineMotionInspector(controller = controller)
                }
            }
        }
        waitForIdle()

        onNodeWithTag("ciacola-doc-animate-bottom-fade", useUnmergedTree = true).assertIsDisplayed()
        onAllNodesWithTag("ciacola-doc-animate-scroll-fade", useUnmergedTree = true).let {
            assertEquals(0, it.fetchSemanticsNodes().size, "Top scroll fade must stay hidden at scroll top")
        }

        // Outer box has opaque panel background and keeps the full 260dp height.
        val rootBounds = onNodeWithTag("ciacola-doc-animate-panel-root", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue(rootBounds.height >= 259f, "Expected outer animate box to fill 260dp height; got $rootBounds")
        val panelBgPixels = onNodeWithTag("ciacola-doc-animate-panel-root", useUnmergedTree = true)
            .captureToImage().toPixelMap()
        assertEquals(1f, panelBgPixels[0, 0].alpha, "Expected opaque panel background on Animate inspector")

        // Scroll to the very bottom: top fade appears, bottom fade hides, and 32dp bottom clearance is observable.
        // Wheel over the visible pane, below its sticky header (the scrolling column runs past the viewport).
        onNodeWithTag("ciacola-doc-animate-panel-root", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            repeat(25) { scroll(10f) }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-animate-scroll-fade", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(
            0,
            onAllNodesWithTag("ciacola-doc-animate-bottom-fade", useUnmergedTree = true).fetchSemanticsNodes().size,
            "Bottom scroll fade should hide once scrolled to bottom",
        )
        val toggleBounds = onNodeWithTag("ciacola-fragment-toggle-subrows", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue(
            rootBounds.bottom - toggleBounds.bottom >= 28f,
            "Expected genuine 32dp bottom clearance below last item at max scroll; root=$rootBounds toggle=$toggleBounds",
        )
        assertTrue(
            rootBounds.right - toggleBounds.right >= 12f,
            "Expected 14dp scrollbar gutter on right edge; root=$rootBounds toggle=$toggleBounds",
        )
    }

    @Test
    fun defaultBeatHoldIs1500msAndLoopSlidesExpandOnlySingleOrLastContiguousSlide() {
        val registry = dev.sebastiano.ciacola.document.deckSpecimens {
            specimen("demo.local", label = "Local") {
                loop(name = "pulse", label = "Local Pulse", periodMs = 4_000L, perNode = true)
                content {}
            }
            specimen("demo.shared", label = "Shared") {
                loop(name = "flow", label = "Shared Flow", periodMs = 5_000L, perNode = false)
                content {}
            }
        }
        val doc = DeckDocument(
            id = "hold-and-loop-expansion",
            slides = listOf(
                // S0: no loops -> default 1_500ms hold.
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec()),
                    transition = TransitionSpec(type = TransitionType.None),
                ),
                // S1: slide-local 4_000ms loop -> expands hold from 1_500ms to 4_000ms.
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "n1",
                            frame = FrameSpec(0.0, 0.0, 200.0, 200.0),
                            specimen = dev.sebastiano.ciacola.document.SpecimenPayload("demo.local"),
                        ),
                    ),
                    transition = TransitionSpec(type = TransitionType.None),
                ),
                // S2, S3, S4: contiguous shared 5_000ms loop run -> S2 & S3 exempt (1_500ms each = 3_000ms),
                // S4 expands by the remaining 500ms deficit (1_500 + 500 = 2_000ms) so S2..S4 span 5_000ms.
                SlideSpec(
                    id = "s2",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "n2",
                            frame = FrameSpec(0.0, 0.0, 200.0, 200.0),
                            specimen = dev.sebastiano.ciacola.document.SpecimenPayload("demo.shared"),
                        ),
                    ),
                    transition = TransitionSpec(type = TransitionType.None),
                ),
                SlideSpec(
                    id = "s3",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "n3",
                            frame = FrameSpec(0.0, 0.0, 200.0, 200.0),
                            specimen = dev.sebastiano.ciacola.document.SpecimenPayload("demo.shared"),
                        ),
                    ),
                    transition = TransitionSpec(type = TransitionType.None),
                ),
                SlideSpec(
                    id = "s4",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "n4",
                            frame = FrameSpec(0.0, 0.0, 200.0, 200.0),
                            specimen = dev.sebastiano.ciacola.document.SpecimenPayload("demo.shared"),
                        ),
                    ),
                    transition = TransitionSpec(type = TransitionType.None),
                ),
                // S5: no loop (separates contiguous runs) -> default 1_500ms hold.
                SlideSpec(
                    id = "s5",
                    beats = listOf(BeatSpec()),
                    transition = TransitionSpec(type = TransitionType.None),
                ),
                // S6: second non-contiguous occurrence of shared 5_000ms loop -> expands to 5_000ms on its own!
                SlideSpec(
                    id = "s6",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "n6",
                            frame = FrameSpec(0.0, 0.0, 200.0, 200.0),
                            specimen = dev.sebastiano.ciacola.document.SpecimenPayload("demo.shared"),
                        ),
                    ),
                    transition = TransitionSpec(type = TransitionType.None),
                ),
            ),
        )
        val snapshot = DocumentTimelinePlannerCache().buildSnapshot(doc, specimens = registry).snapshot

        assertEquals(1_500, CLICK_HOLD_MS)
        val slideBars = snapshot.slides
        assertEquals(1_500, slideBars[0].endMs - slideBars[0].startMs, "Non-looping slide must default to 1_500ms hold")
        assertEquals(4_000, slideBars[1].endMs - slideBars[1].startMs, "Single-slide local loop must expand slide to 4_000ms")

        // Intermediate shared-loop slides S2 and S3 must stay unexpanded (1_500ms each); only S4 expands (to 2_000ms)!
        assertEquals(1_500, slideBars[2].endMs - slideBars[2].startMs, "Intermediate shared-loop slide S2 must be exempt")
        assertEquals(1_500, slideBars[3].endMs - slideBars[3].startMs, "Intermediate shared-loop slide S3 must be exempt")
        assertEquals(2_000, slideBars[4].endMs - slideBars[4].startMs, "Last slide S4 of shared run must expand by 500ms deficit")
        assertEquals(5_000, slideBars[4].endMs - slideBars[2].startMs, "Contiguous shared run S2..S4 must cover full 5_000ms period")

        // Non-contiguous run S6 expands independently to 5_000ms.
        assertEquals(1_500, slideBars[5].endMs - slideBars[5].startMs)
        assertEquals(5_000, slideBars[6].endMs - slideBars[6].startMs, "Non-contiguous shared-loop slide S6 must cover 5_000ms")

        val sharedTrack = snapshot.tracks.first { it.trackId == "doc:loop:demo.shared/flow" }
        assertEquals(2, sharedTrack.blocks.size, "Non-contiguous runs must produce 2 blocks")
        assertEquals(5_000, sharedTrack.blocks[0].durationMs)
        assertEquals(5_000, sharedTrack.blocks[1].durationMs)

        // Last beat hold StateTimeSpan durations match slide expansions and remain contiguous with zero gaps.
        val s1Hold = snapshot.stateSpans.last { it.sceneIndex == 1 && it.isHold }
        assertEquals(4_000, s1Hold.durationMs)
        val s4Hold = snapshot.stateSpans.last { it.sceneIndex == 4 && it.isHold }
        assertEquals(2_000, s4Hold.durationMs)
        for (i in 0 until snapshot.stateSpans.lastIndex) {
            val cur = snapshot.stateSpans[i]
            val next = snapshot.stateSpans[i + 1]
            assertEquals(cur.startMs + cur.durationMs, next.startMs, "StateTimeSpans must stay contiguous after expansion")
        }
    }

    @Test
    fun repeatInspectorSupportsOnceCountTwoTo99AndInfiniteWithout1x() = runComposeUiTest {
        val registry = dev.sebastiano.ciacola.document.deckSpecimens {
            specimen("demo.loopUi", label = "Loop UI") {
                loop(name = "pulse", label = "Pulse", periodMs = 2_000L)
                content {}
            }
        }
        val doc = DeckDocument(
            id = "repeat-ui-deck",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "spec1",
                            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
                            specimen = dev.sebastiano.ciacola.document.SpecimenPayload(ref = "demo.loopUi"),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store, specimens = registry)
        val loopRef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
            .single()
        controller.selectLoop(loopRef.loopId)

        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(340.dp, 500.dp)) {
                    DocumentTimelineRightInspector(controller = controller)
                }
            }
        }
        waitForIdle()

        val id = loopRef.loopId
        val countInput = onNodeWithTag("ciacola-scrub-input-loop-repeat-count")
        // Initially forever: Once, Count and Forever are offered; the count field waits, disabled.
        for (option in listOf("once", "count", "forever")) onNodeWithTag("ciacola-loop-repeat-$option-$id", useUnmergedTree = true).assertIsDisplayed()
        countInput.assertIsNotEnabled()

        // Once sets iterations = 1 and the caption says so in words.
        onNodeWithTag("ciacola-loop-repeat-once-$id", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(1, store.document.loopConfigs[id]?.iterations)
        onNodeWithText("Slide 1 · Plays once", useUnmergedTree = true).assertIsDisplayed()
        countInput.assertIsNotEnabled()

        // Count switches to 2 and enables the count field, which sets the count (never below 2).
        onNodeWithTag("ciacola-loop-repeat-count-$id", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(2, store.document.loopConfigs[id]?.iterations)
        countInput.assertIsEnabled()
        countInput.performClick()
        countInput.performTextInput("3")
        countInput.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(3, store.document.loopConfigs[id]?.iterations)
        onNodeWithText("Slide 1 · Plays 3 times", useUnmergedTree = true).assertIsDisplayed()
        // Leave and come back, which selects the value, then try a count below 2.
        countInput.performKeyInput { pressKey(Key.Escape) }
        countInput.performClick()
        countInput.performTextInput("1")
        countInput.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(3, store.document.loopConfigs[id]?.iterations, "a count below 2 is refused, not clamped")
        countInput.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()

        // Forever sets back to infinite; Count then returns to the last count.
        onNodeWithTag("ciacola-loop-repeat-forever-$id", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(null, (controller.snapshot.trackRefsByTrackId[loopRef.trackId] as DocumentTimelineTrackRef.LoopTrackBar).effectiveIterations)
        onNodeWithTag("ciacola-loop-repeat-count-$id", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(3, store.document.loopConfigs[id]?.iterations)
    }

    @Test
    fun loopSubCompTimelineRendersHonestCycleTrackWithoutFakeSinusoids() = runComposeUiTest {
        val registry = dev.sebastiano.ciacola.document.deckSpecimens {
            specimen("demo.subcomp", label = "SubComp") {
                loop(name = "glow", label = "Ambient Glow", periodMs = 3_000L, pauseMs = 600L, iterations = 1)
                content {}
            }
        }
        val doc = DeckDocument(
            id = "subcomp-honest-ui",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "spec1",
                            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
                            specimen = dev.sebastiano.ciacola.document.SpecimenPayload(ref = "demo.subcomp"),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store, specimens = registry)
        val loopRef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
            .single()
        controller.enterLoopSubComp(loopRef.loopId)

        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 260.dp)) {
                    DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false)
                }
            }
        }
        waitForIdle()

        // Fake sinusoids are completely gone.
        assertEquals(0, onAllNodesWithText("Phase sin(2πt)", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithText("Quadrature cos(2πt)", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithText("Harmonic 2×", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)

        // Honest track row + "Once" repeat labeling + non-blank cycle canvas render cleanly.
        onNodeWithTag("ciacola-subcomp-track-label", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Ambient Glow", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, onAllNodesWithText("⟳", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
        onNodeWithText("2400ms active · 600ms pause · Plays once", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-subcomp-canvas", useUnmergedTree = true).assertIsDisplayed()
        val canvasPixels = onNodeWithTag("ciacola-subcomp-canvas", useUnmergedTree = true).captureToImage().toPixelMap()
        val distinctColors = HashSet<Int>()
        for (y in 0 until canvasPixels.height step 4) {
            for (x in 0 until canvasPixels.width step 8) {
                val c = canvasPixels[x, y]
                distinctColors.add(((c.red * 255).toInt() shl 16) or ((c.green * 255).toInt() shl 8) or (c.blue * 255).toInt())
            }
        }
        assertTrue(distinctColors.size >= 4, "Sub-comp canvas should draw header, cycle bar, pause band, and playhead")
    }
}

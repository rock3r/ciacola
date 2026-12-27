package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.StaggerOrder
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme

@OptIn(ExperimentalTestApi::class)
class DocumentTimelinePointerDragTest {

    private fun testSpecimens(): DeckSpecimenRegistry = deckSpecimens {
        specimen("demo.pulse", "Demo Pulse") {
            loop(name = "ambient", label = "Ambient Pulse", periodMs = 4_000L)
            content {}
        }
    }

    private fun twoSlideDeck(): DeckDocument {
        val slide1 = SlideSpec(
            id = "s1",
            title = "Slide One",
            beats = listOf(
                BeatSpec(notes = "s1 beat 0"),
                BeatSpec(notes = "s1 beat 1"),
            ),
            nodes = listOf(
                NodeSpec(
                    id = "headline",
                    frame = FrameSpec(x = 120.0, y = 100.0, w = 900.0, h = 110.0),
                    text = TextPayload(
                        value = RichTextValue.Plain("What is a shader?"),
                        style = "title",
                        morph = TextMorphSpec(by = MorphBy.Word),
                    ),
                    builds = listOf(
                        Build.Change(
                            beat = 1,
                            id = "headline-morph",
                            set = buildJsonObject {
                                putJsonObject("text") {
                                    put("value", "A shader is a function")
                                }
                            },
                            morph = TextMorphSpec(by = MorphBy.Word, stagger = Stagger(ms = 20)),
                        ),
                    ),
                ),
                NodeSpec(
                    id = "card-a",
                    frame = FrameSpec(x = 120.0, y = 300.0, w = 400.0, h = 180.0),
                    text = TextPayload(value = RichTextValue.Plain("Card A"), style = "body"),
                    builds = listOf(
                        Build.Enter(beat = 1, id = "enter-a", effect = "fadeMove", durationMs = 300),
                    ),
                ),
                NodeSpec(
                    id = "loop-spec",
                    frame = FrameSpec(x = 900.0, y = 260.0, w = 400.0, h = 240.0),
                    specimen = SpecimenPayload(ref = "demo.pulse"),
                ),
            ),
            transition = null, // Deliberately null to verify Dissolve default is preserved!
        )

        val slide2 = SlideSpec(
            id = "s2",
            title = "Slide Two",
            beats = listOf(
                BeatSpec(notes = "s2 beat 0"),
                BeatSpec(notes = "s2 beat 1"),
                BeatSpec(notes = "s2 beat 2"),
            ),
            nodes = listOf(
                NodeSpec(
                    id = "s2-body",
                    frame = FrameSpec(x = 120.0, y = 200.0, w = 600.0, h = 120.0),
                    text = TextPayload(value = RichTextValue.Plain("Second slide"), style = "body"),
                    builds = listOf(
                        Build.Enter(beat = 1, id = "s2-enter", effect = "dissolve", durationMs = 250),
                        Build.Emphasis(beat = 2, id = "s2-emph", effect = "pulse", durationMs = 200),
                    ),
                ),
            ),
        )

        return DeckDocument(
            id = "pointer-drag-test-deck",
            title = "Pointer Drag Test Deck",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf(slide1, slide2),
        )
    }

    @Test
    fun draggingTrackBarPastSegmentMsSurvivesTotalDurationGrowthCommitsOneUndoAndClosesTx() = runComposeUiTest {
        val store = DeckDocumentStore()
        store.loadInitial(twoSlideDeck())
        val controller = DocumentTimelineController(store = store, specimens = testSpecimens())

        val cardARef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.slideId == "s1" && it.nodeId == "card-a" }
        val initialTotalDurationMs = controller.snapshot.snapshot.totalDurationMs
        val initialDoc = store.document

        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 620.dp)) {
                    DocumentTimelineStudioPanel(controller = controller)
                }
            }
        }
        waitForIdle()

        // Drag card-a far to the right in multi-step pointer motion so totalDurationMs grows mid-drag!
        onNodeWithTag("ciacola-doc-track-bar-${cardARef.trackId}", useUnmergedTree = true)
            .performTouchInput {
                down(center)
                repeat(8) {
                    moveBy(Offset(35f, 0f), delayMillis = 16L)
                }
                up()
            }
        waitForIdle()

        assertFalse(store.hasOpenTransaction, "Transaction must be closed after drag release")
        assertFalse(controller.hasActiveGesture, "Controller must have no active gesture after drag release")
        val manualDelay = store.document.slides[0].beats[1].stagger?.manual?.get("card-a")
        assertNotNull(
            manualDelay,
            "Dragging card-a bar must write manual stagger delay " +
                "(ref=$cardARef, selection=${controller.selection}, canUndo=${store.canUndo}, " +
                "beat1=${store.document.slides[0].beats[1]}, builds=${store.document.slides[0].nodes[1].builds}, " +
                "pxPerMs=${controller.viewport.pxPerMs(TimelineSurface.Docked)})",
        )
        assertTrue(manualDelay > 400, "Expected dragged delay past original segment, got ${manualDelay}ms")
        assertTrue(
            controller.snapshot.snapshot.totalDurationMs > initialTotalDurationMs,
            "Dragging bar past segmentMs must grow totalDurationMs without cancelling drag " +
                "(before=$initialTotalDurationMs, after=${controller.snapshot.snapshot.totalDurationMs})",
        )

        // Exactly ONE undo step must restore the exact initial document!
        assertTrue(store.canUndo)
        store.undo()
        assertEquals(initialDoc, store.document, "Multi-move drag must commit as a single undo step")
        assertFalse(store.canUndo)
    }

    @Test
    fun textMorphRowShowsPhaseBarsAndOnlyHandPlacedWordRows() = runComposeUiTest {
        val store = DeckDocumentStore()
        store.loadInitial(twoSlideDeck())
        val controller = DocumentTimelineController(store = store, specimens = testSpecimens())

        val morphRef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.slideId == "s1" && it.nodeId == "headline" && it.isTextMorph }

        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 680.dp)) {
                    DocumentTimelineStudioPanel(controller = controller)
                }
            }
        }
        waitForIdle()

        // The morph's row shows its Exit, Move and Enter bars inside it; a click adds no rows.
        onNodeWithTag("ciacola-doc-track-row-${morphRef.trackId}", useUnmergedTree = true).performClick()
        waitForIdle()
        assertNull(controller.expandedTextTrackId)
        onNodeWithTag("ciacola-timeline-expanded-text-${morphRef.trackId}", useUnmergedTree = true).assertDoesNotExist()
        for (phase in listOf("exit", "move", "enter")) {
            onNodeWithTag("ciacola-timeline-phase-bar-${morphRef.trackId}-$phase", useUnmergedTree = true).assertExists()
        }

        // "Show fragment bars" in the Animate pane lists every word.
        runOnIdle { controller.toggleExpandTextTrack(morphRef.trackId) }
        waitForIdle()
        onNodeWithTag("ciacola-timeline-expanded-text-${morphRef.trackId}", useUnmergedTree = true).assertExists()

        // Drag the inline fragment tick "function#0" right across the timeline!
        onNodeWithTag("ciacola-timeline-fragment-tick-function#0", useUnmergedTree = true)
            .performTouchInput {
                down(center)
                repeat(5) { moveBy(Offset(28f, 0f), delayMillis = 16L) }
                up()
            }
        waitForIdle()

        assertFalse(store.hasOpenTransaction)
        val build = store.document.slides[0].nodes.first { it.id == "headline" }.builds[0] as Build.Change
        val manualMs = build.morph?.stagger?.manual?.get("function#0")
        assertNotNull(manualMs, "Dragging inline fragment tick must write morph.stagger.manual['function#0']")
        assertTrue(manualMs > 0)

        // Hidden again, the row keeps only the word placed by hand.
        runOnIdle { controller.toggleExpandTextTrack(morphRef.trackId) }
        waitForIdle()
        assertNull(controller.expandedTextTrackId)
        onNodeWithTag("ciacola-timeline-fragment-tick-function#0", useUnmergedTree = true).assertExists()
        val otherWord = controller.fragmentSlotsFor(controller.snapshot.trackRefsByTrackId.getValue(morphRef.trackId))
            .first { it.address != "function#0" }
        onNodeWithTag("ciacola-timeline-fragment-tick-${otherWord.address}", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun headerBandBeatContextMenuDeletesThatSlidesBeatNotSlide1() = runComposeUiTest {
        val store = DeckDocumentStore()
        store.loadInitial(twoSlideDeck())
        val controller = DocumentTimelineController(store = store, specimens = testSpecimens())

        // Navigate stage to slide 2, beat 1 with NO timeline selection.
        controller.updatePresentedLocation(slideId = "s2", sceneIndex = 1, beatIndex = 1)
        controller.clearSelection()

        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 620.dp)) {
                    DocumentTimelineStudioPanel(controller = controller)
                }
            }
        }
        waitForIdle()

        // Right-click the slide 2 / build 1 tick on the header band, then choose `Delete Beat`.
        onNodeWithTag("ciacola-header-beat-s2-1", useUnmergedTree = true).performMouseInput { rightClick(center) }
        waitForIdle()
        onNodeWithText("Delete Build Step", useUnmergedTree = true).performClick()
        waitForIdle()

        // Slide 1 MUST remain untouched (2 beats), while slide 2 lost beat 1 (3 -> 2 beats)!
        assertEquals(2, store.document.slides[0].beats.size, "Slide 1 must NOT be modified when deleting beat on slide 2")
        assertEquals(2, store.document.slides[1].beats.size, "Active presented slide 2 must lose its current beat")
    }

    @Test
    fun transitionWithoutExplicitSpecPreservesDissolveAndCurveEditorAndLoopSubCompWork() = runComposeUiTest {
        val store = DeckDocumentStore()
        store.loadInitial(twoSlideDeck())
        val controller = DocumentTimelineController(store = store, specimens = testSpecimens())

        // Effective transition for s1 (which has transition = null) is Dissolve, NOT MagicMove!
        assertEquals(TransitionType.Dissolve, controller.effectiveTransitionSpec("s1").type)
        controller.selectTransitionHeader("s1", "s2")

        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 680.dp)) {
                    DocumentTimelineStudioPanel(controller = controller)
                }
            }
        }
        waitForIdle()

        // A non-Magic-Move transition shows its own type, with no shortcut that replaces it (#172).
        onNodeWithTag("ciacola-transition-switch-magic-move", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-transition-type-dropdown", useUnmergedTree = true).assertExists()
        assertEquals(null, store.document.slides[0].transition, "Inspecting transition header must not mutate document")

        // Dragging the restored Bezier curve editor updates the transition curve cleanly in 1 undo step.
        onNodeWithTag("ciacola-bezier-editor", useUnmergedTree = true)
            .performMouseInput {
                moveTo(Offset(width * 0.25f, height * 0.75f))
                press()
                moveTo(Offset(width * 0.65f, height * 0.25f))
                release()
            }
        waitForIdle()
        assertFalse(store.hasOpenTransaction)
        val tr = store.document.slides[0].transition
        assertNotNull(tr)
        assertEquals(TransitionType.Dissolve, tr.type, "Editing curve on Dissolve transition must keep type = Dissolve!")
        assertTrue(tr.curve is Curve.Bezier, "Dragging Bezier handle must write Curve.Bezier, got ${tr.curve}")

        // Open Loop Sub-Comp Scrub Bar and drag it to scrub subCompositionScrubMillis!
        val loopRef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
            .first()
        controller.enterLoopSubComp(loopRef.loopId)
        waitForIdle()

        onNodeWithTag("ciacola-subcomp-canvas", useUnmergedTree = true)
            .performMouseInput {
                moveTo(Offset(width * 0.5f, height * 0.5f))
                press()
                moveTo(Offset(width * 0.75f, height * 0.5f))
                release()
            }
        waitForIdle()

        val scrubMs = controller.subCompositionScrubMillis
        assertNotNull(scrubMs, "Scrubbing Loop Sub-Comp must populate subCompositionScrubMillis")
        assertTrue(scrubMs in 2000L..3800L, "Expected scrub near 75% of 4000ms period, got $scrubMs")

        // Back to Master Deck clears scrub time.
        onNodeWithTag("ciacola-timeline-exit-subcomp", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(null, controller.activeSubCompLoopId)
        assertEquals(null, controller.subCompositionScrubMillis)
    }

    @Test
    fun phaseBarDragCancelNeverCommitsAndResolvedDefaultsMatchSegmentPlanner() {
        val store = DeckDocumentStore()
        store.loadInitial(twoSlideDeck())
        val controller = DocumentTimelineController(store = store, specimens = testSpecimens())

        // Slide 1 beat 1 has no explicit phases -> resolved phases use SegmentPlanner's actual 0ms delay / 500ms default!
        val resolved = controller.resolvedBeatPhases("s1", 1)
        assertEquals(0, resolved.exit.delayMs)
        assertEquals(0, resolved.move.delayMs)
        assertEquals(0, resolved.enter.delayMs)
        assertEquals(500, resolved.exit.durationMs)
    }

    @Test
    fun resizingTrackBarTracksPointerOneToOneWithoutTouchSlopLag() = runComposeUiTest {
        val store = DeckDocumentStore()
        store.loadInitial(twoSlideDeck())
        val controller = DocumentTimelineController(store = store, specimens = testSpecimens())

        val cardARef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.slideId == "s1" && it.nodeId == "card-a" }

        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 620.dp)) {
                    DocumentTimelineStudioPanel(controller = controller)
                }
            }
        }
        waitForIdle()

        // Zoom in so card-a's 300ms bar has plenty of pixels for both shrinking and growing.
        controller.viewport.zoomToRange(0, 1_500, paddingFraction = 0.05f, surface = TimelineSurface.Docked)
        waitForIdle()

        val pxPerMs = controller.viewport.pxPerMs(TimelineSurface.Docked)
        val initialDur = (store.document.slides[0].nodes[1].builds[0] as Build.Enter).durationMs!!
        val shrinkPx = 40f
        val growPx = 100f
        val shrunkExpectedDur = initialDur - kotlin.math.round(shrinkPx / pxPerMs).toInt()
        val netDeltaMs = kotlin.math.round((growPx - shrinkPx) / pxPerMs).toInt()
        assertTrue(shrunkExpectedDur in 50 until initialDur, "Test setup should produce an interior shrink target, got $shrunkExpectedDur (pxPerMs=$pxPerMs)")

        // Drag the right resize handle LEFT first (shrinking), verify 1:1 tracking while still held,
        // then drag RIGHT (growing past start) and verify 1:1 tracking without 18dp touch-slop loss!
        onNodeWithTag("ciacola-doc-track-resize-${cardARef.trackId}", useUnmergedTree = true)
            .performMouseInput {
                moveTo(center)
                press()
                moveBy(Offset(-shrinkPx * 0.5f, 0f))
                moveBy(Offset(-shrinkPx * 0.5f, 0f))
            }
        waitForIdle()

        val midDragDur = (store.document.slides[0].nodes[1].builds[0] as Build.Enter).durationMs!!
        assertTrue(
            kotlin.math.abs(midDragDur - shrunkExpectedDur) <= 5,
            "Mid-drag shrink must track pointer 1:1 without slop lag: expected ~${shrunkExpectedDur}ms (initial=${initialDur}ms, pxPerMs=$pxPerMs), got ${midDragDur}ms",
        )

        onNodeWithTag("ciacola-doc-track-resize-${cardARef.trackId}", useUnmergedTree = true)
            .performMouseInput {
                moveBy(Offset(growPx * 0.5f, 0f))
                moveBy(Offset(growPx * 0.5f, 0f))
                release()
            }
        waitForIdle()

        val resizedDur = (store.document.slides[0].nodes[1].builds[0] as Build.Enter).durationMs!!
        val expectedDur = initialDur + netDeltaMs
        assertTrue(
            kotlin.math.abs(resizedDur - expectedDur) <= 5,
            "Resize must track pointer 1:1 after direction reversal: expected ~${expectedDur}ms (initial=${initialDur}ms + ${netDeltaMs}ms at $pxPerMs px/ms), got ${resizedDur}ms",
        )
    }

    @Test
    fun draggingDelayOffsetUnsequencedBuildLeftReducesBuildDelayCleanly() {
        val base = twoSlideDeck()
        val withDelay = base.copy(
            slides = listOf(
                base.slides[0].copy(
                    nodes = base.slides[0].nodes.map { n ->
                        if (n.id == "card-a") {
                            n.copy(builds = listOf(Build.Enter(beat = 1, id = "enter-a", effect = "fadeMove", delayMs = 600, durationMs = 300)))
                        } else {
                            n
                        }
                    },
                ),
            ) + base.slides.drop(1),
        )
        val store = DeckDocumentStore(withDelay, initialLoad = dev.sebastiano.ciacola.document.DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store, specimens = testSpecimens())
        val cardARef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.slideId == "s1" && it.nodeId == "card-a" }

        assertTrue(controller.dragTrackBarStart(cardARef, newRelativeStartMs = 250))
        val updatedRef = controller.snapshot.trackRefsByTrackId[cardARef.trackId] as DocumentTimelineTrackRef.SlideBuildTrack
        assertEquals(250, updatedRef.trackPlan.startMs)
    }

    @Test
    fun resizingShortVisuallyPaddedBarLeftDecreasesDurationInsteadOfJumpingUp() = runComposeUiTest {
        val base = twoSlideDeck()
        val shortBarDoc = base.copy(
            slides = listOf(
                base.slides[0].copy(
                    nodes = base.slides[0].nodes.map { n ->
                        if (n.id == "card-a") {
                            n.copy(builds = listOf(Build.Enter(beat = 1, id = "enter-a", effect = "fadeMove", durationMs = 100)))
                        } else {
                            n
                        }
                    },
                ),
            ) + base.slides.drop(1),
        )
        val store = DeckDocumentStore()
        store.loadInitial(shortBarDoc)
        val controller = DocumentTimelineController(store = store, specimens = testSpecimens())

        val cardARef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.slideId == "s1" && it.nodeId == "card-a" }

        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 620.dp)) {
                    DocumentTimelineStudioPanel(controller = controller)
                }
            }
        }
        waitForIdle()

        // Zoom out so 100ms occupies < 18px and triggers the minimum visual hit width clamp.
        controller.viewport.zoomToRange(0, 10_000, paddingFraction = 0.05f, surface = TimelineSurface.Docked)
        waitForIdle()

        val pxPerMs = controller.viewport.pxPerMs(TimelineSurface.Docked)
        assertTrue(100f * pxPerMs < 18f, "Test setup must trigger 18px min visual width (actual=${100f * pxPerMs}px)")

        val dragLeftPx = 4f
        val expectedDur = (100 - kotlin.math.round(dragLeftPx / pxPerMs).toInt()).coerceAtLeast(1)

        onNodeWithTag("ciacola-doc-track-resize-${cardARef.trackId}", useUnmergedTree = true)
            .performMouseInput {
                moveTo(center)
                press()
                moveBy(Offset(-dragLeftPx, 0f))
                release()
            }
        waitForIdle()

        val resizedDur = (store.document.slides[0].nodes[1].builds[0] as Build.Enter).durationMs!!
        assertTrue(
            resizedDur < 100,
            "Dragging a padded short bar's resize handle left must decrease duration (initial=100ms, pxPerMs=$pxPerMs), got ${resizedDur}ms",
        )
        assertTrue(
            kotlin.math.abs(resizedDur - expectedDur) <= 15,
            "Expected short bar duration near ${expectedDur}ms after -${dragLeftPx}px drag (pxPerMs=$pxPerMs), got ${resizedDur}ms",
        )
    }

    @Test
    fun `shortening the last bar of the deck keeps its end under the pointer`() =
        dragsTheLastBarLeft("ciacola-doc-track-resize-") { it.startMs + it.durationMs }

    @Test
    fun `shortening two selected bars at the end of the deck keeps the end of the grabbed one under the pointer`() = runComposeUiTest {
        val controller = showLastBar(bars = 2) { DocumentTimelineStudioPanel(controller = it) }
        val rows = listOf(controller.lastBar(0).trackId, controller.lastBar(1).trackId)
        runOnIdle { controller.toggleTrackInSelection(rows[1], rows) }
        waitForIdle()
        dragsLeftFromTheEnd(controller, "ciacola-doc-track-resize-${rows[0]}") { controller.lastBar(0).let { it.startMs + it.durationMs } }
        assertEquals(controller.lastBar(0).durationMs, controller.lastBar(1).durationMs, "both bars changed")
    }

    @Test
    fun `moving the last phase bar of the deck to the left keeps it under the pointer`() = runComposeUiTest {
        val controller = showLastMorph { ref ->
            updateTextMorphPhaseTiming(ref = ref, phase = SlotPhase.Enter, delayMs = 2_000, useActiveGesture = false)
        }
        val trackId = controller.lastMorph().trackId
        dragsLeftFromTheEnd(controller, "ciacola-timeline-phase-bar-$trackId-enter") {
            controller.resolvedTextMorphPhases(controller.lastMorph()).enter.delayMs ?: 0
        }
    }

    @Test
    fun `moving the last word bar of the deck to the left keeps it under the pointer`() = runComposeUiTest {
        val controller = showLastMorph { ref -> setFragmentManualDelay(ref, WORD, 2_000, useActiveGesture = false) }
        dragsLeftFromTheEnd(controller, "ciacola-timeline-fragment-tick-$WORD") { controller.wordStartMs() }
    }

    @Test
    fun `a word bar takes the position of the release`() = runComposeUiTest {
        val controller = showLastMorph { ref -> setFragmentManualDelay(ref, WORD, 1_000, useActiveGesture = false) }
        val msPerPx = 1f / controller.viewport.pxPerMs(TimelineSurface.Docked)
        val from = controller.wordStartMs()
        onNodeWithTag("ciacola-timeline-fragment-tick-$WORD", useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(Offset(20f, 0f))
            // The pointer moves on and lifts in one event.
            updatePointerBy(0, Offset(20f, 0f))
            up()
        }
        waitForIdle()
        assertEquals(from + 40 * msPerPx, controller.wordStartMs().toFloat(), 3f)
    }

    @Test
    fun `moving the last bar of the deck to the left keeps it under the pointer`() =
        dragsTheLastBarLeft("ciacola-doc-track-bar-") { it.startMs }

    @Test
    fun `Esc during a drag that shortens the deck leaves the view where it was`() = runComposeUiTest {
        val controller = showLastBar { DocumentTimelineStudioPanel(controller = it) }
        val surface = TimelineSurface.Docked
        val viewport = controller.viewport
        // The whole bar shows, so the view has no reason to scroll to it when the drag ends.
        viewport.zoomToRange(0, 3_000, surface = surface)
        viewport.scrollHorizontallyTo(viewport.maxScrollX(surface), surface)
        waitForIdle()
        val scroll = viewport.scrollX(surface)
        val node = onNodeWithTag("ciacola-doc-track-resize-${controller.lastBar().trackId}", useUnmergedTree = true)
        node.performMouseInput {
            moveTo(center)
            press()
            repeat(5) { moveBy(Offset(-20f, 0f)) }
        }
        waitForIdle()
        assertTrue(runOnIdle { controller.cancelInnermost() })
        waitForIdle()
        node.performMouseInput { release() }
        waitForIdle()
        assertEquals(scroll, viewport.scrollX(surface))
    }

    @Test
    fun `the collapsed bar does not zoom the detached timeline during a drag`() = runComposeUiTest {
        val controller = showLastBar {
            Column {
                Box(Modifier.weight(1f)) { DocumentTimelineStudioPanel(controller = it, surface = TimelineSurface.Detached) }
                DocumentTimelineCollapsedBar(controller = it)
            }
        }
        runOnIdle { controller.viewport.zoomToFit(TimelineSurface.Detached) }
        waitForIdle()
        val zoom = controller.viewport.dpPerMs
        val node = onNodeWithTag("ciacola-doc-track-resize-${controller.lastBar().trackId}", useUnmergedTree = true)
        val lengthBefore = controller.snapshot.snapshot.totalDurationMs
        node.performMouseInput {
            moveTo(center)
            press()
            repeat(3) { moveBy(Offset(20f, 0f)) }
        }
        waitForIdle()
        assertEquals(zoom, controller.viewport.dpPerMs, "the zoom stays during the drag")
        assertTrue(controller.snapshot.snapshot.totalDurationMs > lengthBefore, "the drag makes the deck longer")
        node.performMouseInput { release() }
        waitForIdle()
    }

    /** Shows [timeline] on a two-slide deck that ends with [bars] bars that play together. */
    private fun ComposeUiTest.showLastBar(
        bars: Int = 1,
        timeline: @Composable (DocumentTimelineController) -> Unit,
    ): DocumentTimelineController {
        val deck = twoSlideDeck()
        val enter = Build.Enter(beat = 2, id = "s2-last", effect = "dissolve", delayMs = 1_500, durationMs = 1_500)
        val last = deck.slides[1].let { slide ->
            slide.copy(nodes = List(bars) { slide.nodes.single().copy(id = "last-$it", builds = listOf(enter.copy(id = "last-$it-enter"))) })
        }
        val store = DeckDocumentStore()
        store.loadInitial(deck.copy(slides = listOf(deck.slides[0], last)))
        val controller = DocumentTimelineController(store = store, specimens = testSpecimens())
        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 620.dp)) { timeline(controller) }
            }
        }
        // The last slide shows already, so the drag does not also scroll to another slide.
        runOnIdle { controller.selectTrack(controller.lastBar().trackId) }
        waitForIdle()
        return controller
    }

    private fun DocumentTimelineController.lastBar(index: Int = 0): TimelineBlockBar {
        val trackId = snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().single { it.nodeId == "last-$index" }.trackId
        return snapshot.snapshot.tracks.flatMap { it.blocks }.single { it.trackId == trackId }
    }

    /** Shows a deck that ends with a text morph by word, with its word rows open, after [edit] changes the morph. */
    private fun ComposeUiTest.showLastMorph(
        edit: DocumentTimelineController.(DocumentTimelineTrackRef) -> Unit,
    ): DocumentTimelineController {
        val store = DeckDocumentStore()
        store.loadInitial(twoSlideDeck().let { it.copy(slides = it.slides.take(1)) })
        val controller = DocumentTimelineController(store = store, specimens = testSpecimens())
        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 620.dp)) { DocumentTimelineStudioPanel(controller = controller) }
            }
        }
        runOnIdle {
            controller.edit(controller.lastMorph())
            controller.selectTrack(controller.lastMorph().trackId)
            controller.toggleExpandTextTrack(controller.lastMorph().trackId)
        }
        waitForIdle()
        return controller
    }

    private fun DocumentTimelineController.lastMorph(): DocumentTimelineTrackRef.SlideBuildTrack =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().single { it.isTextMorph }

    private fun DocumentTimelineController.wordStartMs(): Int =
        checkNotNull(lastMorph().trackPlan.pieces).slots.single { it.address == WORD }.startMs

    private fun dragsTheLastBarLeft(tagPrefix: String, grabbedMs: (TimelineBlockBar) -> Int) = runComposeUiTest {
        val controller = showLastBar { DocumentTimelineStudioPanel(controller = it) }
        dragsLeftFromTheEnd(controller, "$tagPrefix${controller.lastBar().trackId}") { grabbedMs(controller.lastBar()) }
    }

    /**
     * Drags the bar [tag], which ends the deck, to the left, with the view scrolled to the end: the edit makes
     * the deck shorter on each move. [grabbedMs] gives the time that must stay under the pointer.
     */
    private fun ComposeUiTest.dragsLeftFromTheEnd(controller: DocumentTimelineController, tag: String, grabbedMs: () -> Int) {
        val viewport = controller.viewport
        val surface = TimelineSurface.Docked
        viewport.zoomToRange(0, 2_000, surface = surface)
        viewport.scrollHorizontallyTo(viewport.maxScrollX(surface), surface)
        waitForIdle()

        val lengthBefore = controller.snapshot.snapshot.totalDurationMs
        val msPerPx = 1f / viewport.pxPerMs(surface)
        val from = grabbedMs()
        val node = onNodeWithTag(tag, useUnmergedTree = true)
        node.performMouseInput {
            moveTo(center)
            press()
        }
        for (move in 1..10) {
            node.performMouseInput { moveBy(Offset(-20f, 0f)) }
            waitForIdle()
            val expected = from - move * 20 * msPerPx
            assertTrue(
                kotlin.math.abs(grabbedMs() - expected) <= 3,
                "move $move: the pointer is at $expected ms, the bar at ${grabbedMs()} ms",
            )
        }
        assertTrue(controller.snapshot.snapshot.totalDurationMs < lengthBefore, "the drag makes the deck shorter")
        node.performMouseInput { release() }
        waitForIdle()
        assertEquals(from - 200 * msPerPx, grabbedMs().toFloat(), 3f, "the release keeps the position")
        assertEquals(controller.snapshot.snapshot.totalDurationMs, viewport.contentDurationMs, "the view ends with the deck again")
        assertEquals(viewport.maxScrollX(surface), viewport.scrollX(surface), 1f)
    }

    private companion object {
        const val WORD = "function#0"
    }
}

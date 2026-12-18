package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.mutableStateOf
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurvePresetCatalog
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TimelineModelTest {

    @Test
    fun headerBandOrdersBeatsBeforeOutgoingZeroLengthTransitionOnRealDeck() {
        val controller = TimelineFixtures.controller()
        val snapshot = controller.snapshot
        val trans = snapshot.transitionHeader("s001", "s002")!!
        val s2Base = snapshot.beatHeader("s002", 0)!!
        assertEquals(0, trans.segmentMs, "Fixture transition must be zero-length")
        assertEquals(trans.startMs, s2Base.startMs, "Zero-length transition must tie with the next slide's base beat")

        val keys = buildHeaderBandEntries(snapshot).map { it.key }
        val transIdx = keys.indexOf("trans:s001:s002")
        assertTrue(transIdx > keys.indexOf("beat:s001:1"), "Transition must follow every beat of its slide: $keys")
        assertTrue(transIdx < keys.indexOf("slide:s002"), "Transition must precede the next slide segment: $keys")
        assertTrue(transIdx < keys.indexOf("beat:s002:0"), "s002 B0 must never appear before s001→s002: $keys")
    }

    @Test
    fun headerBandOrderingIsByConstructionForSyntheticTies() {
        fun beat(slide: String, scene: Int, idx: Int, start: Int) =
            DocumentBeatHeaderInfo(slide, scene, idx, start, 0, BeatSpec(), emptyList())
        val trans01 = DocumentTransitionHeaderInfo("a", "b", 0, 1, 1_000, 0, TransitionSpec(type = TransitionType.None), emptyList())
        val trans12 = DocumentTransitionHeaderInfo("b", "c", 1, 2, 2_000, 0, TransitionSpec(type = TransitionType.None), emptyList())
        // Feed headers in the worst order (sorted by start only, transitions after their target beats).
        val snap = DocumentTimelineSnapshot.Empty.copy(
            snapshot = DeckTimelineSnapshot(
                totalDurationMs = 3_000,
                slides = listOf(
                    SlideSectionBar(0, "A", 0, 1_000, 0, 0, 2),
                    SlideSectionBar(1, "B", 1_000, 2_000, 0, 0, 1),
                    SlideSectionBar(2, "C", 2_000, 3_000, 0, 0, 1),
                ),
                eventBeats = emptyList(),
                tracks = emptyList(),
            ),
            beatHeaders = listOf(beat("c", 2, 0, 2_000), beat("b", 1, 0, 1_000), beat("a", 0, 1, 500), beat("a", 0, 0, 0)),
            transitionHeaders = listOf(trans12, trans01),
        )
        val entries = buildHeaderBandEntries(snap)
        assertEquals(
            listOf(
                "slide:a", "beat:a:0", "beat:a:1", "trans:a:b",
                "slide:b", "beat:b:0", "trans:b:c",
                "slide:c", "beat:c:0",
            ),
            entries.map { it.key },
        )
        assertEquals(entries, entries.sortedWith(HEADER_BAND_ORDER))
        val labels = entries.filterIsInstance<HeaderBandEntry.Slide>().map { it.label }
        assertEquals(listOf("Slide 1", "Slide 2", "Slide 3"), labels, "Untitled slides fall back to plain names")
    }

    @Test
    fun headerBandKeepsItsShapeWhileOnlyTimesChange() {
        fun snap(shiftMs: Int, transitionMs: Int = 0, nodes: List<String> = emptyList()) = DocumentTimelineSnapshot.Empty.copy(
            snapshot = DeckTimelineSnapshot(
                totalDurationMs = 3_000 + shiftMs,
                slides = listOf(SlideSectionBar(0, "A", 0, 1_000 + shiftMs, 0, 0, 2), SlideSectionBar(1, "B", 1_000 + shiftMs, 3_000 + shiftMs, 0, 0, 1)),
                eventBeats = emptyList(),
                tracks = emptyList(),
            ),
            beatHeaders = listOf(
                DocumentBeatHeaderInfo("a", 0, 0, 0, 500, BeatSpec(), nodes),
                DocumentBeatHeaderInfo("a", 0, 1, 500 + shiftMs, 500, BeatSpec(stagger = Stagger(manual = mapOf("n" to shiftMs))), nodes),
                DocumentBeatHeaderInfo("b", 1, 0, 1_000 + shiftMs, 2_000, BeatSpec(), emptyList()),
            ),
            transitionHeaders = listOf(
                DocumentTransitionHeaderInfo("a", "b", 0, 1, 1_000 + shiftMs, transitionMs, TransitionSpec(type = TransitionType.None), emptyList()),
            ),
        )
        val plan = mutableStateOf(snap(0))
        val times = HeaderBandTimes { HeaderBandEntries(buildHeaderBandEntries(plan.value)) }
        val shape = times.shape.value
        val laterStep = shape.beats.first { it.info.beatIndex == 1 }
        assertEquals(500, times.current(laterStep).startMs)

        // A bar drag: the later step and the next slide start later, and the step's delay changes.
        plan.value = snap(200)
        assertSame(shape, times.shape.value, "only the times changed, so the shape is the same object")
        assertEquals(shape, times.live().withoutTimes())
        assertEquals(700, times.current(laterStep).startMs)
        assertEquals(1_200, times.current(shape.slides.last()).startMs)
        // Each kind of change outside the times gives a new shape.
        for (changed in listOf(snap(200, transitionMs = 300), snap(200, nodes = listOf("n")))) {
            val live = HeaderBandEntries(buildHeaderBandEntries(changed))
            assertFalse(shape.isShapeOf(live), "the entries changed in more than their times")
            assertTrue(live.withoutTimes() != shape)
        }
    }

    @Test
    fun slideScopeShowsOnlyLoopsReferencedByTheActiveSlide() {
        val controller = TimelineFixtures.controller()
        val snapshot = controller.snapshot
        val loops = snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
        val pulse = loops.single { it.specimenRef == "demo.pulse" }
        val wave = loops.single { it.specimenRef == "demo.wave" }
        assertEquals(setOf(0, 2), pulse.sceneIndices, "Shared pulse loop belongs to slides 1 and 3")
        assertEquals(setOf(1), wave.sceneIndices)

        fun loopIdsOn(scene: Int) = filterTracksForScope(snapshot, TimelineTrackFilterMode.CurrentSlide, scene, "")
            .mapNotNull { (snapshot.trackRefsByTrackId[it.trackId] as? DocumentTimelineTrackRef.LoopTrackBar)?.loopId }
            .toSet()

        assertEquals(setOf(pulse.loopId), loopIdsOn(0))
        assertEquals(setOf(wave.loopId), loopIdsOn(1), "Slide 2 must not leak the pulse loop from slides 1 and 3")
        assertEquals(setOf(pulse.loopId), loopIdsOn(2))

        // Every non-loop row in scope belongs to the active slide (zero leaks).
        for (scene in 0..2) {
            val rows = filterTracksForScope(snapshot, TimelineTrackFilterMode.CurrentSlide, scene, "")
            assertTrue(rows.all { it.sceneIndex == null || it.sceneIndex == scene })
        }
        val all = filterTracksForScope(snapshot, TimelineTrackFilterMode.AllSlides, 1, "")
        assertEquals(snapshot.snapshot.tracks.size, all.size)
        // Search matches plain labels and raw ids alike.
        assertTrue(filterTracksForScope(snapshot, TimelineTrackFilterMode.AllSlides, 0, "scene begins").isNotEmpty())
        assertTrue(filterTracksForScope(snapshot, TimelineTrackFilterMode.AllSlides, 0, "s1:prose").isNotEmpty())
    }

    @Test
    fun loopTrackBarsAreConfinedToEachDeclaringSlideAndDoNotSpillAcrossNeighbors() {
        val controller = TimelineFixtures.controller()
        val snap = controller.snapshot
        val slidesByScene = snap.snapshot.slides.associateBy { it.sceneIndex }
        val pulseRef = snap.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
            .single { it.specimenRef == "demo.pulse" }
        val waveRef = snap.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
            .single { it.specimenRef == "demo.wave" }

        val pulseRow = snap.snapshot.tracks.single { it.trackId == pulseRef.trackId }
        val waveRow = snap.snapshot.tracks.single { it.trackId == waveRef.trackId }

        // Shared pulse loop appears on slides 0 and 2 (never spilling onto slide 1).
        assertEquals(listOf(0, 2), pulseRow.blocks.map { it.sceneIndex })
        for (block in pulseRow.blocks) {
            val slide = slidesByScene.getValue(block.sceneIndex)
            assertTrue(block.startMs >= slide.startMs, "Loop block start ${block.startMs} precedes slide ${slide.startMs}")
            assertTrue(
                block.startMs + block.durationMs <= slide.endMs,
                "Loop block end ${block.startMs + block.durationMs} spilled past slide end ${slide.endMs}",
            )
            assertEquals(4_000L, block.loopPeriodMs, "True loop period must remain intact for Loop sub-comp & inspector")
            assertEquals(pulseRef, snap.blockRefsByBlockId[block.id])
        }

        // Single-slide wave loop (6000 ms period on a 350 ms slide) stays strictly inside slide 1.
        assertEquals(listOf(1), waveRow.blocks.map { it.sceneIndex })
        val waveBlock = waveRow.blocks.single()
        val slide1 = slidesByScene.getValue(1)
        assertTrue(waveBlock.startMs >= slide1.startMs)
        assertTrue(
            waveBlock.startMs + waveBlock.durationMs <= slide1.endMs,
            "6000ms loop spilled past 350ms slide: block=[${waveBlock.startMs}..${waveBlock.startMs + waveBlock.durationMs}] vs slide=[${slide1.startMs}..${slide1.endMs}]",
        )
        assertEquals(6_000L, waveBlock.loopPeriodMs)
    }

    @Test
    fun loopsPlayThroughTransitionsAndMergeWhenSharedWhileNonLoopBuildsNeverOverlapTransitions() {
        val specimens = deckSpecimens {
            specimen("demo.shared", "Shared Loop") {
                loop("time", label = "Shared", periodMs = 4_000L)
                content {}
            }
            specimen("demo.only1", "Only Slide 1") {
                loop("time", label = "Only 1", periodMs = 5_000L)
                content {}
            }
            specimen("demo.only3", "Only Slide 3") {
                loop("time", label = "Only 3", periodMs = 5_000L)
                content {}
            }
        }
        val doc = DeckDocument(
            id = "transition-loop-rules",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    title = "One",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(id = "n1:shared", frame = FrameSpec(0.0, 0.0, 100.0, 100.0), specimen = SpecimenPayload("demo.shared")),
                        NodeSpec(id = "n1:only1", frame = FrameSpec(0.0, 0.0, 100.0, 100.0), specimen = SpecimenPayload("demo.only1")),
                        NodeSpec(
                            id = "n1:title",
                            frame = FrameSpec(0.0, 0.0, 400.0, 80.0),
                            text = TextPayload(value = RichTextValue.Plain("Title")),
                            builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)),
                        ),
                    ),
                    transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 400),
                ),
                SlideSpec(
                    id = "s2",
                    title = "Two",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(id = "n2:shared", frame = FrameSpec(0.0, 0.0, 100.0, 100.0), specimen = SpecimenPayload("demo.shared")),
                        NodeSpec(
                            id = "n2:body",
                            frame = FrameSpec(0.0, 0.0, 400.0, 80.0),
                            text = TextPayload(value = RichTextValue.Plain("Body")),
                            builds = listOf(Build.Enter(beat = 0, effect = "dissolve", durationMs = 250)),
                        ),
                    ),
                    transition = TransitionSpec(type = TransitionType.Push, direction = "left", durationMs = 400),
                ),
                SlideSpec(
                    id = "s3",
                    title = "Three",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(id = "n3:only3", frame = FrameSpec(0.0, 0.0, 100.0, 100.0), specimen = SpecimenPayload("demo.only3")),
                    ),
                ),
            ),
        )
        val controller = DocumentTimelineController(
            store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded),
            specimens = specimens,
        )
        val snap = controller.snapshot
        val tr12 = snap.transitionHeader("s1", "s2")!!
        val tr23 = snap.transitionHeader("s2", "s3")!!
        assertEquals(400, tr12.segmentMs)
        assertEquals(400, tr23.segmentMs)

        // 1. Non-looping builds NEVER overlap cross-slide transitions.
        val s1Build = snap.snapshot.tracks.single { it.trackId.contains("n1:title") }.blocks.single()
        val s2Build = snap.snapshot.tracks.single { it.trackId.contains("n2:body") }.blocks.single()
        assertTrue(s1Build.startMs + s1Build.durationMs <= tr12.startMs, "s1 build must finish before s1->s2 transition")
        assertTrue(s2Build.startMs >= tr12.startMs + tr12.segmentMs, "s2 beat-0 enter must start after s1->s2 transition")

        // 2. Slide-1-only loop keeps playing through s1->s2 transition and disappears at its end.
        val only1Block = snap.snapshot.tracks.single { it.trackId == "doc:loop:demo.only1/time" }.blocks.single()
        assertEquals(0, only1Block.startMs)
        assertEquals(tr12.startMs + tr12.segmentMs, only1Block.startMs + only1Block.durationMs)

        // 3. Shared loop on s1 AND s2 merges into one uninterrupted bar through s1->s2 and s2->s3.
        val sharedRow = snap.snapshot.tracks.single { it.trackId == "doc:loop:demo.shared/time" }
        assertEquals(1, sharedRow.blocks.size, "Adjacent shared loop must merge across the transition")
        val sharedBlock = sharedRow.blocks.single()
        assertEquals(0, sharedBlock.startMs)
        assertEquals(tr23.startMs + tr23.segmentMs, sharedBlock.startMs + sharedBlock.durationMs)
        assertEquals(1, sharedBlock.endSceneIndex)

        // 4. Slide-3-only loop enters at the start of s2->s3 transition and spans through s3.
        val only3Block = snap.snapshot.tracks.single { it.trackId == "doc:loop:demo.only3/time" }.blocks.single()
        assertEquals(tr23.startMs, only3Block.startMs)
        assertEquals(snap.snapshot.slides[2].endMs, only3Block.startMs + only3Block.durationMs)
    }

    @Test
    fun perScopeZoomMemoryRestoresEachScopesZoom() {
        val controller = TimelineFixtures.controller()
        val viewport = controller.viewport
        viewport.updateSurfaceMetrics(TimelineSurface.Docked, widthPx = 900f, surfaceDensity = 1f)
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        viewport.setZoomDpPerMs(0.4f, anchorX = 0f, surface = TimelineSurface.Docked)
        viewport.scrollHorizontallyTo(120f, TimelineSurface.Docked)
        val allZoom = viewport.dpPerMs
        val allScroll = viewport.scrollX(TimelineSurface.Docked)

        controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        viewport.setZoomDpPerMs(1.2f, anchorX = 0f, surface = TimelineSurface.Docked)
        val slideZoom = viewport.dpPerMs

        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        assertEquals(allZoom, viewport.dpPerMs, 1e-4f, "All scope must restore its zoom")
        assertEquals(allScroll, viewport.scrollX(TimelineSurface.Docked), 0.5f)
        assertTrue(controller.consumeScopeZoomRestored())
        assertFalse(controller.consumeScopeZoomRestored(), "Restored flag is consumed once")

        controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        assertEquals(slideZoom, viewport.dpPerMs, 1e-4f, "Slide scope must restore its zoom on the same slide")

        // Moving to another slide makes the Slide-scope memento stale: auto-framing takes over.
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        controller.updatePresentedLocation("s003", sceneIndex = 2, beatIndex = 0)
        controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        assertFalse(controller.consumeScopeZoomRestored())
    }

    @Test
    fun unifiedRulerFormatterCoversMsSecondsAndMinutes() {
        assertEquals("0ms", formatTimelineRulerLabel(0, 250))
        assertEquals("500ms", formatTimelineRulerLabel(500, 500))
        assertEquals("1500ms", formatTimelineRulerLabel(1_500, 500))
        assertEquals("2.5s", formatTimelineRulerLabel(2_500, 500))
        assertEquals("12.0s", formatTimelineRulerLabel(12_000, 500))
        assertEquals("2.05s", formatTimelineRulerLabel(2_050, 50))
        assertEquals("1s", formatTimelineRulerLabel(1_000, 1_000))
        assertEquals("10s", formatTimelineRulerLabel(10_000, 10_000))
        assertEquals("1:00", formatTimelineRulerLabel(60_000, 15_000))
        assertEquals("1:30", formatTimelineRulerLabel(90_000, 30_000))
        assertEquals("1:00.5", formatTimelineRulerLabel(60_500, 500))
        // Master ruler and loop sub-comp both go through the single formatter.
        assertEquals(formatTimelineRulerLabel(90_000, 30_000), formatMasterTimelineTick(90_000, 30_000))
        // Consecutive ticks are always distinct at every master step.
        for (step in listOf(50, 100, 250, 500, 1_000, 2_000, 5_000, 30_000, 60_000)) {
            val labels = (0..30).map { formatTimelineRulerLabel(it * step, step) }
            assertEquals(labels.size, labels.toSet().size, "Duplicate ruler labels at step $step: $labels")
        }
    }

    @Test
    fun trackLabelsArePlainWithBeatNumbersAndNoRawIds() {
        val controller = TimelineFixtures.controller()
        val labels = controller.snapshot.snapshot.tracks.map { it.label }
        assertTrue("Build 1 · A scene begins with a single line of prose" in labels, "the whole name; rows cut it by width (#515). Got $labels")
        assertTrue("Build 1 · An aside" in labels, "Got $labels")
        // Untitled slide 3 is named after its specimen's registry label, the issue's fallback before `Slide N` (#174).
        assertTrue(labels.any { it.startsWith("→ Pulse field · Dissolve") }, "Whole-slide transition reads plainly: $labels")
        assertTrue(labels.any { it == "Loop · Ambient pulse" })
        for (label in labels) {
            assertFalse(label.contains("@transition"), "Raw transition id leaked: $label")
            assertFalse(label.contains("s001") || label.contains("s1:"), "Raw slide/node id leaked: $label")
        }
        assertEquals(listOf("Intro", "Middle", "Pulse field"), controller.snapshot.snapshot.slides.map { it.label })
    }

    @Test
    fun curvePresetDisplayNamesNeverShowSerializedTuples() {
        assertEquals("Standard", TimelineDisplayNames.curveName(Curve.Bezier(0.2, 0.0, 0.0, 1.0)))
        assertEquals("Standard", TimelineDisplayNames.curveName(Curve.Preset("fastOutSlowIn")))
        assertEquals("Ease in-out", TimelineDisplayNames.curveName(Curve.EaseInOut))
        assertEquals("Ease out", TimelineDisplayNames.curveName(Curve.EaseOut))
        assertEquals("Ease in", TimelineDisplayNames.curveName(Curve.EaseIn))
        assertEquals("Linear", TimelineDisplayNames.curveName(Curve.Linear))
        assertEquals("Linear", TimelineDisplayNames.curveName(Curve.Bezier(0.0, 0.0, 1.0, 1.0)))
        assertEquals("Spring", TimelineDisplayNames.curveName(Curve.Spring(0.7, 380.0)))
        assertEquals("Custom", TimelineDisplayNames.curveName(Curve.Bezier(0.11, 0.7, 0.3, 0.93)))
        assertEquals("Pop: overshoot", TimelineDisplayNames.curveName(Curve.Preset("keynote.pop")))
        assertEquals("Fade and move: leave", TimelineDisplayNames.curveName(Curve.Preset("keynote.fadeMoveExit")))
        assertEquals("Custom", TimelineDisplayNames.curveName(Curve.Preset("not-a-preset")))
        assertEquals(curveShortLabel(Curve.Bezier(0.2, 0.0, 0.0, 1.0)), "Standard")
        for (entry in CurvePresetCatalog.entries) {
            assertFalse(entry.name.contains("Bezier("))
            assertEquals(entry.name, TimelineDisplayNames.curveName(entry.curve), "Label and picker disagree on ${entry.id}")
        }
        assertEquals(
            listOf("Standard", "Ease in-out", "Ease out", "Ease in", "Ease", "Linear", "Spring"),
            CurvePresetCatalog.entries.take(7).map { it.name },
        )
    }

    @Test
    fun selectTracksForNodeHighlightsWithoutEchoAndTrackClicksNotifyNode() {
        val controller = TimelineFixtures.controller()
        val notified = mutableListOf<String?>()
        controller.onSelectedNodeChanged = { notified += it }
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)

        // Stage/Design -> Timeline: selects the node's primary track, never echoes back.
        controller.selectTracksForNode("s001", "s1:prose")
        val sel = assertIs<DocumentTimelineSelection.Track>(controller.selection)
        val ref = controller.snapshot.trackRefsByTrackId[sel.trackId] as DocumentTimelineTrackRef.SlideBuildTrack
        assertEquals("s1:prose", ref.nodeId)
        assertEquals("s1:prose", controller.highlightedNodeId)
        assertTrue(notified.isEmpty(), "selectTracksForNode must not fire onSelectedNodeChanged")
        val nonceAfterStage = controller.revealRequestNonce
        assertTrue(nonceAfterStage > 0, "Stage selection must request a reveal")

        // Specimen nodes reveal their ambient loop.
        controller.selectTracksForNode("s002", "wave")
        assertIs<DocumentTimelineSelection.Loop>(controller.selection)

        // Timeline -> Stage: clicking another node's track fires the hook with that node.
        val asideTrack = controller.snapshot.snapshot.tracks.first { row ->
            (controller.snapshot.trackRefsByTrackId[row.trackId] as? DocumentTimelineTrackRef.SlideBuildTrack)?.nodeId == "s1:aside"
        }
        controller.selectTrack(asideTrack.trackId)
        assertEquals(listOf<String?>("s1:aside"), notified)
        assertEquals("s1:aside", controller.highlightedNodeId)
        controller.selectTrack(asideTrack.trackId)
        assertEquals(1, notified.size, "Re-selecting the same track must not re-fire")

        // Deselecting on stage clears the track selection + highlight.
        controller.selectTracksForNode("s001", null)
        assertEquals(DocumentTimelineSelection.None, controller.selection)
        assertNull(controller.highlightedNodeId)

        // A node with no tracks keeps the highlight but leaves no stale track selected.
        controller.selectTrack(asideTrack.trackId)
        controller.selectTracksForNode("s001", "no-such-node")
        assertEquals(DocumentTimelineSelection.None, controller.selection)
    }

    @Test
    fun selectingANodeWithoutTracksClearsAPreviousNodesLoopSelection() {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s002", sceneIndex = 0, beatIndex = 0)

        // Select a specimen whose primary timeline row is its ambient loop.
        controller.selectTracksForNode("s002", "wave")
        assertIs<DocumentTimelineSelection.Loop>(controller.selection)

        // Selecting a node with no tracks of its own must not leave the loop inspector on screen.
        controller.selectTracksForNode("s002", "no-such-node")
        assertEquals(DocumentTimelineSelection.None, controller.selection)
        assertEquals("no-such-node", controller.highlightedNodeId)
    }

    @Test
    fun upDownStepTheTrackSelectionThroughVisibleRowsWithoutTouchingTheDocument() {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 0)
        val rows = controller.snapshot.snapshot.tracks
            .filter { controller.snapshot.trackRefsByTrackId[it.trackId] !is DocumentTimelineTrackRef.LoopTrackBar }
            .take(3)
        assertTrue(rows.size == 3, "Fixture needs at least three track rows")
        val ids = rows.map { it.trackId }
        val revisionBefore = controller.store.revision

        // Nothing selected: Down starts at the first row, Up at the last.
        assertTrue(controller.selectAdjacentTrack(ids, 1))
        assertEquals(ids[0], (controller.selection as DocumentTimelineSelection.Track).trackId)
        controller.clearSelection()
        assertTrue(controller.selectAdjacentTrack(ids, -1))
        assertEquals(ids[2], (controller.selection as DocumentTimelineSelection.Track).trackId)

        // Steps clamp at the ends.
        assertTrue(controller.selectAdjacentTrack(ids, -1))
        assertEquals(ids[1], (controller.selection as DocumentTimelineSelection.Track).trackId)
        assertTrue(controller.selectAdjacentTrack(ids, -1))
        assertFalse(controller.selectAdjacentTrack(ids, -1), "Up on the first row has nowhere to go")
        assertEquals(ids[0], (controller.selection as DocumentTimelineSelection.Track).trackId)

        assertEquals(revisionBefore, controller.store.revision, "Track traversal must never edit the document")
    }

    @Test
    fun fragmentSummaryReadsAsCountAndCascade() {
        assertEquals("12 words · 45ms cascade", fragmentSummaryLabel(12, MorphBy.Word, Stagger(ms = 45)))
        assertEquals("1 character · together", fragmentSummaryLabel(1, MorphBy.Character, Stagger(ms = 0)))
        assertEquals("3 lines · 20ms cascade", fragmentSummaryLabel(3, MorphBy.Line, Stagger(ms = 20)))
    }

    @Test
    fun transportLayoutCollapsesByPriority() {
        val wide = transportBarLayoutFor(androidx.compose.ui.unit.Dp(1_200f))
        assertEquals(TransportZoomMode.Slider, wide.zoomMode)
        assertTrue(wide.inlineFilterField)
        val mid = transportBarLayoutFor(androidx.compose.ui.unit.Dp(800f))
        assertEquals(TransportZoomMode.Slider, mid.zoomMode)
        assertFalse(mid.inlineFilterField)
        val narrow = transportBarLayoutFor(androidx.compose.ui.unit.Dp(680f))
        assertEquals(TransportZoomMode.Buttons, narrow.zoomMode)
        // The grouped toolbar (#156) needs 640dp for the zoom buttons, Fit and the scope control.
        assertEquals(TransportZoomMode.Menu, transportBarLayoutFor(androidx.compose.ui.unit.Dp(600f)).zoomMode)
        val tiny = transportBarLayoutFor(androidx.compose.ui.unit.Dp(500f))
        assertEquals(TransportZoomMode.Menu, tiny.zoomMode)
        assertTrue(tiny.compactTimecode)
        assertTrue(transportBarLayoutFor(androidx.compose.ui.unit.Dp(400f)).scopeInMenu)
    }

    @Test
    fun containerNodeNamesUseConsistentPlainGroupRowColumnLabels() {
        val stackNode = dev.sebastiano.ciacola.document.NodeSpec(
            id = "foundation-shared-card",
            stack = dev.sebastiano.ciacola.document.ContainerPayload(),
        )
        val rowNode = dev.sebastiano.ciacola.document.NodeSpec(
            id = "hero-row",
            row = dev.sebastiano.ciacola.document.ContainerPayload(),
        )
        val colNode = dev.sebastiano.ciacola.document.NodeSpec(
            id = "hero-col",
            column = dev.sebastiano.ciacola.document.ContainerPayload(),
        )
        assertEquals("Group · Foundation shared card", TimelineDisplayNames.nodeName(stackNode, stackNode.id))
        assertEquals("Row · Hero row", TimelineDisplayNames.nodeName(rowNode, rowNode.id))
        assertEquals("Column · Hero col", TimelineDisplayNames.nodeName(colNode, colNode.id))
    }
}

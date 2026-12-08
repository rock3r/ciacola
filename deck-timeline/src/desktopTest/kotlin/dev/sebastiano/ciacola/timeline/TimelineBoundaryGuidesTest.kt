package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TimelineBoundaryGuidesTest {

    private fun beat(slide: String, scene: Int, idx: Int, start: Int, segment: Int) =
        DocumentBeatHeaderInfo(slide, scene, idx, start, segment, BeatSpec(), emptyList())

    /**
     * Slide A (0..1000, beats at 0, 400 and 700) → Magic Move 1000..1400 → slide B (1400..2000,
     * beats at 1400 and 1600) → zero-length cut at 2000 → slide C (2000..2500, one beat).
     */
    private fun syntheticSnapshot(): DocumentTimelineSnapshot {
        val magicMove = DocumentTransitionHeaderInfo(
            "a", "b", 0, 1, 1_000, 400, TransitionSpec(type = TransitionType.MagicMove, durationMs = 400), emptyList(),
        )
        val cut = DocumentTransitionHeaderInfo("b", "c", 1, 2, 2_000, 0, TransitionSpec(type = TransitionType.None), emptyList())
        return DocumentTimelineSnapshot.Empty.copy(
            snapshot = DeckTimelineSnapshot(
                totalDurationMs = 2_500,
                slides = listOf(
                    SlideSectionBar(0, "A", 0, 1_000, 0, 0, 3),
                    SlideSectionBar(1, "B", 1_400, 2_000, 0, 0, 2),
                    SlideSectionBar(2, "C", 2_000, 2_500, 0, 0, 1),
                ),
                eventBeats = emptyList(),
                tracks = emptyList(),
            ),
            beatHeaders = listOf(
                beat("a", 0, 0, 0, 400), beat("a", 0, 1, 400, 300), beat("a", 0, 2, 700, 300),
                beat("b", 1, 0, 1_400, 200), beat("b", 1, 1, 1_600, 400),
                beat("c", 2, 0, 2_000, 500),
            ),
            transitionHeaders = listOf(magicMove, cut),
        )
    }

    @Test
    fun guideTimesComeFromTheHeaderBandEntries() {
        val guides = buildTimelineGuides(buildHeaderBandEntries(syntheticSnapshot()))

        assertEquals(listOf(0, 1_000, 1_400, 2_000, 2_500), guides.slideBoundariesMs, "Full lines at each slide's start and end")
        assertEquals(listOf(400, 700, 1_600), guides.beatsMs, "Dotted lines only at beats that are not slide boundaries")
        assertEquals(listOf(1_000 to 1_400), guides.transitionRangesMs, "Only a transition with a type and a length gets a column")
    }

    @Test
    fun guideXsMatchTheHeaderBandAndFollowZoomAndScroll() {
        val entries = buildHeaderBandEntries(syntheticSnapshot())
        val guides = buildTimelineGuides(entries)
        val surface = TimelineSurface.Docked
        val viewport = TimelineViewportState()
        viewport.contentDurationMs = 2_500
        viewport.updateSurfaceMetrics(surface, widthPx = 1_000f, surfaceDensity = 2f)
        viewport.setZoomDpPerMs(0.25f, anchorX = 0f, surface = surface)

        // The header band draws each beat tick at `xForTime(beat.startMs)`: the guide sits at the same x.
        val headerBeatX = entries.filterIsInstance<HeaderBandEntry.Beat>().single { it.startMs == 700 }
            .let { viewport.xForTime(it.startMs.toFloat(), surface) }
        var xs = timelineGuideXs(guides, viewport, surface, widthPx = 1_000f)
        assertEquals((TIMELINE_LEFT_PAD_DP + 700 * 0.25f) * 2f, headerBeatX)
        assertTrue(headerBeatX in xs.beatXs, "Beat guide must share the header band's x: ${xs.beatXs}")
        assertEquals(listOf(232f, 382f, 832f), xs.beatXs)
        assertEquals(listOf(32f, 532f, 732f), xs.slideBoundaryXs, "Only visible slide boundaries are kept")
        assertEquals(listOf(532f to 732f), xs.transitionXRanges)

        // Zoom in: positions scale with dpPerMs, and guides past the right edge drop out.
        viewport.setZoomDpPerMs(0.5f, anchorX = 0f, surface = surface)
        xs = timelineGuideXs(guides, viewport, surface, widthPx = 1_000f)
        assertEquals(listOf(32f), xs.slideBoundaryXs)
        assertEquals(listOf(432f, 732f), xs.beatXs)
        assertEquals(emptyList(), xs.transitionXRanges)

        // Scroll right by 1000px: every guide moves left by the same amount.
        viewport.scrollHorizontallyBy(1_000f, surface)
        xs = timelineGuideXs(guides, viewport, surface, widthPx = 1_000f)
        assertEquals(listOf(32f, 432f), xs.slideBoundaryXs)
        assertEquals(listOf(632f), xs.beatXs)
        assertEquals(listOf(32f to 432f), xs.transitionXRanges)
    }

    @Test
    fun realDeckGuidesUseTheSnapshotBeatsAndTransitions() {
        val snapshot = TimelineFixtures.controller().snapshot
        val guides = buildTimelineGuides(buildHeaderBandEntries(snapshot))

        val dissolve = snapshot.transitionHeader("s002", "s003")!!
        assertEquals(listOf(dissolve.startMs to dissolve.startMs + dissolve.segmentMs), guides.transitionRangesMs)
        val innerBeats = snapshot.beatHeaders.map { it.startMs }.filter { it !in guides.slideBoundariesMs }.distinct().sorted()
        assertEquals(innerBeats, guides.beatsMs)
        assertTrue(guides.beatsMs.isNotEmpty(), "The fixture has beats inside its slides")
        assertTrue(dissolve.startMs in guides.slideBoundariesMs && dissolve.startMs + dissolve.segmentMs in guides.slideBoundariesMs)
    }
}

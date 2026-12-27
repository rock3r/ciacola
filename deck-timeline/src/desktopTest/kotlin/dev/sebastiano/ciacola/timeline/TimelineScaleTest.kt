package dev.sebastiano.ciacola.timeline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TimelineScaleTest {

    private fun syntheticLargeSnapshot(
        slideCount: Int = 136,
        totalTracks: Int = 700,
        slideDurationMs: Int = 6_200,
    ): DeckTimelineSnapshot {
        val totalDurationMs = slideCount * slideDurationMs
        val slides = List(slideCount) { s ->
            val start = s * slideDurationMs
            SlideSectionBar(
                sceneIndex = s,
                label = "Slide ${s + 1}",
                startMs = start,
                endMs = start + slideDurationMs,
                overlapInMs = 0,
                overlapOutMs = 0,
                beatCount = 2,
            )
        }
        val beats = List(slideCount) { s ->
            EventBeatLine(
                beatGlobalIndex = s,
                stateIndex = s,
                sceneIndex = s,
                frameIndex = 0,
                timeMs = s * slideDurationMs,
                segmentDurationMs = slideDurationMs,
                isSlideBoundary = s > 0,
                isInjected = false,
            )
        }
        val spans = List(slideCount) { s ->
            StateTimeSpan(
                stateIndex = s,
                sceneIndex = s,
                frameIndex = 0,
                startMs = s * slideDurationMs,
                durationMs = slideDurationMs,
                isBoundary = false,
                isHold = true,
            )
        }
        val tracks = List(totalTracks) { t ->
            val sceneIdx = t % slideCount
            val start = sceneIdx * slideDurationMs + ((t / slideCount) * 400)
            TimelineTrackRow(
                trackId = "track-$t",
                label = "Slide ${sceneIdx + 1} · Track $t",
                category = TrackCategory.Build,
                sceneIndex = sceneIdx,
                blocks = listOf(
                    TimelineBlockBar(
                        id = "blk-$t",
                        trackId = "track-$t",
                        label = "Track $t",
                        category = TrackCategory.Build,
                        sceneIndex = sceneIdx,
                        triggerBeatInScene = 0,
                        startMs = start,
                        durationMs = 500,
                    ),
                ),
            )
        }
        return DeckTimelineSnapshot(
            totalDurationMs = totalDurationMs,
            slides = slides,
            eventBeats = beats,
            tracks = tracks,
            stateSpans = spans,
        )
    }

    @Test
    fun zoomToFitFits500sAnd840sDecksOnDockedAndDetachedViewports() {
        assertEquals(0.0005f, MIN_DP_PER_MS, "MIN_DP_PER_MS must be lowered to 0.0005f for 136-slide scale")

        for (durationMs in listOf(430_000, 500_000, 840_000)) {
            for (surface in listOf(TimelineSurface.Docked, TimelineSurface.Detached)) {
                for (density in listOf(1f, 2f)) {
                    val vp = TimelineViewportState()
                    vp.updateSurfaceMetrics(surface, widthPx = 1_000f * density, surfaceDensity = density)
                    vp.markSurfaceActive(surface)
                    vp.contentDurationMs = durationMs
                    vp.zoomToFit(surface)

                    assertTrue(vp.dpPerMs >= MIN_DP_PER_MS, "dpPerMs=${vp.dpPerMs} must be >= $MIN_DP_PER_MS")
                    assertTrue(
                        vp.contentWidthDp <= vp.viewportWidthDp(surface) + 0.5f,
                        "duration=${durationMs}ms surface=$surface density=$density must fit within 1000dp viewport " +
                            "(contentWidthDp=${vp.contentWidthDp})",
                    )
                    assertEquals(0f, vp.maxScrollDp(surface), 0.5f, "Fit zoom must require zero horizontal scroll")
                    assertTrue(
                        vp.xForTime(durationMs.toFloat(), surface) <= vp.viewportWidthPx(surface),
                        "End of ${durationMs}ms deck must be visible in viewport",
                    )
                    assertTrue(vp.isNearFit(surface))
                }
            }
        }
    }

    @Test
    fun masterRulerTickStepsAreNonOverlappingAcrossZoomLevels() {
        val zoomLevelsDpPerMs = listOf(
            MIN_DP_PER_MS,
            0.001f,
            0.00184f,
            0.00214f,
            0.004f,
            0.01f,
            0.03f,
            0.12f,
            0.72f,
            MAX_DP_PER_MS,
        )
        for (dpPerMs in zoomLevelsDpPerMs) {
            val majorStep = chooseMasterRulerTickStepMs(dpPerMs)
            val spacingDp = majorStep * dpPerMs
            assertTrue(
                spacingDp >= 84f,
                "At dpPerMs=$dpPerMs, majorStep=${majorStep}ms gives spacing=${spacingDp}dp (< 84dp)",
            )

            val label0 = formatTimelineRulerLabel(0, majorStep)
            val label1 = formatTimelineRulerLabel(majorStep, majorStep)
            val label2 = formatTimelineRulerLabel(majorStep * 2, majorStep)
            assertTrue(label0.isNotBlank() && label1.isNotBlank() && label2.isNotBlank())
            assertTrue(label1 != label2, "Consecutive major ticks must have distinct labels ($label1 vs $label2)")
        }

        assertEquals("10s", formatTimelineRulerLabel(10_000, 10_000))
        assertEquals("30s", formatTimelineRulerLabel(30_000, 30_000))
        assertEquals("1:00", formatTimelineRulerLabel(60_000, 60_000))
        assertEquals("1:30", formatTimelineRulerLabel(90_000, 30_000))
        assertEquals("2:00", formatTimelineRulerLabel(120_000, 120_000))
        assertEquals("5:00", formatTimelineRulerLabel(300_000, 300_000))
    }
}

package dev.sebastiano.ciacola.timeline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Timeline interaction and formatting invariants: stage overlay at rest, header `+` placement, one ruler unit, group labels. */
class TimelineInteractionTest {

    @Test
    fun stageOverlayShowsPillOnlyWhileHoveringAndSkipsTheOutlineForTheStageSelection() {
        val rest = timelineStageOverlayDecision("s1:title", hoveringTrack = false, stageSelectedNodeIds = setOf("s1:title"))
        assertFalse(rest.drawLabelPill, "No floating pill at rest")
        assertFalse(rest.drawOutline, "One outline per selection: the stage chrome already outlines it")
        assertFalse(rest.drawMotionPath, "No motion-path marker at rest")

        val other = timelineStageOverlayDecision("s1:title", hoveringTrack = false, stageSelectedNodeIds = setOf("s1:body"))
        assertTrue(other.drawOutline)
        assertFalse(other.drawLabelPill)

        val hover = timelineStageOverlayDecision("s1:title", hoveringTrack = true, stageSelectedNodeIds = setOf("s1:title"))
        assertTrue(hover.drawLabelPill)
        assertTrue(hover.drawOutline)
        assertTrue(hover.drawMotionPath)

        val dragging = timelineStageOverlayDecision("s1:title", hoveringTrack = false, stageSelectedNodeIds = emptySet(), gestureActive = true)
        assertTrue(dragging.drawMotionPath, "The motion path shows during an active drag")
        assertFalse(dragging.drawLabelPill)
    }

    @Test
    fun addBuildButtonStaysInsideTheActiveSegmentAndHidesWhenItCannotFit() {
        val btn = 16f
        // Wide segment: right-aligned inside it.
        assertEquals(181f, assertNotNull(addBeatButtonLeft(startX = 100f, endX = 200f, widthPx = 1000f, btnPx = btn, minSlackPx = 8f)))
        // 7px segment in `All` scope: no button, never spilling over earlier slides.
        assertNull(addBeatButtonLeft(startX = 500f, endX = 507f, widthPx = 1000f, btnPx = btn, minSlackPx = 8f))
        // Segment scrolled half off the left edge: clamped inside the visible part.
        val clamped = assertNotNull(addBeatButtonLeft(startX = -300f, endX = 40f, widthPx = 1000f, btnPx = btn, minSlackPx = 8f))
        assertTrue(clamped >= 2f && clamped + btn <= 38f, "left=$clamped")
        // Segment entirely off-screen.
        assertNull(addBeatButtonLeft(startX = 1100f, endX = 1300f, widthPx = 1000f, btnPx = btn, minSlackPx = 8f))
    }

    @Test
    fun rulerUsesOneUnitPickedFromTheStepAndVisibleRange() {
        val ticks = listOf(0, 500, 1_000, 1_500, 2_000, 2_500)
        val labels = ticks.map { formatTimelineRulerLabel(it, 500, maxVisibleMs = 2_500) }
        assertEquals(listOf("0.0s", "0.5s", "1.0s", "1.5s", "2.0s", "2.5s"), labels, "Never mix 1500ms with 2.0s")
        assertEquals(TimelineRulerUnit.Millis, timelineRulerUnitFor(250, 1_500))
        assertEquals(listOf("0ms", "250ms", "1500ms"), listOf(0, 250, 1_500).map { formatTimelineRulerLabel(it, 250, maxVisibleMs = 1_750) })
        assertEquals(TimelineRulerUnit.MinSec, timelineRulerUnitFor(15_000, 75_000))
        assertEquals(listOf("0:45", "1:00", "1:15"), listOf(45_000, 60_000, 75_000).map { formatTimelineRulerLabel(it, 15_000, maxVisibleMs = 75_000) })
        assertEquals("10s", formatTimelineRulerLabel(10_000, 10_000, maxVisibleMs = 50_000))
    }

    @Test
    fun emptyTransitionHoverSpringSqueezesBothNeighborsAndBumpsTheirTitles() {
        val restLeft = computeSlideHeaderVisualSpan(0f, 200f, leftSeamPop = 0f, rightSeamPop = 0f, halfGapPx = 10f, leftNeighborTitleBumpPx = 3f)
        val restRight = computeSlideHeaderVisualSpan(200f, 400f, leftSeamPop = 0f, rightSeamPop = 0f, halfGapPx = 10f, leftNeighborTitleBumpPx = 3f)
        assertEquals(200f, restLeft.rightX)
        assertEquals(200f, restRight.leftX)
        assertEquals(0f, restLeft.leftTitleNudgePx)
        assertEquals(0f, restRight.leftTitleNudgePx)

        // Hovering the seam at x=200 opens a 20px pocket and bumps both titles outward.
        val popLeft = computeSlideHeaderVisualSpan(0f, 200f, leftSeamPop = 0f, rightSeamPop = 1f, halfGapPx = 10f, leftNeighborTitleBumpPx = 3f)
        val popRight = computeSlideHeaderVisualSpan(200f, 400f, leftSeamPop = 1f, rightSeamPop = 0f, halfGapPx = 10f, leftNeighborTitleBumpPx = 3f)
        assertEquals(190f, popLeft.rightX)
        assertEquals(210f, popRight.leftX)
        assertEquals(-3f, popLeft.leftTitleNudgePx)
        assertEquals(20f, popRight.leftX - popLeft.rightX)

        // Narrow slide clips never collapse past 4px width even when squeezed from both sides.
        val narrow = computeSlideHeaderVisualSpan(100f, 110f, leftSeamPop = 1f, rightSeamPop = 1f, halfGapPx = 10f, leftNeighborTitleBumpPx = 3f)
        assertTrue(narrow.rightX - narrow.leftX >= 4f, "Narrow slide collapsed: $narrow")
    }

    @Test
    fun activeTransitionReservesHalfPillWidthSoNeighborsAndAddBeatButtonDoNotOverlap() {
        val pillW = 80f
        val gap = 2f
        val reserve = pillW / 2f + gap // 42f around seam at x=300
        val pillLeft = 300f - pillW / 2f // 260f
        val pillRight = 300f + pillW / 2f // 340f

        val outSpan = computeSlideHeaderVisualSpan(
            baseLeftX = 0f,
            baseRightX = 300f,
            leftSeamPop = 0f,
            rightSeamPop = 0f,
            halfGapPx = 10f,
            leftNeighborTitleBumpPx = 3f,
            rightFixedReservePx = reserve,
        )
        val inSpan = computeSlideHeaderVisualSpan(
            baseLeftX = 300f,
            baseRightX = 600f,
            leftSeamPop = 0f,
            rightSeamPop = 0f,
            halfGapPx = 10f,
            leftNeighborTitleBumpPx = 3f,
            leftFixedReservePx = reserve,
        )
        assertEquals(pillLeft - gap, outSpan.rightX)
        assertEquals(pillRight + gap, inSpan.leftX)
        assertEquals(0f, outSpan.leftTitleNudgePx)

        val btn = 16f
        val addLeft = assertNotNull(
            addBeatButtonLeft(
                startX = outSpan.leftX,
                endX = outSpan.rightX,
                widthPx = 1000f,
                btnPx = btn,
                minSlackPx = 8f,
            ),
        )
        assertTrue(addLeft + btn <= pillLeft - gap, "Add-beat button [$addLeft..${addLeft + btn}] overlapped pillLeft=$pillLeft")

        // Very narrow slide cannot host an add-beat button or collapse below 4px.
        val tinySpan = computeSlideHeaderVisualSpan(
            baseLeftX = 290f,
            baseRightX = 300f,
            leftSeamPop = 0f,
            rightSeamPop = 0f,
            halfGapPx = 10f,
            leftNeighborTitleBumpPx = 3f,
            leftFixedReservePx = reserve,
            rightFixedReservePx = reserve,
        )
        assertTrue(tinySpan.rightX - tinySpan.leftX >= 4f)
        assertNull(addBeatButtonLeft(tinySpan.leftX, tinySpan.rightX, widthPx = 1000f, btnPx = btn, minSlackPx = 8f))
    }

    @Test
    fun allScopeGroupHeadersAndExcerptsReadAsPlainLanguage() {
        assertEquals("Slide 3", timelineSlideGroupLabel(null, 2))
        assertEquals("Web", TimelineDisplayNames.stripMarkdownPunctuation("**Web**"))
        assertEquals("", TimelineDisplayNames.stripMarkdownPunctuation("**"))
        assertEquals("Heading", TimelineDisplayNames.stripMarkdownPunctuation("## Heading"))
        assertEquals("snake_case stays", TimelineDisplayNames.stripMarkdownPunctuation("snake_case stays"))
    }
}

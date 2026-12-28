package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StageSmartGuideEngineTest {

    private fun space(vararg targets: Rect, baselines: List<TextBaselineTarget> = emptyList()) =
        SmartGuideSpace(targets.toList(), stageWidth = 1920f, stageHeight = 1080f, baselines = baselines)

    private val card = Rect(700f, 300f, 900f, 500f)

    @Test
    fun centreSnapsToTheSlideCentreWithinAScreenSpaceThreshold() {
        // 15 stage units from the centre: inside 5px at 0.3 zoom (16.7 units), outside at 1.0 (5 units).
        val zoomedOut = StageSmartGuideEngine.move(space(), card, Offset(145f, 0f), viewportScale = 0.3f)
        assertEquals(960f, zoomedOut.bounds.center.x, 0.01f)
        assertTrue(zoomedOut.guides.alignment.any { it.kind == AlignmentGuideKind.SlideCenter && it.axis == GuideAxis.X })

        val actualSize = StageSmartGuideEngine.move(space(), card, Offset(145f, 0f), viewportScale = 1f)
        assertEquals(945f, actualSize.bounds.center.x, 0.01f)
        assertTrue(actualSize.guides.alignment.none { it.kind == AlignmentGuideKind.SlideCenter && it.axis == GuideAxis.X })

        // At 0.6 zoom the radius is 8.3 units: 8 away snaps, 10 away does not.
        assertEquals(960f, StageSmartGuideEngine.move(space(), card, Offset(152f, 0f), 0.6f).bounds.center.x, 0.01f)
        assertEquals(950f, StageSmartGuideEngine.move(space(), card, Offset(150f, 0f), 0.6f).bounds.center.x, 0.01f)
    }

    @Test
    fun edgesSnapToOtherElementsAndToTheSlideEdges() {
        val target = Rect(200f, 620f, 400f, 740f)
        val toElement = StageSmartGuideEngine.move(space(target), card, Offset(-494f, 0f), viewportScale = 0.6f)
        assertEquals(200f, toElement.bounds.left, 0.01f)
        val guide = toElement.guides.alignment.first { it.kind == AlignmentGuideKind.Element && it.position == 200f }
        assertEquals(300f, guide.spanStart, 0.01f)
        assertEquals(740f, guide.spanEnd, 0.01f)

        val toSlideEdge = StageSmartGuideEngine.move(space(), card, Offset(-697f, 0f), viewportScale = 1f)
        assertEquals(0f, toSlideEdge.bounds.left, 0.01f)
        assertTrue(toSlideEdge.guides.alignment.any { it.kind == AlignmentGuideKind.SlideEdge && it.position == 0f })
    }

    @Test
    fun primaryModifierDisablesSnappingAndShiftLocksTheAxis() {
        val free = StageSmartGuideEngine.move(space(), card, Offset(158f, 2f), 0.6f, snapDisabled = true)
        assertEquals(Offset(158f, 2f), free.delta)
        assertTrue(free.guides.isEmpty)

        val locked = StageSmartGuideEngine.move(space(), card, Offset(120f, 24f), 1f, snapDisabled = true, axisLock = true)
        assertEquals(Offset(120f, 0f), locked.delta)

        val resize = StageSmartGuideEngine.resize(space(Rect(500f, 0f, 600f, 50f)), Rect(100f, 100f, 497f, 200f), resizeEdgesFor(StageResizeHandle.E), 1f, snapDisabled = true)
        assertEquals(497f, resize.bounds.right, 0.01f)
        assertTrue(resize.guides.isEmpty)
    }

    @Test
    fun movingNextToARowMatchesAnExistingGapAndShowsEqualSpacing() {
        val a = Rect(100f, 100f, 200f, 200f)
        val b = Rect(300f, 100f, 400f, 200f)
        val result = StageSmartGuideEngine.move(space(a, b), Rect(600f, 100f, 700f, 200f), Offset(-103f, 0f), 1f)
        assertEquals(500f, result.bounds.left, 0.01f)
        val spacing = result.guides.spacing.single { it.axis == GuideAxis.X }
        assertEquals(100f, spacing.gap, 0.01f)
        assertEquals(listOf(400f to 500f, 200f to 300f), spacing.gaps.map { it.start to it.end })
    }

    @Test
    fun movingBetweenTwoNeighboursSnapsToEqualGapsOnBothSides() {
        val a = Rect(100f, 100f, 200f, 200f)
        val b = Rect(500f, 100f, 600f, 200f)
        val result = StageSmartGuideEngine.move(space(a, b), Rect(296f, 100f, 396f, 200f), Offset.Zero, 1f)
        assertEquals(300f, result.bounds.left, 0.01f)
        val spacing = result.guides.spacing.single { it.axis == GuideAxis.X }
        assertEquals(100f, spacing.gap, 0.01f)
        assertEquals(2, spacing.gaps.size)
    }

    @Test
    fun hiddenAbsentAndExcludedElementsAreNotTargets() {
        val visible = SmartGuideCandidate("visible", Rect(1500f, 900f, 1600f, 1000f))
        val transparent = SmartGuideCandidate("transparent", Rect(50f, 800f, 150f, 900f), alpha = 0f)
        val absent = SmartGuideCandidate("absent", Rect(50f, 800f, 150f, 900f), present = false)
        val moving = SmartGuideCandidate("moving", Rect(50f, 800f, 150f, 900f))
        val targets = StageSmartGuideEngine.targetsFrom(listOf(visible, transparent, absent, moving), excludedIds = setOf("moving"))
        assertEquals(listOf(visible.bounds), targets)

        // Left edge 2 units from the hidden nodes' edge: nothing snaps.
        val result = StageSmartGuideEngine.move(space(*targets.toTypedArray()), Rect(100f, 800f, 200f, 900f), Offset(-48f, 0f), 1f)
        assertEquals(52f, result.bounds.left, 0.01f)
        assertTrue(result.guides.alignment.none { it.axis == GuideAxis.X })
    }

    /** A box without a width and a height was not laid out: it is at the slide's corner, not where it draws. */
    @Test
    fun aFlatLineIsATargetAndMatchesNoSize() {
        val flat = SmartGuideCandidate("flat", Rect(400f, 300f, 800f, 300f))
        val empty = SmartGuideCandidate("empty", Rect.Zero)
        val targets = StageSmartGuideEngine.targetsFrom(listOf(flat, empty), excludedIds = emptySet())
        assertEquals(listOf(flat.bounds), targets)

        val moved = StageSmartGuideEngine.move(space(*targets.toTypedArray()), Rect(1000f, 600f, 1200f, 800f), Offset(0f, -297f), 1f)
        assertEquals(300f, moved.bounds.top, 0.01f)
        assertTrue(moved.guides.alignment.any { it.axis == GuideAxis.Y && it.position == 300f })

        val edges = ResizeEdges(left = false, top = false, right = true, bottom = true)
        val guides = StageSmartGuideEngine.resizeGuides(space(*targets.toTypedArray()), Rect(1000f, 700f, 1200f, 700f), edges)
        assertTrue(guides.sizeMatches.isEmpty(), "two flat lines have no height to match")
    }

    @Test
    fun multiSelectionSnapsByItsCombinedBounds() {
        val union = StageArrangeMath.unionBounds(listOf(Rect(600f, 100f, 650f, 150f), Rect(700f, 300f, 760f, 350f)))!!
        val target = Rect(1000f, 500f, 1100f, 600f)
        val result = StageSmartGuideEngine.move(space(target), union, Offset(237f, 0f), 1f)
        assertEquals(240f, result.delta.x, 0.01f)
        assertEquals(1000f, result.bounds.right, 0.01f)
    }

    @Test
    fun resizingSnapsTheMovingEdgeAndMatchesSizes() {
        val target = Rect(500f, 100f, 700f, 200f)
        val toEdge = StageSmartGuideEngine.resize(space(target), Rect(100f, 100f, 497f, 200f), resizeEdgesFor(StageResizeHandle.E), 1f)
        assertEquals(500f, toEdge.bounds.right, 0.01f)
        assertEquals(100f, toEdge.bounds.left, 0.01f)
        assertEquals(3f, toEdge.delta.x, 0.01f)

        val toSize = StageSmartGuideEngine.resize(space(target), Rect(100f, 400f, 298f, 450f), resizeEdgesFor(StageResizeHandle.SE), 1f)
        assertEquals(300f, toSize.bounds.right, 0.01f)
        val match = toSize.guides.sizeMatches.single { it.axis == GuideAxis.X }
        assertEquals(200f, match.size, 0.01f)
        assertEquals(listOf(Rect(100f, 400f, 300f, 450f), target), match.rects)

        // A symmetric resize moves both edges, so it keeps the raw size.
        val symmetric = StageSmartGuideEngine.resize(space(target), Rect(100f, 100f, 497f, 200f), resizeEdgesFor(StageResizeHandle.E, symmetric = true), 1f)
        assertEquals(0f, symmetric.delta.x, 0.01f)
    }

    @Test
    fun textOfDifferentSizesSnapsBaselinesNotTops() {
        // A large heading: top 300, baseline 60 below it. A smaller text: baseline 57 below its top.
        val heading = Rect(600f, 300f, 900f, 380f)
        val space = space(heading, baselines = listOf(TextBaselineTarget(heading, first = 360f, last = 360f)))
        val body = Rect(100f, 500f, 300f, 570f)
        // Raw top 301.5: the top is 1.5 from the heading's top and the baseline 1.5 from its baseline.
        val result = StageSmartGuideEngine.move(space, body, Offset(0f, -198.5f), 1f, baselines = BaselineOffsets(first = 57f, last = 57f))
        assertEquals(303f, result.bounds.top, 0.01f)
        val guide = result.guides.alignment.single { it.kind == AlignmentGuideKind.Baseline }
        assertEquals(GuideAxis.Y, guide.axis)
        assertEquals(360f, guide.position, 0.01f)
        assertEquals(100f, guide.spanStart, 0.01f)
        assertEquals(900f, guide.spanEnd, 0.01f)
        assertTrue(result.guides.alignment.none { it.axis == GuideAxis.Y && it.position == 300f })

        // Shapes have no baselines: the same move snaps the top instead.
        val shape = StageSmartGuideEngine.move(space, body, Offset(0f, -198.5f), 1f)
        assertEquals(300f, shape.bounds.top, 0.01f)
    }
}

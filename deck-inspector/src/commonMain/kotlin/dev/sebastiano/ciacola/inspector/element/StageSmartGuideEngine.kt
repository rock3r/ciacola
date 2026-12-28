package dev.sebastiano.ciacola.inspector.element

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Snap radius in screen pixels. The engine converts it to stage units, so snapping feels the same at every zoom. */
const val SMART_GUIDE_THRESHOLD_SCREEN_PX = 5f

/** Inset of the slide's safe-area guides, in stage units. */
const val STAGE_SAFE_MARGIN_PX = 28f

/** Two values closer than this (stage units, the frame grid is 0.5) count as equal for guides. */
private const val MATCH_EPSILON = 0.5f

/** Largest number of spacing segments or size matches reported for one guide, so busy slides stay readable. */
private const val MAX_GUIDE_ITEMS = 8

/** The axis a guide measures along. [X] guides are vertical lines at an x position; [Y] guides are horizontal lines. */
enum class GuideAxis { X, Y }

/** What an alignment guide lines up with. */
enum class AlignmentGuideKind { SlideCenter, SlideEdge, SafeMargin, Element, Baseline }

/** A straight alignment line at [position] along [axis], drawn from [spanStart] to [spanEnd] on the other axis. */
@Immutable
data class AlignmentGuide(
    val axis: GuideAxis,
    val position: Float,
    val spanStart: Float,
    val spanEnd: Float,
    val kind: AlignmentGuideKind,
)

/** One measured gap: it runs from [start] to [end] along [axis] at the cross-axis coordinate [cross]. */
@Immutable
data class SpacingGap(val axis: GuideAxis, val start: Float, val end: Float, val cross: Float) {
    val length: Float get() = end - start
}

/** Equal-spacing indicator: every gap in [gaps] measures [gap] stage units. The first gap belongs to the moving element. */
@Immutable
data class SpacingGuide(val axis: GuideAxis, val gap: Float, val gaps: List<SpacingGap>)

/** Size match while resizing: every rect in [rects] has the same width ([GuideAxis.X]) or height ([GuideAxis.Y]). The first rect is the resized one. */
@Immutable
data class SizeMatchGuide(val axis: GuideAxis, val size: Float, val rects: List<Rect>)

/** Every guide to draw for the current gesture frame. */
@Immutable
data class SmartGuides(
    val alignment: List<AlignmentGuide> = emptyList(),
    val spacing: List<SpacingGuide> = emptyList(),
    val sizeMatches: List<SizeMatchGuide> = emptyList(),
) {
    val isEmpty: Boolean get() = alignment.isEmpty() && spacing.isEmpty() && sizeMatches.isEmpty()

    companion object {
        val None = SmartGuides()
    }
}

/**
 * The outcome of one snap. For a move, [delta] is the total snapped delta to apply to the selection. For a resize,
 * [delta] is the correction to add to the moving edges' raw delta. [bounds] is the snapped rect in both cases.
 */
@Immutable
data class SmartGuideResult(val bounds: Rect, val delta: Offset, val guides: SmartGuides)

/** A slide element that may act as a snap target. */
@Immutable
data class SmartGuideCandidate(
    val id: String,
    val bounds: Rect,
    val alpha: Float = 1f,
    val present: Boolean = true,
)

/**
 * Text baselines of a moving text element, measured down from the top of its bounds in stage units (the element's
 * scale already applied). [first] is the first line's baseline and [last] the last line's.
 */
@Immutable
data class BaselineOffsets(val first: Float, val last: Float)

/** Text baselines of a target text element in absolute stage y coordinates. */
@Immutable
data class TextBaselineTarget(val bounds: Rect, val first: Float, val last: Float)

/** Which edges of a rect a resize moves. */
@Immutable
data class ResizeEdges(val left: Boolean, val top: Boolean, val right: Boolean, val bottom: Boolean) {
    internal fun movesStart(axis: GuideAxis) = if (axis == GuideAxis.X) left else top
    internal fun movesEnd(axis: GuideAxis) = if (axis == GuideAxis.X) right else bottom
}

/**
 * What a gesture snaps against along one axis: [places] are the rects to line up with and to keep an equal space
 * from, [sizes] the ones to match in size. They differ when the gesture itself moves or resizes other elements.
 * With [sizesOnly], the edges do not end where the gesture puts them, so nothing lines up, not even with the slide.
 */
class AxisTargets(places: List<Rect>, val sizes: List<Rect> = places, val sizesOnly: Boolean = false) {
    val places: List<Rect> = if (sizesOnly) emptyList() else places
}

/**
 * The fixed geometry one gesture snaps against: the [targets] (other visible elements, in stage units) and the slide.
 * Build it once when a gesture starts; the reference gaps between targets are computed lazily and reused.
 */
class SmartGuideSpace(
    val targets: List<Rect>,
    val stageWidth: Float,
    val stageHeight: Float,
    val safeMargin: Float = STAGE_SAFE_MARGIN_PX,
    /** Baselines of the visible text targets. Text baselines snap first to first and last to last. */
    val baselines: List<TextBaselineTarget> = emptyList(),
    /** The part of [targets] that counts along each axis. */
    private val targetsX: AxisTargets = AxisTargets(targets),
    private val targetsY: AxisTargets = AxisTargets(targets),
) {
    internal val referenceGapsX: List<ReferenceGap> by lazy { referenceGaps(targetsX.places, GuideAxis.X) }
    internal val referenceGapsY: List<ReferenceGap> by lazy { referenceGaps(targetsY.places, GuideAxis.Y) }

    internal fun along(axis: GuideAxis) = if (axis == GuideAxis.X) targetsX else targetsY

    internal fun referenceGaps(axis: GuideAxis) = if (axis == GuideAxis.X) referenceGapsX else referenceGapsY

    internal fun extent(axis: GuideAxis) = if (axis == GuideAxis.X) stageWidth else stageHeight
}

/** A gap between two neighbouring targets on the same row ([GuideAxis.X]) or column ([GuideAxis.Y]). */
internal class ReferenceGap(val gap: Float, val segment: SpacingGap)

/**
 * Pure smart-guide geometry for Studio's stage: alignment, equal spacing and size matching. It knows nothing about
 * pointers, documents or drawing: callers pass rects in stage units and get back a snapped rect plus the guides to draw.
 */
object StageSmartGuideEngine {

    /**
     * The rects worth snapping to: present, visible candidates that are not in [excludedIds] and have a real size.
     * A flat line has one: only its height or its width is 0.
     */
    fun targetsFrom(candidates: List<SmartGuideCandidate>, excludedIds: Set<String>): List<Rect> =
        candidates.filter { c ->
            c.present && c.alpha > 0.05f && c.id !in excludedIds && (c.bounds.width > 0f || c.bounds.height > 0f)
        }.map { it.bounds }

    /**
     * Snaps a move of [startBounds] by [rawDelta]. [viewportScale] is screen pixels per stage unit.
     * [snapDisabled] (the primary modifier held) returns the raw move with no guides. [axisLock] keeps the dominant axis.
     * [baselines] are the moving text element's baselines; they snap to other text baselines on the y axis.
     */
    fun move(
        space: SmartGuideSpace,
        startBounds: Rect,
        rawDelta: Offset,
        viewportScale: Float,
        snapDisabled: Boolean = false,
        axisLock: Boolean = false,
        thresholdScreenPx: Float = SMART_GUIDE_THRESHOLD_SCREEN_PX,
        baselines: BaselineOffsets? = null,
    ): SmartGuideResult {
        val lockToX = axisLock && abs(rawDelta.x) >= abs(rawDelta.y)
        val lockToY = axisLock && !lockToX
        val base = when {
            lockToX -> Offset(rawDelta.x, 0f)
            lockToY -> Offset(0f, rawDelta.y)
            else -> rawDelta
        }
        val candidate = startBounds.translate(base)
        if (snapDisabled) return SmartGuideResult(candidate, base, SmartGuides.None)

        val threshold = thresholdStage(thresholdScreenPx, viewportScale)
        val dx = if (lockToY) 0f else bestCorrection(moveSnaps(space, candidate, GuideAxis.X, threshold), threshold)
        val dy = if (lockToX) {
            0f
        } else {
            bestCorrection(moveSnaps(space, candidate, GuideAxis.Y, threshold) + baselineSnaps(space, candidate, baselines), threshold)
        }
        val delta = Offset(base.x + dx, base.y + dy)
        val snapped = startBounds.translate(delta)

        val alignment = ArrayList<AlignmentGuide>()
        val spacing = ArrayList<SpacingGuide>()
        for (axis in GuideAxis.entries) {
            if ((axis == GuideAxis.X && lockToY) || (axis == GuideAxis.Y && lockToX)) continue
            alignment += alignmentGuides(space, snapped, axis, Anchor.entries)
            spacing += spacingGuides(space, snapped, axis, before = true, after = true)
        }
        if (!lockToX) alignment += baselineGuides(space, snapped, baselines)
        return SmartGuideResult(snapped, delta, SmartGuides(alignment, spacing))
    }

    /**
     * Snaps the moving [edges] of [proposed], a rect already resized by the raw pointer delta. Only an axis where
     * exactly one edge moves snaps; a symmetric resize still shows guides but keeps the raw size.
     */
    fun resize(
        space: SmartGuideSpace,
        proposed: Rect,
        edges: ResizeEdges,
        viewportScale: Float,
        snapDisabled: Boolean = false,
        thresholdScreenPx: Float = SMART_GUIDE_THRESHOLD_SCREEN_PX,
    ): SmartGuideResult {
        if (snapDisabled) return SmartGuideResult(proposed, Offset.Zero, SmartGuides.None)
        val threshold = thresholdStage(thresholdScreenPx, viewportScale)
        val dx = bestCorrection(resizeSnaps(space, proposed, GuideAxis.X, edges, threshold), threshold)
        val dy = bestCorrection(resizeSnaps(space, proposed, GuideAxis.Y, edges, threshold), threshold)
        val snapped = Rect(
            left = proposed.left + if (edges.left && !edges.right) dx else 0f,
            top = proposed.top + if (edges.top && !edges.bottom) dy else 0f,
            right = proposed.right + if (edges.right && !edges.left) dx else 0f,
            bottom = proposed.bottom + if (edges.bottom && !edges.top) dy else 0f,
        )
        return SmartGuideResult(snapped, Offset(dx, dy), resizeGuides(space, snapped, edges))
    }

    /** The guides for a resized rect as it was finally applied (after minimum sizes and text floors). */
    fun resizeGuides(space: SmartGuideSpace, rect: Rect, edges: ResizeEdges): SmartGuides {
        val alignment = ArrayList<AlignmentGuide>()
        val spacing = ArrayList<SpacingGuide>()
        val sizes = ArrayList<SizeMatchGuide>()
        for (axis in GuideAxis.entries) {
            val start = edges.movesStart(axis)
            val end = edges.movesEnd(axis)
            if (!start && !end) continue
            val anchors = buildList {
                if (start) add(Anchor.Start)
                if (end) add(Anchor.End)
            }
            alignment += alignmentGuides(space, rect, axis, anchors)
            spacing += spacingGuides(space, rect, axis, before = start, after = end)
            sizeMatchGuide(space, rect, axis)?.let { sizes += it }
        }
        return SmartGuides(alignment, spacing, sizes)
    }

    /** How far a snap reaches, in stage units. */
    internal fun thresholdStage(screenPx: Float, viewportScale: Float) = screenPx / viewportScale.coerceIn(0.05f, 8f)
}

// ---- Axis helpers -------------------------------------------------------------------------------------------------

private enum class Anchor { Start, Center, End }

private fun Rect.lo(axis: GuideAxis) = if (axis == GuideAxis.X) left else top
private fun Rect.hi(axis: GuideAxis) = if (axis == GuideAxis.X) right else bottom
private fun Rect.mid(axis: GuideAxis) = (lo(axis) + hi(axis)) / 2f
private fun Rect.size(axis: GuideAxis) = hi(axis) - lo(axis)
private fun Rect.crossLo(axis: GuideAxis) = if (axis == GuideAxis.X) top else left
private fun Rect.crossHi(axis: GuideAxis) = if (axis == GuideAxis.X) bottom else right
private fun Rect.anchor(axis: GuideAxis, anchor: Anchor) = when (anchor) {
    Anchor.Start -> lo(axis)
    Anchor.Center -> mid(axis)
    Anchor.End -> hi(axis)
}

private fun crossOverlap(a: Rect, b: Rect, axis: GuideAxis): Float =
    min(a.crossHi(axis), b.crossHi(axis)) - max(a.crossLo(axis), b.crossLo(axis))

private fun gapSegment(axis: GuideAxis, first: Rect, second: Rect): SpacingGap {
    val crossStart = max(first.crossLo(axis), second.crossLo(axis))
    val crossEnd = min(first.crossHi(axis), second.crossHi(axis))
    return SpacingGap(axis, first.hi(axis), second.lo(axis), (crossStart + crossEnd) / 2f)
}

// ---- Snap candidates ----------------------------------------------------------------------------------------------

private class Line(val position: Float, val kind: AlignmentGuideKind, val anchors: List<Anchor>, val source: Rect?)

private class Snap(val correction: Float, val priority: Int)

private const val PRIORITY_SLIDE_CENTER = 0
private const val PRIORITY_SLIDE = 1
private const val PRIORITY_ELEMENT = 2
private const val PRIORITY_SIZE = 3
private const val PRIORITY_SPACING = 4

private fun priorityOf(kind: AlignmentGuideKind) = when (kind) {
    AlignmentGuideKind.SlideCenter -> PRIORITY_SLIDE_CENTER
    AlignmentGuideKind.SlideEdge, AlignmentGuideKind.SafeMargin -> PRIORITY_SLIDE
    AlignmentGuideKind.Element, AlignmentGuideKind.Baseline -> PRIORITY_ELEMENT
}

private fun lines(space: SmartGuideSpace, axis: GuideAxis): List<Line> {
    if (space.along(axis).sizesOnly) return emptyList()
    val extent = space.extent(axis)
    val all = Anchor.entries
    val targets = space.along(axis).places
    val out = ArrayList<Line>(6 + targets.size * 3)
    out += Line(extent / 2f, AlignmentGuideKind.SlideCenter, all, null)
    out += Line(0f, AlignmentGuideKind.SlideEdge, listOf(Anchor.Start), null)
    out += Line(extent, AlignmentGuideKind.SlideEdge, listOf(Anchor.End), null)
    if (space.safeMargin > 0f) {
        out += Line(space.safeMargin, AlignmentGuideKind.SafeMargin, listOf(Anchor.Start), null)
        out += Line(extent - space.safeMargin, AlignmentGuideKind.SafeMargin, listOf(Anchor.End), null)
    }
    for (t in targets) {
        out += Line(t.lo(axis), AlignmentGuideKind.Element, all, t)
        out += Line(t.mid(axis), AlignmentGuideKind.Element, all, t)
        out += Line(t.hi(axis), AlignmentGuideKind.Element, all, t)
    }
    return out
}

/** Nearest target before (to the left / above) and after [rect] that shares part of its row or column. */
private fun neighbours(targets: List<Rect>, rect: Rect, axis: GuideAxis, tolerance: Float): Pair<Rect?, Rect?> {
    var before: Rect? = null
    var after: Rect? = null
    for (t in targets) {
        if (crossOverlap(t, rect, axis) <= 0f) continue
        if (t.mid(axis) < rect.mid(axis) && t.hi(axis) <= rect.lo(axis) + tolerance) {
            if (before == null || t.hi(axis) > before.hi(axis)) before = t
        } else if (t.mid(axis) > rect.mid(axis) && t.lo(axis) >= rect.hi(axis) - tolerance) {
            if (after == null || t.lo(axis) < after.lo(axis)) after = t
        }
    }
    return before to after
}

/** Gaps between each target and its nearest following neighbour on the same row or column. */
private fun referenceGaps(targets: List<Rect>, axis: GuideAxis): List<ReferenceGap> {
    val out = ArrayList<ReferenceGap>()
    for (a in targets) {
        var next: Rect? = null
        for (b in targets) {
            if (b === a || b.lo(axis) < a.hi(axis) || crossOverlap(a, b, axis) <= 0f) continue
            if (next == null || b.lo(axis) < next.lo(axis)) next = b
        }
        if (next != null) {
            val gap = next.lo(axis) - a.hi(axis)
            if (gap > MATCH_EPSILON) out += ReferenceGap(gap, gapSegment(axis, a, next))
        }
    }
    return out
}

private fun distinctGaps(refs: List<ReferenceGap>): List<Float> {
    val out = ArrayList<Float>()
    for (r in refs) if (out.none { abs(it - r.gap) <= MATCH_EPSILON }) out += r.gap
    return out
}

private fun moveSnaps(space: SmartGuideSpace, rect: Rect, axis: GuideAxis, threshold: Float): List<Snap> {
    val out = ArrayList<Snap>()
    for (line in lines(space, axis)) {
        for (anchor in line.anchors) out += Snap(line.position - rect.anchor(axis, anchor), priorityOf(line.kind))
    }
    val gaps = distinctGaps(space.referenceGaps(axis))
    val (before, after) = neighbours(space.along(axis).places, rect, axis, threshold)
    if (before != null) for (g in gaps) out += Snap(before.hi(axis) + g - rect.lo(axis), PRIORITY_SPACING)
    if (after != null) for (g in gaps) out += Snap(after.lo(axis) - g - rect.hi(axis), PRIORITY_SPACING)
    if (before != null && after != null) {
        val slack = after.lo(axis) - before.hi(axis) - rect.size(axis)
        if (slack > 0f) out += Snap(before.hi(axis) + slack / 2f - rect.lo(axis), PRIORITY_SPACING)
    }
    return out
}

private fun resizeSnaps(space: SmartGuideSpace, rect: Rect, axis: GuideAxis, edges: ResizeEdges, threshold: Float): List<Snap> {
    val start = edges.movesStart(axis)
    val end = edges.movesEnd(axis)
    if (start == end) return emptyList()
    val anchor = if (end) Anchor.End else Anchor.Start
    val edge = rect.anchor(axis, anchor)
    val out = ArrayList<Snap>()
    for (line in lines(space, axis)) {
        if (anchor in line.anchors) out += Snap(line.position - edge, priorityOf(line.kind))
    }
    for (t in space.along(axis).sizes) {
        val target = if (end) rect.lo(axis) + t.size(axis) else rect.hi(axis) - t.size(axis)
        if (t.size(axis) > 0f) out += Snap(target - edge, PRIORITY_SIZE)
    }
    val gaps = distinctGaps(space.referenceGaps(axis))
    val (before, after) = neighbours(space.along(axis).places, rect, axis, threshold)
    if (end && after != null) for (g in gaps) out += Snap(after.lo(axis) - g - edge, PRIORITY_SPACING)
    if (start && before != null) for (g in gaps) out += Snap(before.hi(axis) + g - edge, PRIORITY_SPACING)
    return out
}

/** First-to-first and last-to-last baseline snaps for a moving text element. Baselines outrank plain edges on a tie. */
private fun baselineSnaps(space: SmartGuideSpace, rect: Rect, offsets: BaselineOffsets?): List<Snap> {
    if (offsets == null || space.baselines.isEmpty()) return emptyList()
    val first = rect.top + offsets.first
    val last = rect.top + offsets.last
    return space.baselines.flatMap { t ->
        listOf(Snap(t.first - first, PRIORITY_SLIDE), Snap(t.last - last, PRIORITY_SLIDE))
    }
}

private fun baselineGuides(space: SmartGuideSpace, rect: Rect, offsets: BaselineOffsets?): List<AlignmentGuide> {
    if (offsets == null) return emptyList()
    val byPosition = LinkedHashMap<Int, AlignmentGuide>()
    for (t in space.baselines) {
        for ((mine, theirs) in listOf(rect.top + offsets.first to t.first, rect.top + offsets.last to t.last)) {
            if (abs(mine - theirs) > MATCH_EPSILON) continue
            val key = (theirs * 2f).toInt()
            val start = min(rect.left, t.bounds.left)
            val end = max(rect.right, t.bounds.right)
            val existing = byPosition[key]
            byPosition[key] = existing?.copy(spanStart = min(existing.spanStart, start), spanEnd = max(existing.spanEnd, end))
                ?: AlignmentGuide(GuideAxis.Y, theirs, start, end, AlignmentGuideKind.Baseline)
        }
    }
    return byPosition.values.toList()
}

/** The smallest correction within [threshold]; on a near tie the higher-priority (lower number) snap wins. */
private fun bestCorrection(snaps: List<Snap>, threshold: Float): Float {
    var best: Snap? = null
    for (s in snaps) {
        val dist = abs(s.correction)
        if (dist > threshold) continue
        val cur = best
        val curDist = cur?.let { abs(it.correction) }
        if (cur == null || dist < curDist!! - 0.01f || (abs(dist - curDist) <= 0.01f && s.priority < cur.priority)) best = s
    }
    return best?.correction ?: 0f
}

// ---- Guide collection ---------------------------------------------------------------------------------------------

private fun alignmentGuides(space: SmartGuideSpace, rect: Rect, axis: GuideAxis, anchors: List<Anchor>): List<AlignmentGuide> {
    val crossExtent = space.extent(if (axis == GuideAxis.X) GuideAxis.Y else GuideAxis.X)
    val byPosition = LinkedHashMap<Int, AlignmentGuide>()
    for (line in lines(space, axis)) {
        val aligned = anchors.any { it in line.anchors && abs(line.position - rect.anchor(axis, it)) <= MATCH_EPSILON }
        if (!aligned) continue
        val guide = if (line.source == null) {
            AlignmentGuide(axis, line.position, 0f, crossExtent, line.kind)
        } else {
            AlignmentGuide(
                axis = axis,
                position = line.position,
                spanStart = min(rect.crossLo(axis), line.source.crossLo(axis)),
                spanEnd = max(rect.crossHi(axis), line.source.crossHi(axis)),
                kind = line.kind,
            )
        }
        val key = (line.position * 2f).toInt()
        val existing = byPosition[key]
        byPosition[key] = when {
            existing == null -> guide
            priorityOf(guide.kind) < priorityOf(existing.kind) -> guide
            existing.kind == AlignmentGuideKind.Element && guide.kind == AlignmentGuideKind.Element -> existing.copy(
                spanStart = min(existing.spanStart, guide.spanStart),
                spanEnd = max(existing.spanEnd, guide.spanEnd),
            )
            else -> existing
        }
    }
    return byPosition.values.toList()
}

private fun spacingGuides(space: SmartGuideSpace, rect: Rect, axis: GuideAxis, before: Boolean, after: Boolean): List<SpacingGuide> {
    val (prev, next) = neighbours(space.along(axis).places, rect, axis, MATCH_EPSILON)
    val own = ArrayList<SpacingGap>(2)
    if (before && prev != null) own += gapSegment(axis, prev, rect)
    if (after && next != null) own += gapSegment(axis, rect, next)
    val refs = space.referenceGaps(axis)
    val out = ArrayList<SpacingGuide>()
    val used = BooleanArray(own.size)
    for ((i, gap) in own.withIndex()) {
        if (used[i] || gap.length <= MATCH_EPSILON) continue
        val sameOwn = own.indices.filter { j -> j != i && !used[j] && abs(own[j].length - gap.length) <= MATCH_EPSILON }
        val matches = refs.filter { abs(it.gap - gap.length) <= MATCH_EPSILON }.map { it.segment }
        if (matches.isEmpty() && sameOwn.isEmpty()) continue
        used[i] = true
        sameOwn.forEach { used[it] = true }
        val segments = (listOf(gap) + sameOwn.map { own[it] } + matches).distinct().take(MAX_GUIDE_ITEMS)
        out += SpacingGuide(axis, gap.length, segments)
    }
    return out
}

private fun sizeMatchGuide(space: SmartGuideSpace, rect: Rect, axis: GuideAxis): SizeMatchGuide? {
    val size = rect.size(axis)
    val matches = space.along(axis).sizes.filter { it.size(axis) > 0f && abs(it.size(axis) - size) <= MATCH_EPSILON }
    if (matches.isEmpty()) return null
    return SizeMatchGuide(axis, size, (listOf(rect) + matches).take(MAX_GUIDE_ITEMS))
}

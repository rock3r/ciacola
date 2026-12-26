package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.DocumentTransformResult
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.hasSameEndsAs
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The way from the centre of a connector's first element to the centre of its second one, at rest
 * [before] and [after] a movement, in the space the connector draws in. Its Auto sides come from these
 * and not from where the elements are on their way, so the line does not jump from side to side.
 */
@Immutable
data class ConnectorRestDirections(val before: Offset, val after: Offset) {
    /**
     * How far from [before] to [after] the elements are when they lie [current] from each other. It
     * depends on the place and not on the time, and stays from 0 to 1 when they go past either end.
     */
    fun shareAt(current: Offset): Float {
        val way = after - before
        val length = way.getDistanceSquared()
        if (length == 0f) return 0f
        val gone = current - before
        return ((gone.x * way.x + gone.y * way.y) / length).coerceIn(0f, 1f)
    }
}

/** Two values, at rest before and after a movement. */
private typealias BeforeAfter<T> = Pair<T, T>

/**
 * The rest directions of [connector] while [segment] plays a step of [slide]. Returns `null` when no step
 * plays, and when they are not known: the line then takes the sides that face where its elements are now.
 * That is so when the step changes the connector's own ends, and for an element that moves in a row or
 * column or by its alignment, or that has no height of its own and changes more than its place.
 */
internal fun stepRestDirections(
    slide: SlideSpec,
    connector: NodeSpec,
    segment: DocSegment,
    store: CrossSlideLookaheadGeometryStore?,
): ConnectorRestDirections? {
    if (segment !is DocSegment.Beat || segment.slideId != slide.id) return null
    val lastBeat = slide.beats.lastIndex.coerceAtLeast(0)
    val before = segment.fromBeat.coerceIn(0, lastBeat)
    val after = (before + 1).coerceAtMost(lastBeat)
    val ends = JsonMergePatch.resolveNodeAtBeat(connector, before).connector ?: return null
    val keepsEnds = connector.builds.withIndex().none { (index, build) ->
        build is Build.Change && build.beat == after &&
            JsonMergePatch.resolveNodeAfterBuild(connector, index).connector?.hasSameEndsAs(ends) != true
    }
    if (!keepsEnds) return null
    val from = stepCentresOf(ends.from, slide, before, after, store) ?: return null
    val to = stepCentresOf(ends.to, slide, before, after, store) ?: return null
    return restDirections(
        from = from,
        to = to,
        spaceBefore = CrossSlideGeometry.computeDocumentLinearTransform(slide, connector.id, before) ?: return null,
        spaceAfter = CrossSlideGeometry.computeDocumentLinearTransform(slide, connector.id, after) ?: return null,
    )
}

private fun stepCentresOf(
    id: String,
    slide: SlideSpec,
    before: Int,
    after: Int,
    store: CrossSlideLookaheadGeometryStore?,
): BeforeAfter<Vec2>? {
    val chain = CrossSlideGeometry.findNodeChain(slide.nodes, id) ?: return null
    val measured = store?.get(slide.id, id)
    // Nothing around the element plays, so it rests where it is.
    if (measured != null && !chain.first().playsAt(after)) return measured.centre().let { it to it }

    val start = CrossSlideGeometry.computeDocumentTransform(slide, id, before) as? DocumentTransformResult.Determined ?: return null
    val end = CrossSlideGeometry.computeDocumentTransform(slide, id, after) as? DocumentTransformResult.Determined ?: return null
    val hasOwnSizes = listOf(start.width, start.height, end.width, end.height).none { it == null }
    // The size on stage is the size at rest only while nothing but the place changes.
    if (!hasOwnSizes) {
        val element = chain.last()
        val onlyMoves = start.availableWidth == end.availableWidth &&
            element.children.none { it.playsAt(after) } &&
            JsonMergePatch.resolveNodeAtBeat(element, before).withoutPlace() == JsonMergePatch.resolveNodeAtBeat(element, after).withoutPlace()
        if (measured == null || !onlyMoves) return null
    }
    fun DocumentTransformResult.Determined.centre() =
        affine.mapPoint((width ?: measured!!.widthPx.toDouble()) / 2, (height ?: measured!!.heightPx.toDouble()) / 2)
    return start.centre() to end.centre()
}

private fun NodeSpec.playsAt(beat: Int): Boolean = builds.any { it.beat == beat } || children.any { it.playsAt(beat) }

private fun NodeSpec.withoutPlace(): NodeSpec = copy(frame = frame?.copy(x = null, y = null), offset = null, opacity = 1.0)

private fun MeasuredEndpointGeometry.centre(): Vec2 = stageAffine.mapPoint(widthPx / 2.0, heightPx / 2.0)

/**
 * Finds the rest directions of the connectors of both slides of a Magic Move. [toIdByFromId] holds every
 * element that travels, also inside a container, by its id on the slide the move leaves.
 */
internal class MagicMoveRestDirections(
    private val fromSlide: SlideSpec,
    private val toSlide: SlideSpec,
    private val toIdByFromId: Map<String, String>,
    private val store: CrossSlideLookaheadGeometryStore,
) {
    private val fromIdByToId = toIdByFromId.entries.associate { (from, to) -> to to from }

    /** The rest directions of [connector], a node of the slide the move leaves or ([isFromSide] false) enters. */
    fun of(connector: NodeSpec, isFromSide: Boolean): ConnectorRestDirections? {
        val ends = connector.connector ?: return null
        val from = centresOf(ends.from, isFromSide) ?: return null
        val to = centresOf(ends.to, isFromSide) ?: return null
        val (spaceBefore, spaceAfter) = spacesOf(connector.id, isFromSide) ?: return null
        return restDirections(from, to, spaceBefore, spaceAfter)
    }

    private fun centresOf(id: String, isFromSide: Boolean): BeforeAfter<Vec2>? {
        val here = store.get(slideOf(isFromSide).id, id)?.centre() ?: return null
        val otherSlide = slideOf(!isFromSide)
        val otherId = pairOf(id, isFromSide)
        val there = when {
            otherId != null -> store.get(otherSlide.id, otherId)?.centre() ?: return null
            // Two elements with this id fade into each other, and the line can be on either of them.
            CrossSlideGeometry.findNodeChain(otherSlide.nodes, id) != null -> return null
            else -> here
        }
        return ordered(here, there, isFromSide)
    }

    /** The space of a connector turns with the container that carries it to the other slide. */
    private fun spacesOf(id: String, isFromSide: Boolean): BeforeAfter<Affine2D>? {
        val here = linearOf(id, isFromSide) ?: return null
        val carrier = CrossSlideGeometry.findNodeChain(slideOf(isFromSide).nodes, id)?.lastOrNull { pairOf(it.id, isFromSide) != null }
            ?: return here to here
        val carrierHere = linearOf(carrier.id, isFromSide)?.inverseLinear() ?: return null
        val carrierThere = linearOf(pairOf(carrier.id, isFromSide)!!, !isFromSide) ?: return null
        return ordered(here, carrierThere * carrierHere * here, isFromSide)
    }

    private fun linearOf(id: String, onFromSlide: Boolean): Affine2D? {
        val slide = slideOf(onFromSlide)
        return CrossSlideGeometry.computeDocumentLinearTransform(slide, id, if (onFromSlide) slide.beats.lastIndex.coerceAtLeast(0) else 0)
    }

    private fun slideOf(isFromSide: Boolean): SlideSpec = if (isFromSide) fromSlide else toSlide

    private fun pairOf(id: String, isFromSide: Boolean): String? = if (isFromSide) toIdByFromId[id] else fromIdByToId[id]

    private fun <T> ordered(here: T, there: T, isFromSide: Boolean): BeforeAfter<T> = if (isFromSide) here to there else there to here
}

private fun restDirections(
    from: BeforeAfter<Vec2>,
    to: BeforeAfter<Vec2>,
    spaceBefore: Affine2D,
    spaceAfter: Affine2D,
): ConnectorRestDirections? {
    val before = direction(from.first, to.first, spaceBefore) ?: return null
    val after = direction(from.second, to.second, spaceAfter) ?: return null
    return ConnectorRestDirections(before, after)
}

private fun direction(from: Vec2, to: Vec2, space: Affine2D): Offset? {
    val local = space.inverseLinear()?.mapPoint(to.x - from.x, to.y - from.y) ?: return null
    return Offset(local.x.withoutNoise(), local.y.withoutNoise())
}

/** Drops the rounding error of the transforms, which would pick a side for elements that are exactly diagonal. */
private fun Double.withoutNoise(): Float = (this * 100).roundToInt() / 100f

private fun Affine2D.inverseLinear(): Affine2D? {
    val determinant = a * d - b * c
    if (abs(determinant) < 1e-9) return null
    return Affine2D(a = d / determinant, b = -b / determinant, c = -c / determinant, d = a / determinant)
}

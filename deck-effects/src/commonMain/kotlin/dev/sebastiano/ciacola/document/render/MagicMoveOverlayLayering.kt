package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.MatchedPair
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.effectiveStroke
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.layoutFrameHeight
import kotlin.math.abs

/** The role of one entry in the Magic Move Root Transition Overlay. */
internal enum class OverlayLayerRole { Matched, Exiting, Entering }

/**
 * True when everything [node] paints provably stays inside its frame. This is an allowlist of
 * renderers that were read and checked; every other kind (shapes with centred strokes and arrow
 * heads, text with glyph overhang, images, specimens, connectors and the rest) is unknown.
 *
 * - A code panel: `WarpCodeAdapter` reports exactly the frame size and clips its whole box, surface
 *   chrome included, with `clipToBounds`.
 * - A stack, row or column with `clip`: `clipToBounds` comes before the surface chrome, so it clips
 *   the chrome and the children.
 * - Any other stack, row or column only when its children are clipped (it has none, or a rounded
 *   surface clips them to its shape) and its chrome stays inside: the fill and a solid border
 *   (drawn inside the edge) do, but a dashed stroke is centred on the edge and drawn outside the
 *   shape clip, and an image fill can follow its own fit.
 */
internal fun overlayPaintStaysInFrame(node: NodeSpec): Boolean {
    val container = when (node.kind) {
        NodeKind.Code -> return true
        NodeKind.Stack -> node.stack
        NodeKind.Row -> node.row
        NodeKind.Column -> node.column
        else -> null
    } ?: return false
    if (container.clip) return true
    val surface = container.surface
    val stroke = surface?.stroke
    val chromeInside = surface?.fill !is Fill.Image && (stroke == null || stroke.width <= 0.0 || stroke.dash.isNullOrEmpty())
    val childrenClipped = node.children.isEmpty() || (surface?.cornerRadius ?: 0.0) > 0.0
    return chromeInside && childrenClipped
}

/**
 * Stage bounds of a root node from its authored frame, or `null` when the frame is incomplete,
 * the node is rotated or scaled, or its paint can escape the frame (the bounds are then unknown).
 */
internal fun overlayRootStageBounds(node: NodeSpec): Rect? {
    if (!overlayPaintStaysInFrame(node)) return null
    val f = node.frame ?: return null
    val x = f.x ?: return null
    val y = f.y ?: return null
    val w = f.w ?: return null
    val h = f.h ?: return null
    if (node.rotation != 0.0 || node.scale != null) return null
    val ox = node.offset?.x ?: 0.0
    val oy = node.offset?.y ?: 0.0
    return Rect((x + ox).toFloat(), (y + oy).toFloat(), (x + ox + w).toFloat(), (y + oy + h).toFloat())
}

/**
 * Stage bounds of a node placed by the stage-space [affine] (ancestor-composed, from
 * [dev.sebastiano.ciacola.document.CrossSlideGeometry.computeDocumentTransform]), as the box
 * around its four mapped corners. Returns `null` when the geometry is not document-determined, the
 * node has no explicit size, or its paint can escape the frame: the bounds are then unknown.
 */
internal fun overlayAffineStageBounds(node: NodeSpec, affine: Affine2D, isDocumentDetermined: Boolean): Rect? {
    if (!isDocumentDetermined || !overlayPaintStaysInFrame(node)) return null
    return nominalStageBounds(node, affine)
}

/**
 * Stage bounds of an exiting or entering root node that leaves or arrives with the unmatched
 * effect [effectId]: unknown (`null`) when that effect plays, because it can scale or carry the
 * node outside its frame, and [overlayRootStageBounds] otherwise.
 */
internal fun overlayUnmatchedStageBounds(node: NodeSpec, effectId: String?): Rect? =
    if (MagicMoveUnmatchedEffects.isPlayable(effectId)) null else overlayRootStageBounds(node)

/** The smallest box holding both [a] and [b]. */
internal fun overlayBoundsUnion(a: Rect, b: Rect): Rect =
    Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom))

/** Strict overlap of two bounds; unknown bounds (`null`) count as overlapping. */
internal fun overlayBoundsOverlap(a: Rect?, b: Rect?): Boolean {
    if (a == null || b == null) return true
    return a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
}

/**
 * Lowers each outgoing-only (exiting) entry below the lowest incoming-only (entering) entry that
 * overlaps it, so a fading outgoing node never draws on top of an incoming node it covers.
 *
 * The rule never moves an exiting entry below a matched entry that overlaps it at its source
 * position, because that would change the first frame of the transition. Matched and entering
 * entries keep the destination slide's order, so a moving node the destination draws last stays on
 * top.
 */
internal fun <E> lowerExitsBelowOverlappingEntrances(
    entries: List<E>,
    roleOf: (E) -> OverlayLayerRole,
    boundsOf: (E) -> Rect?,
): List<E> {
    val out = entries.toMutableList()
    for (exit in entries) {
        if (roleOf(exit) != OverlayLayerRole.Exiting) continue
        val idx = out.indexOf(exit)
        val exitBounds = boundsOf(exit)
        var target = -1
        for (i in 0 until idx) {
            val other = out[i]
            if (roleOf(other) == OverlayLayerRole.Entering && overlayBoundsOverlap(exitBounds, boundsOf(other))) {
                target = i
                break
            }
        }
        if (target < 0) continue
        for (i in target until idx) {
            val other = out[i]
            // Matched nodes and other exiting nodes it overlaps keep their source stacking.
            val isBarrier = roleOf(other) == OverlayLayerRole.Matched || roleOf(other) == OverlayLayerRole.Exiting
            if (isBarrier && overlayBoundsOverlap(exitBounds, boundsOf(other))) {
                target = i + 1
            }
        }
        if (target >= idx) continue
        out.removeAt(idx)
        out.add(target, exit)
    }
    return out
}

/**
 * Lowers each outgoing-only (exiting) container below the matched entries that were inside it
 * ([holds]), so a fading container never covers its own child, which leaves it and travels on its own.
 * The order between them comes from the destination, which can draw that child below other objects.
 *
 * The container stays where it is when it would have to pass a matched or exiting entry that it
 * covered on the source slide ([covers]): that would change the first frame of the transition. For the
 * same reason it stays above a child that its other content covered there ([drawsOver]).
 */
internal fun <E> lowerExitsBelowOwnMatches(
    entries: List<E>,
    roleOf: (E) -> OverlayLayerRole,
    holds: (exit: E, match: E) -> Boolean,
    drawsOver: (exit: E, match: E) -> Boolean,
    covers: (exit: E, other: E) -> Boolean,
): List<E> {
    val out = entries.toMutableList()
    for (exit in entries) {
        if (roleOf(exit) != OverlayLayerRole.Exiting) continue
        val idx = out.indexOf(exit)
        val own = (0 until idx).filter { roleOf(out[it]) == OverlayLayerRole.Matched && holds(exit, out[it]) }
        val target = own.takeLastWhile { !drawsOver(exit, out[it]) }.firstOrNull() ?: continue
        val passed = out.subList(target, idx).filter { roleOf(it) != OverlayLayerRole.Entering && !holds(exit, it) }
        if (passed.any { covers(exit, it) }) continue
        out.removeAt(idx)
        out.add(target, exit)
    }
    return out
}

/** The box around the frame of [node] under [affine], grown by [reach] on each side; `null` without a size. */
private fun nominalStageBounds(node: NodeSpec, affine: Affine2D, reach: Double = 0.0): Rect? {
    val right = (node.frame?.w ?: return null) + reach
    val bottom = (node.frame?.h ?: return null) + reach
    val corners = listOf(
        affine.mapPoint(-reach, -reach), affine.mapPoint(right, -reach), affine.mapPoint(-reach, bottom), affine.mapPoint(right, bottom),
    )
    return Rect(
        corners.minOf { it.x }.toFloat(),
        corners.minOf { it.y }.toFloat(),
        corners.maxOf { it.x }.toFloat(),
        corners.maxOf { it.y }.toFloat(),
    )
}

/**
 * A box that holds what [node] paints under [affine], also outside its frame, or `null` when that is
 * unknown. Text taller than its frame, or too long for the container it is in, is not counted.
 */
internal fun paintStageBounds(node: NodeSpec, affine: Affine2D): Rect? {
    if (node.layoutFrameHeight == null) return null
    return paintReach(node)?.let { nominalStageBounds(node, affine, it) }
}

/**
 * What the group [root] still draws over the travelling node [nodeId] that was inside it: the content
 * that comes after that node, without the nodes that travel too ([travels]) and the ones that
 * [isPresent] leaves out. A container without a surface stands for its children. The children of a row
 * or column lie next to each other, so they count only when one of the two is moved, turned or scaled.
 */
internal fun contentDrawnAfter(
    root: NodeSpec,
    nodeId: String,
    travels: (NodeSpec) -> Boolean,
    isPresent: (NodeSpec) -> Boolean,
): List<NodeSpec> {
    fun holdsNode(node: NodeSpec): Boolean = node.id == nodeId || node.children.any(::holdsNode)
    fun isDisplaced(node: NodeSpec) = node.offset != null || node.rotation != 0.0 || node.scale != null
    fun drawn(node: NodeSpec): List<NodeSpec> = when {
        travels(node) || !isPresent(node) -> emptyList()
        node.children.isEmpty() || node.repeat != null || (node.stack ?: node.row ?: node.column)?.surface != null -> listOf(node)
        else -> node.children.flatMap(::drawn)
    }
    val index = root.children.indexOfFirst(::holdsNode)
    if (index < 0) return emptyList()
    val branch = root.children[index]
    val later = root.children.drop(index + 1).filter { root.stack != null || isDisplaced(branch) || isDisplaced(it) }
    return contentDrawnAfter(branch, nodeId, travels, isPresent) + later.flatMap(::drawn)
}

/**
 * As [paintStageBounds], for two nodes in the same group. A text counts as the area that its lines can
 * take: without a stored size that area has no end on the right or at the bottom.
 */
internal fun contentStageBounds(node: NodeSpec, affine: Affine2D): Rect? {
    val text = node.text ?: return paintStageBounds(node, affine)
    if (node.repeat != null) return null
    val frame = (node.frame ?: return null).let { it.copy(w = it.w ?: UNKNOWN_TEXT_SIZE, h = node.layoutFrameHeight ?: UNKNOWN_TEXT_SIZE) }
    return nominalStageBounds(node.copy(frame = frame), affine, text.surface?.stroke?.width ?: 0.0)
}

/**
 * How far [node] can paint outside its own box, in slide units, or `null` when that is unknown. A
 * container is unknown when one of its children is.
 */
private fun paintReach(node: NodeSpec): Double? {
    if (node.repeat != null) return null
    if (overlayPaintStaysInFrame(node)) return 0.0
    val shape = node.shape
    val text = node.text
    val container = node.stack ?: node.row ?: node.column
    return when {
        // The renderer clips an image to its box.
        node.image != null -> 0.0
        // The stroke is centred on the edge. Its whole width leaves room for joins and caps.
        shape != null -> (shape.effectiveStroke?.width ?: 0.0).takeIf { shape.geometry !is ShapeGeometry.Path && shape.heads == null }
        // Letters can hang over their line. Without a size of its own, the text is not larger than its area.
        text != null -> (text.size ?: node.layoutFrameHeight)?.let { it + (text.surface?.stroke?.width ?: 0.0) }
        container != null -> {
            if (container.surface?.fill is Fill.Image) return null
            val pad = combinePadding(container.padding, container.surface?.padding)
            var reach = container.surface?.stroke?.width ?: 0.0
            for (child in node.children) reach = maxOf(reach, childReach(child, node, pad) ?: return null)
            reach
        }
        else -> null
    }
}

/**
 * How far a [child] paints outside the box of its [container], which has [pad] inside its edges;
 * `null` when that is unknown, or when the child turns or scales.
 */
private fun childReach(child: NodeSpec, container: NodeSpec, pad: PaddingSpec): Double? {
    if (child.rotation != 0.0 || child.scale != null) return null
    val reach = paintReach(child) ?: return null
    val place = child.frame.explicitPosition.takeIf { container.stack != null }
    val horizontal = reachAlong(
        reach, place?.x, child.offset?.x ?: 0.0, child.frame?.w, container.frame?.w, pad.left, pad.right,
        inLine = container.row?.let { row -> lineLength(row, container.frame?.w?.minus(pad.left + pad.right)) { it.frame?.w } },
    ) ?: return null
    val vertical = reachAlong(
        reach, place?.y, child.offset?.y ?: 0.0, child.layoutFrameHeight, container.layoutFrameHeight, pad.top, pad.bottom,
        inLine = container.column?.let { column -> lineLength(column, container.layoutFrameHeight?.minus(pad.top + pad.bottom)) { it.layoutFrameHeight } },
    ) ?: return null
    return maxOf(0.0, horizontal, vertical)
}

/**
 * The most that the children of a row or column can take along it, or `null` when no child has a stored
 * size: then they all fit in the [room] of the container. A child without a stored size can take all the
 * room that is left, and a child with one gets its size also when there is no room for it any more.
 */
private fun lineLength(container: ContainerPayload, room: Double?, sizeOf: (NodeSpec) -> Double?): Double? {
    if (container.children.all { sizeOf(it) == null }) return null
    // Children with a weight share what the other ones leave.
    val (weighted, first) = container.children.partition { (it.weight ?: 0.0) > 0.0 }
    var length = 0.0
    for ((index, child) in (first + weighted).withIndex()) {
        if (index > 0) length += container.gap ?: 0.0
        val size = sizeOf(child)
        if (size == null || index >= first.size) length = maxOf(length, room ?: 0.0)
        length += size ?: 0.0
    }
    return length
}

/**
 * [childReach] along one axis, for a child that paints [reach] outside its own box. A child with a
 * stored [size] always gets that size, so it can be larger than the [outer] size of its container.
 * One without it is not larger than the room it gets. [inLine] is the [lineLength] of all children when
 * the container puts them one after another along this axis.
 */
private fun reachAlong(
    reach: Double,
    place: Double?,
    offset: Double,
    size: Double?,
    outer: Double?,
    padBefore: Double,
    padAfter: Double,
    inLine: Double?,
): Double? {
    if (place != null) {
        if (outer == null) return null
        val start = padBefore + place + offset
        val end = if (size != null) start + size else maxOf(start, outer - padAfter + offset)
        return maxOf(reach - start, end + reach - outer)
    }
    val needed = inLine ?: size ?: return reach + abs(offset)
    if (outer == null) return null
    // The alignment decides on which side the rest sticks out, so it counts on both.
    return reach + abs(offset) + maxOf(0.0, needed - (outer - padBefore - padAfter))
}

/**
 * How the two copies of an unmatched node that exists on both slides (same id, for example a
 * code panel) blend during a Magic Move.
 */
internal enum class CollidingCrossfade {
    /** Each copy follows its own exit and enter track (a fade, or a cut without `fadeUnmatched`). */
    Dissolve,

    /** Both copies look the same: only the incoming copy draws, at full opacity. */
    Unchanged,
}

/**
 * Picks the [CollidingCrossfade] for an outgoing/incoming pair of the same unmatched node.
 * [fadeUnmatched] is the transition's `fadeUnmatched`; without it the copies cut on their own
 * tracks, so the pair always keeps that timing ([CollidingCrossfade.Dissolve]).
 * [sameColorContext] tells whether both slides resolve colours the same way (same palette and
 * effective background); identical specs only look the same when it is true.
 * [sameStacking] tells whether the incoming copy sits on the same side of every overlapping
 * overlay entry as the outgoing copy (see [overlappingEntryBetween]); hiding the outgoing copy
 * would otherwise flip the visible stacking at once.
 *
 * The copies must also feed the static overlay the same inputs. The resolved nodes ([exitNode],
 * [enterNode]) must be equal. A code panel also draws from a timeline that `WarpCodeAdapter`
 * builds out of the raw node's builds over its slide's beat count ([exitBeatCount],
 * [enterBeatCount]); [codePanelTimelinesMatch] decides, per fit mode, what must match there.
 * Other nodes keep the strict rule: equal raw nodes ([rawExit], [rawEnter]), builds included.
 * Theme, fonts and density are shared by both copies, and colours are covered by
 * [sameColorContext].
 */
internal fun collidingCrossfadeMode(
    exitNode: NodeSpec,
    enterNode: NodeSpec,
    rawExit: NodeSpec = exitNode,
    rawEnter: NodeSpec = enterNode,
    exitBeatCount: Int = 1,
    enterBeatCount: Int = 1,
    fadeUnmatched: Boolean = true,
    sameColorContext: Boolean = true,
    sameStacking: Boolean = true,
): CollidingCrossfade {
    if (!fadeUnmatched || !sameColorContext || !sameStacking) return CollidingCrossfade.Dissolve
    if (!overlayRendersFromSpecAlone(exitNode)) return CollidingCrossfade.Dissolve
    if (exitNode != enterNode) return CollidingCrossfade.Dissolve
    if (!codePanelTimelinesMatch(exitNode, rawExit, rawEnter, exitBeatCount, enterBeatCount)) {
        return CollidingCrossfade.Dissolve
    }
    return CollidingCrossfade.Unchanged
}

/**
 * True when the static overlay draws [node] from its resolved spec alone, so two equal specs draw
 * the same pixels on both slides. Code panels and the containers that hold only such nodes qualify.
 * Other kinds can depend on the side they are drawn for: specimen tracks follow the resting beat,
 * text follows the character delivery of each slide's transition, shapes, images, particles and
 * charts follow beats or per-slide playback. A descendant with builds is shown or hidden per beat,
 * so it does not qualify either.
 */
internal fun overlayRendersFromSpecAlone(node: NodeSpec, isRoot: Boolean = true): Boolean {
    if (!isRoot && node.builds.isNotEmpty()) return false
    return when (node.kind) {
        NodeKind.Code -> true
        NodeKind.Stack, NodeKind.Row, NodeKind.Column -> node.children.all { overlayRendersFromSpecAlone(it, isRoot = false) }
        else -> false
    }
}

/**
 * True when an entry strictly between [indexA] and [indexB] in [entries] overlaps the node
 * ([overlapsNode]): the two copies of the node would then sit on opposite sides of it.
 */
internal fun <E> overlappingEntryBetween(entries: List<E>, indexA: Int, indexB: Int, overlapsNode: (E) -> Boolean): Boolean {
    val lo = minOf(indexA, indexB)
    val hi = maxOf(indexA, indexB)
    for (i in lo + 1 until hi) {
        if (overlapsNode(entries[i])) return true
    }
    return false
}

/**
 * True when drawing only the incoming copy (at [enterIdx]) of a colliding node keeps every visible
 * stacking the outgoing copy (at [exitIdx]) had. Only entries on the source slide can flip: an
 * exiting or matched entry between the copies that overlaps the node ([overlapsNode]) sits on one
 * side of the outgoing copy and on the other side of the incoming one. An entering entry exists
 * only on the destination, where the incoming copy already has the destination order with it, so
 * it never blocks.
 */
internal fun <E> unchangedKeepsStacking(
    entries: List<E>,
    exitIdx: Int,
    enterIdx: Int,
    roleOf: (E) -> OverlayLayerRole,
    overlapsNode: (E) -> Boolean,
): Boolean = !overlappingEntryBetween(entries, exitIdx, enterIdx) { roleOf(it) != OverlayLayerRole.Entering && overlapsNode(it) }

/**
 * Track alphas `(outgoing, incoming)` for a colliding pair, from the plain fades
 * [exitFade] (`1 -> 0`) and [enterFade] (`0 -> 1`).
 */
internal fun collidingLayerAlphas(mode: CollidingCrossfade, exitFade: Float, enterFade: Float): Pair<Float, Float> =
    when (mode) {
        CollidingCrossfade.Dissolve -> exitFade to enterFade
        CollidingCrossfade.Unchanged -> 0f to 1f
    }

/** Coverage of two stacked layers drawn source-over, [below] first. */
internal fun sourceOverCoverage(below: Float, above: Float): Float = above + below * (1f - above)

/** Stage bounds of this matched node at its source endpoint; `null` when unknown. */
internal fun MatchedPair.fromStageBounds(): Rect? = overlayAffineStageBounds(fromNode, fromAffine, isDocumentDetermined)

/** Stage bounds of this matched node at its destination endpoint; `null` when unknown. */
internal fun MatchedPair.toStageBounds(): Rect? = overlayAffineStageBounds(toNode, toAffine, isDocumentDetermined)

/**
 * Conservative stage area a matched node sweeps while it moves: the box around both endpoints
 * when that box provably holds the whole path, `null` (unknown) otherwise.
 *
 * The overlay draws the node at `T(t) + R(t) * S(t) * (x, y)` for local points `0..w(t)`,
 * `0..h(t)`, and interpolates the translation `T`, rotation `R`, scale `S` and size `w`, `h` each
 * on its own (see `DocumentTravellingOverlayNode`). Pivot and origin only shift `T` at the
 * endpoints, and a sheared transform never travels. The box is safe when every corner moves on a
 * straight line: the rotation is constant, and on each axis the size or the scale is constant, so
 * the corner coordinate is linear in `t`. A product of a changing size and a changing scale, or a
 * changing rotation, can reach outside both endpoints.
 */
internal fun MatchedPair.sweptStageBounds(): Rect? {
    val from = fromStageBounds() ?: return null
    val to = toStageBounds() ?: return null
    val turn = ((toTransform.rotationDeg - fromTransform.rotationDeg) % 360.0 + 360.0) % 360.0
    if (turn > SWEEP_EPSILON && turn < 360.0 - SWEEP_EPSILON) return null
    fun same(a: Double?, b: Double?) = a != null && b != null && abs(a - b) <= SWEEP_EPSILON
    val xLinear = same(fromNode.frame?.w, toNode.frame?.w) || same(fromTransform.scaleX, toTransform.scaleX)
    val yLinear = same(fromNode.frame?.h, toNode.frame?.h) || same(fromTransform.scaleY, toTransform.scaleY)
    if (!xLinear || !yLinear) return null
    return overlayBoundsUnion(from, to)
}

private const val SWEEP_EPSILON = 1e-6

/** Larger than any stage, in slide units. */
private const val UNKNOWN_TEXT_SIZE = 100_000.0

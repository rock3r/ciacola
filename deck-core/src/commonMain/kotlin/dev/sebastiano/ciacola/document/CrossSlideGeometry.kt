package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Full 2-D affine transform matrix:
 * ```
 * | a  c  tx |
 * | b  d  ty |
 * | 0  0   1 |
 * ```
 * Maps local point `(x, y)` to `(a*x + c*y + tx, b*x + d*y + ty)`.
 */
@Immutable
data class Affine2D(
    val a: Double = 1.0,
    val b: Double = 0.0,
    val c: Double = 0.0,
    val d: Double = 1.0,
    val tx: Double = 0.0,
    val ty: Double = 0.0,
) {
    /** Matrix product `this * other` (applies `other` first, then `this`). */
    operator fun times(other: Affine2D): Affine2D = Affine2D(
        a = a * other.a + c * other.b,
        b = b * other.a + d * other.b,
        c = a * other.c + c * other.d,
        d = b * other.c + d * other.d,
        tx = a * other.tx + c * other.ty + tx,
        ty = b * other.tx + d * other.ty + ty,
    )

    fun mapPoint(x: Double, y: Double): Vec2 = Vec2(
        x = a * x + c * y + tx,
        y = b * x + d * y + ty,
    )

    /**
     * Decomposes this affine matrix into translation, rotation (degrees), and axis scale (`scaleX`,
     * `scaleY`) if and only if its linear part contains no shear beyond [shearTolerance].
     *
     * Returns `null` when the matrix is singular or sheared (for example, a rotated child of a
     * non-uniformly scaled parent).
     */
    fun decompose(shearTolerance: Double = DEFAULT_SHEAR_TOLERANCE): DecomposedTransform? {
        val sxMag = hypot(a, b)
        val syMag = hypot(c, d)
        if (sxMag < 1e-9 || syMag < 1e-9) return null

        // Check orthogonality of column vectors: cos(theta) = (col0 · col1) / (|col0| * |col1|).
        val dot = a * c + b * d
        val cosShear = abs(dot) / (sxMag * syMag)
        if (cosShear > shearTolerance) return null

        val det = a * d - b * c
        val scaleX = sxMag
        val scaleY = if (det < 0.0) -syMag else syMag
        val rotationRad = atan2(b, a)
        val rotationDeg = rotationRad * (180.0 / PI)

        return DecomposedTransform(
            tx = tx,
            ty = ty,
            rotationDeg = rotationDeg,
            scaleX = scaleX,
            scaleY = scaleY,
        )
    }

    companion object {
        const val DEFAULT_SHEAR_TOLERANCE: Double = 1e-3

        val Identity: Affine2D = Affine2D()

        fun translation(dx: Double, dy: Double): Affine2D = Affine2D(tx = dx, ty = dy)

        fun rotationDegrees(degrees: Double): Affine2D {
            if (degrees == 0.0) return Identity
            val rad = degrees * (PI / 180.0)
            val cosR = cos(rad)
            val sinR = sin(rad)
            return Affine2D(a = cosR, b = sinR, c = -sinR, d = cosR)
        }

        fun scale(sx: Double, sy: Double): Affine2D = Affine2D(a = sx, d = sy)

        fun fromDecomposed(t: DecomposedTransform): Affine2D =
            translation(t.tx, t.ty) * rotationDegrees(t.rotationDeg) * scale(t.scaleX, t.scaleY)
    }
}

/**
 * Shear-free decomposed 2-D transform (`translate(tx, ty) * rotate(rotationDeg) * scale(scaleX, scaleY)`).
 * Reproducing [toAffine] at `p = 0` and `p = 1` reproduces the endpoint affines exactly.
 */
@Immutable
data class DecomposedTransform(
    val tx: Double,
    val ty: Double,
    val rotationDeg: Double,
    val scaleX: Double,
    val scaleY: Double,
) {
    fun toAffine(): Affine2D = Affine2D.fromDecomposed(this)

    /**
     * The same transform, written so that a move between it and [other] turns the least. A mirror from left to
     * right is the same as a mirror from top to bottom with a half turn, and [Affine2D.decompose] gives the
     * second. If only this end is mirrored, the element would make that half turn on its way.
     */
    fun withLeastTurnTo(other: DecomposedTransform): DecomposedTransform {
        val onlyThisIsMirrored = scaleX * scaleY < 0.0 && other.scaleX * other.scaleY > 0.0
        if (!onlyThisIsMirrored || abs(shortestTurn(rotationDeg, other.rotationDeg)) <= 90.0) return this
        return copy(rotationDeg = rotationDeg + 180.0, scaleX = -scaleX, scaleY = -scaleY)
    }

    companion object {
        /** The degrees, from -180 to 180, that turn the angle [fromDeg] into the angle [toDeg]. */
        fun shortestTurn(fromDeg: Double, toDeg: Double): Double {
            val delta = (toDeg - fromDeg) % 360.0
            return if (delta > 180.0) delta - 360.0 else if (delta < -180.0) delta + 360.0 else delta
        }

        /** Linearly interpolates between [from] and [to] along shortest angular distance. */
        fun lerp(from: DecomposedTransform, to: DecomposedTransform, p: Double): DecomposedTransform {
            val deltaRot = shortestTurn(from.rotationDeg, to.rotationDeg)
            return DecomposedTransform(
                tx = from.tx + (to.tx - from.tx) * p,
                ty = from.ty + (to.ty - from.ty) * p,
                rotationDeg = from.rotationDeg + deltaRot * p,
                scaleX = from.scaleX + (to.scaleX - from.scaleX) * p,
                scaleY = from.scaleY + (to.scaleY - from.scaleY) * p,
            )
        }

        /**
         * [lerp] for a box that turns about [fromPivot] at the start and [toPivot] at the end, both in its own
         * coordinates. The pivot goes straight from one end to the other. A plain [lerp] moves the top-left
         * corner straight, which swings a turning box away from its line. Without a turn, this is [lerp].
         */
        fun lerpAboutPivot(from: DecomposedTransform, to: DecomposedTransform, p: Double, fromPivot: Vec2, toPivot: Vec2): DecomposedTransform {
            val straight = lerp(from, to, p)
            if (abs(shortestTurn(from.rotationDeg, to.rotationDeg)) < 1e-6) return straight
            val start = from.toAffine().mapPoint(fromPivot.x, fromPivot.y)
            val end = to.toAffine().mapPoint(toPivot.x, toPivot.y)
            val cornerToPivot = straight.copy(tx = 0.0, ty = 0.0).toAffine().mapPoint(
                fromPivot.x + (toPivot.x - fromPivot.x) * p,
                fromPivot.y + (toPivot.y - fromPivot.y) * p,
            )
            return straight.copy(
                tx = start.x + (end.x - start.x) * p - cornerToPivot.x,
                ty = start.y + (end.y - start.y) * p - cornerToPivot.y,
            )
        }
    }
}

/**
 * Pure document-determined endpoint geometry result.
 */
sealed interface DocumentTransformResult {
    @Immutable
    data class Determined(
        val affine: Affine2D,
        val decomposed: DecomposedTransform?,
        val width: Double?,
        val height: Double?,
        val availableWidth: Double,
    ) : DocumentTransformResult

    @Immutable
    data class NotDetermined(
        val reason: String,
        /** The transform with 0 for each size that only layout knows, when just a size is missing. */
        val withoutUnknownSize: Affine2D? = null,
    ) : DocumentTransformResult
}

/**
 * A cross-slide matched travelling node pair satisfying deterministic endpoint geometry and size rules.
 */
@Immutable
data class MatchedPair(
    /** The node's id on the destination slide; overlay, tracks and keys use it. */
    val nodeId: String,
    val kind: NodeKind,
    val fromNode: NodeSpec,
    val toNode: NodeSpec,
    val fromAffine: Affine2D,
    val toAffine: Affine2D,
    val fromTransform: DecomposedTransform,
    val toTransform: DecomposedTransform,
    val fromAvailableWidth: Double,
    val toAvailableWidth: Double,
    val specimenRef: String? = null,
    val isDocumentDetermined: Boolean = true,
    val rawFromNode: NodeSpec = fromNode,
    val rawToNode: NodeSpec = toNode,
    /** The paired node's id on the source slide: [nodeId] unless a `match` key paired different ids. */
    val fromNodeId: String = nodeId,
    /**
     * The children, at any depth, that move inside this container: the source id of each by its
     * destination id. All other children leave or arrive (see [TravellingChildPairing]).
     */
    val childFromIds: Map<String, String> = emptyMap(),
    /**
     * The opacity that the containers around the node give it on each slide. The travelling node is
     * drawn outside them, so it has to bring their opacity along, as [fromAffine] brings their place.
     */
    val fromContainerOpacity: Double = 1.0,
    val toContainerOpacity: Double = 1.0,
    /**
     * Whether [fromAffine] and [toAffine] both put the node where its slide shows it. It is false when only
     * layout knows a place, as in a row, in a column or by `align`: that affine then has no position.
     */
    val hasKnownPlaces: Boolean = true,
)

@Immutable
data class CrossSlideMatchResult(
    val pairs: List<MatchedPair>,
    val lintIssues: List<DocumentIssue>,
    /** One entry for each of [lintIssues], in the same order: the nodes it is about. */
    val lintNodes: List<CrossSlideIssueNodes> = emptyList(),
)

/** The two nodes that a cross-slide lint issue is about. At least one of them causes it. */
@Immutable
data class CrossSlideIssueNodes(
    val fromNodeId: String,
    val toNodeId: String,
    /** True when the node on the first slide causes the issue; the one on the second slide can cause it too. */
    val causedByFrom: Boolean,
)

/**
 * Single-owner selector for a travelling node across a cross-slide boundary.
 */
enum class CrossSlideOwner {
    SceneA,
    SceneB,
    Overlay,
}

/**
 * Canonical stacking order for two overlapping slide layers `(A, B)` during `Cross(A, B)`.
 */
enum class SlideLayerOrder {
    /** Earlier slide A is drawn above later slide B (`reveal`, `iris` with `direction = "out"`). */
    AOverB,

    /** Later slide B is drawn above earlier slide A (all other transition types). */
    BOverA,
}

/**
 * Pure, composition-free, layout-free cross-slide endpoint geometry, pairing, ownership, and
 * stacking calculations.
 */
object CrossSlideGeometry {

    /**
     * Computes [nodeId]'s transform to stage space purely from [slide] at [beat] (already resolved
     * or resolved via [JsonMergePatch.resolveNodeAtBeat]).
     *
     * Rules:
     * - The node must have explicit `frame.x` and `frame.y`.
     * - Every ancestor must be a `stack` with explicit `x`, `y`, `w`, `h`.
     * - A `stack` places a framed child with top-left `(x, y)` inside the stack's **content box**,
     *   which is the stack's box inset by `stack.padding` plus `stack.surface.padding`.
     *   Explicit `x`/`y` take precedence over `align`.
     * - The node must have explicit `w` and `h`, OR have `rotation == 0` and unit scale (`(1, 1)`).
     */
    fun computeDocumentTransform(
        slide: SlideSpec,
        nodeId: String,
        beat: Int = 0,
        stage: StageSize = StageSize(),
        shearTolerance: Double = Affine2D.DEFAULT_SHEAR_TOLERANCE,
    ): DocumentTransformResult {
        val chain = findNodeChain(slide.nodes, nodeId)
            ?: return DocumentTransformResult.NotDetermined("Node '$nodeId' not found on slide '${slide.id}'.")

        val resolvedChain = chain.map { JsonMergePatch.resolveNodeAtBeat(it, beat) }
        var matrix = Affine2D.Identity
        var availableWidth = stage.width.toDouble()

        // Validate and compose every strict ancestor (0 until lastIndex).
        for (idx in 0 until resolvedChain.lastIndex) {
            val anc = resolvedChain[idx]
            val ancKind = anc.kind
            if (ancKind != NodeKind.Stack) {
                return DocumentTransformResult.NotDetermined(
                    reason = "matches across slides but it, or an ancestor ('${anc.id}' of kind '${ancKind?.payloadKey}'), " +
                        "is laid out by a non-stack container.",
                )
            }
            val f = anc.frame
            if (f?.x == null || f.y == null || f.w == null || f.h == null) {
                return DocumentTransformResult.NotDetermined(
                    reason = "Ancestor stack '${anc.id}' must declare explicit frame x, y, w, and h.",
                )
            }
            matrix *= nodeLocalTransform(anc, f.x, f.y, f.w, f.h)

            // Stack content box is inset by container padding + surface.padding.
            val stackPayload = anc.stack!!
            val padding = drawnContainerPadding(stackPayload.padding, stackPayload.surface?.padding)
            if (padding.left != 0.0 || padding.top != 0.0) {
                matrix *= Affine2D.translation(padding.left, padding.top)
            }
            availableWidth = (f.w - padding.left - padding.right).coerceAtLeast(0.0)
        }

        // Validate and compose the target node itself.
        val node = resolvedChain.last()
        val nf = node.frame
        if (nf?.x == null || nf.y == null) {
            return DocumentTransformResult.NotDetermined(
                reason = "Node '${node.id}' must declare explicit frame x and y to travel across slides.",
            )
        }
        val sx = node.scale?.scaleX ?: 1.0
        val sy = node.scale?.scaleY ?: 1.0
        val hasRotationOrNonUnitScale = node.rotation != 0.0 || sx != 1.0 || sy != 1.0
        if (hasRotationOrNonUnitScale && (nf.w == null || nf.h == null)) {
            return DocumentTransformResult.NotDetermined(
                reason = "Node '${node.id}' has rotation (${node.rotation}) or non-unit scale ($sx, $sy) and requires explicit frame w and h.",
                withoutUnknownSize = matrix * nodeLocalTransform(node, nf.x, nf.y, nf.w ?: 0.0, nf.h ?: 0.0),
            )
        }

        val wForPivot = nf.w ?: 0.0
        val hForPivot = nf.h ?: 0.0
        matrix *= nodeLocalTransform(node, nf.x, nf.y, wForPivot, hForPivot)

        val nodeAvailableWidth = when {
            nf.w != null -> nf.w
            // A text box without a width is one line, so it never wraps at the parent width.
            node.isWidthlessTextBox -> Double.POSITIVE_INFINITY
            else -> (availableWidth - nf.x).coerceAtLeast(0.0)
        }
        return DocumentTransformResult.Determined(
            affine = matrix,
            decomposed = matrix.decompose(shearTolerance),
            width = nf.w,
            height = if (node.text?.isTextBox == true) null else nf.h,
            availableWidth = nodeAvailableWidth,
        )
    }

    /**
     * Whether [from] and [to] can travel as one Magic Move pair: they have the same payload kind,
     * and specimens also have the same specimen ref.
     */
    internal fun canPair(from: NodeSpec, to: NodeSpec): Boolean {
        val kind = from.kind ?: return false
        return kind == to.kind && (kind != NodeKind.Specimen || from.specimen?.ref == to.specimen?.ref)
    }

    /**
     * Purely determines all travelling [MatchedPair]s between [fromSlide] (at its last beat) and
     * [toSlide] (at beat 0, before any beat-0 `enter` builds).
     *
     * Enforces the outermost-owner rule: matched descendants of a matched container are NOT emitted
     * as separate travelling pairs. [MatchedPair.childFromIds] of the container lists them.
     */
    fun matchCrossSlidePairs(
        fromSlide: SlideSpec,
        toSlide: SlideSpec,
        stage: StageSize = StageSize(),
        shearTolerance: Double = Affine2D.DEFAULT_SHEAR_TOLERANCE,
    ): CrossSlideMatchResult {
        val fromBeat = endpointBeat(fromSlide, isStartEndpoint = false)
        val fromPresent = endpointEntries(fromSlide, isStartEndpoint = false)
        val toPresent = endpointEntries(toSlide, isStartEndpoint = true)

        val pairs = mutableListOf<MatchedPair>()
        val lintIssues = mutableListOf<DocumentIssue>()
        val lintNodes = mutableListOf<CrossSlideIssueNodes>()
        val matchedIds = hashSetOf<String>()
        // Source nodes by pairing key; the first in document order wins a duplicated key.
        val fromIdByKey = LinkedHashMap<String, String>()
        for ((fromId, entry) in fromPresent) fromIdByKey.putIfAbsent(pairingKey(entry.raw), fromId)
        val usedFromIds = hashSetOf<String>()

        // Traverse B's tree top-down (B's document order gives overlay z-order and enforces outermost-owner).
        fun walkTarget(nodes: List<NodeSpec>, ancestorMatched: Boolean, underUnmatchedLoupe: Boolean) {
            for (rawTo in nodes) {
                val id = rawTo.id
                val toEntry = toPresent[id]
                val fromId = fromIdByKey[pairingKey(rawTo)]?.takeIf { it !in usedFromIds }
                val fromEntry = fromId?.let { fromPresent[it] }

                if (ancestorMatched) {
                    // Outermost matched ancestor already owns this subtree.
                    walkTarget(rawTo.children, ancestorMatched = true, underUnmatchedLoupe = underUnmatchedLoupe)
                    continue
                }

                var isMatchedHere = false
                if (!underUnmatchedLoupe && fromEntry != null && toEntry != null) {
                    val fromNode = fromEntry.resolved
                    val toNode = toEntry.resolved
                    val fromKind = fromNode.kind
                    val toKind = toNode.kind
                    val crossesLoupeBoundary = fromEntry.nearestLoupeId != toEntry.nearestLoupeId ||
                        fromEntry.nearestLoupeId != null

                    if (canPair(fromNode, toNode) && !crossesLoupeBoundary) {
                        val addr = "${fromSlide.id}->${toSlide.id}/$id"
                        val fromSizeOk = satisfiesSpecimenSizeRule(fromNode, fromEntry.parentNode, beat = fromBeat, isStartEndpoint = false)
                        when {
                            // Connectors stay on the scene cross-fade path: they resolve live moving
                            // endpoint anchors from the shared anchor registry.
                            fromKind == NodeKind.Connector -> Unit

                            // Specimens and containers holding specimens require deterministic sizes at each endpoint.
                            !fromSizeOk ||
                                !satisfiesSpecimenSizeRule(toNode, toEntry.parentNode, beat = 0, isStartEndpoint = true) -> {
                                lintIssues += DocumentIssue(
                                    severity = IssueSeverity.LintWarning,
                                    code = "CROSS_SLIDE_SPECIMEN_MISSING_SIZE",
                                    address = addr,
                                    message = "Matched specimen (or container holding a specimen) '$id' lacks deterministic size (explicit w/h, or weight+cross-size in row/column) at one or both endpoints; it will cross-fade instead of travelling.",
                                )
                                lintNodes += CrossSlideIssueNodes(fromId!!, id, causedByFrom = !fromSizeOk)
                            }

                            else -> {
                                val fromGeom = computeDocumentTransform(fromSlide, fromId!!, fromBeat, stage, shearTolerance)
                                val toGeom = computeDocumentTransform(toSlide, id, 0, stage, shearTolerance)

                                val fromDetermined = fromGeom is DocumentTransformResult.Determined
                                val toDetermined = toGeom is DocumentTransformResult.Determined

                                val fromAffine: Affine2D
                                val dFrom: DecomposedTransform?
                                val fromAvailW: Double
                                if (fromGeom is DocumentTransformResult.Determined) {
                                    fromAffine = fromGeom.affine
                                    dFrom = fromGeom.decomposed
                                    fromAvailW = fromGeom.availableWidth
                                } else {
                                    val linear = (fromGeom as? DocumentTransformResult.NotDetermined)?.withoutUnknownSize
                                        ?: computeDocumentLinearTransform(fromSlide, fromId!!, fromBeat) ?: Affine2D.Identity
                                    fromAffine = linear
                                    dFrom = linear.decompose(shearTolerance)
                                    fromAvailW = fromNode.frame?.w ?: if (fromNode.isWidthlessTextBox) Double.POSITIVE_INFINITY else stage.width.toDouble()
                                }

                                val toAffine: Affine2D
                                val dTo: DecomposedTransform?
                                val toAvailW: Double
                                if (toGeom is DocumentTransformResult.Determined) {
                                    toAffine = toGeom.affine
                                    dTo = toGeom.decomposed
                                    toAvailW = toGeom.availableWidth
                                } else {
                                    val linear = (toGeom as? DocumentTransformResult.NotDetermined)?.withoutUnknownSize
                                        ?: computeDocumentLinearTransform(toSlide, id, 0) ?: Affine2D.Identity
                                    toAffine = linear
                                    dTo = linear.decompose(shearTolerance)
                                    toAvailW = toNode.frame?.w ?: if (toNode.isWidthlessTextBox) Double.POSITIVE_INFINITY else stage.width.toDouble()
                                }

                                if (dFrom == null || dTo == null) {
                                    lintIssues += DocumentIssue(
                                        severity = IssueSeverity.LintWarning,
                                        code = "CROSS_SLIDE_SHEARED_TRANSFORM",
                                        address = addr,
                                        message = "Node '$id' has a sheared endpoint transform (e.g. rotated child of a non-uniformly scaled parent); it will cross-fade instead of travelling.",
                                    )
                                    lintNodes += CrossSlideIssueNodes(fromId!!, id, causedByFrom = dFrom == null)
                                } else {
                                    usedFromIds += fromId!!
                                    pairs += MatchedPair(
                                        nodeId = id,
                                        kind = fromKind!!, // canPair checked that the kind is not null.
                                        fromNode = fromNode,
                                        toNode = toNode,
                                        fromAffine = fromAffine,
                                        toAffine = toAffine,
                                        fromTransform = dFrom,
                                        toTransform = dTo,
                                        fromAvailableWidth = fromAvailW,
                                        toAvailableWidth = toAvailW,
                                        specimenRef = fromNode.specimen?.ref,
                                        isDocumentDetermined = fromDetermined && toDetermined,
                                        rawFromNode = fromEntry.raw,
                                        rawToNode = toEntry.raw,
                                        fromNodeId = fromId,
                                        childFromIds = TravellingChildPairing.pair(
                                            from = fromNode,
                                            to = toNode,
                                            fromLastBeat = fromBeat,
                                            fromKeyOf = { pairingKey(fromPresent[it.id]?.raw ?: it) },
                                            toKeyOf = { pairingKey(toPresent[it.id]?.raw ?: it) },
                                            firstFromIdByKey = fromIdByKey,
                                            usedFromIds = usedFromIds,
                                        ),
                                        fromContainerOpacity = fromEntry.containerOpacity,
                                        toContainerOpacity = toEntry.containerOpacity,
                                        hasKnownPlaces = hasKnownPlace(fromGeom, fromSlide, fromId, fromBeat) &&
                                            hasKnownPlace(toGeom, toSlide, id, 0),
                                    )
                                    matchedIds += id
                                    isMatchedHere = true
                                }
                            }
                        }
                    }
                }

                val childUnderUnmatchedLoupe = underUnmatchedLoupe ||
                    (toEntry?.resolved?.kind == NodeKind.Loupe && !isMatchedHere)
                walkTarget(
                    rawTo.children,
                    ancestorMatched = isMatchedHere,
                    underUnmatchedLoupe = childUnderUnmatchedLoupe,
                )
            }
        }

        walkTarget(toSlide.nodes, ancestorMatched = false, underUnmatchedLoupe = false)
        return CrossSlideMatchResult(pairs = pairs, lintIssues = lintIssues, lintNodes = lintNodes)
    }

    /**
     * Single-owner rule for a travelling node pair `(A, B)` under [clock]:
     * - `Rest` or `Beat` on A -> [CrossSlideOwner.SceneA]
     * - `Cross(A, B)` -> [CrossSlideOwner.Overlay]
     * - `AtStart`, `Entrance`, `Rest`, or `Beat` on B -> [CrossSlideOwner.SceneB]
     */
    fun owner(
        fromSlideId: String,
        toSlideId: String,
        clock: DeckClock,
    ): CrossSlideOwner = when (val seg = clock.segment) {
        is DocSegment.Cross -> if (seg.fromSlideId == fromSlideId && seg.toSlideId == toSlideId) {
            CrossSlideOwner.Overlay
        } else if (seg.toSlideId == fromSlideId) {
            CrossSlideOwner.SceneA
        } else {
            CrossSlideOwner.SceneB
        }
        is DocSegment.Rest -> if (seg.slideId == fromSlideId) CrossSlideOwner.SceneA else CrossSlideOwner.SceneB
        is DocSegment.Beat -> if (seg.slideId == fromSlideId) CrossSlideOwner.SceneA else CrossSlideOwner.SceneB
        is DocSegment.AtStart -> if (seg.slideId == fromSlideId) CrossSlideOwner.SceneA else CrossSlideOwner.SceneB
        is DocSegment.Entrance -> if (seg.slideId == fromSlideId) CrossSlideOwner.SceneA else CrossSlideOwner.SceneB
    }

    /**
     * Canonical layer stacking order for a whole-slide transition.
     */
    fun transitionLayerOrder(transition: TransitionSpec?): SlideLayerOrder {
        val spec = transition ?: return SlideLayerOrder.BOverA
        return when (spec.type) {
            TransitionType.Reveal -> SlideLayerOrder.AOverB
            TransitionType.Zoom -> if (spec.direction?.trim().equals("out", ignoreCase = true)) SlideLayerOrder.AOverB else SlideLayerOrder.BOverA
            TransitionType.Scale -> if (spec.direction?.trim().equals("out", ignoreCase = true)) SlideLayerOrder.AOverB else SlideLayerOrder.BOverA
            TransitionType.Iris -> {
                val isOut = resolveTransitionDirection(TransitionType.Iris, spec.direction)?.first == "out"
                if (isOut) SlideLayerOrder.AOverB else SlideLayerOrder.BOverA
            }
            else -> SlideLayerOrder.BOverA
        }
    }

    /**
     * Computes the `sceneZIndex` for scene [slideId] under [clock].
     *
     * During `Cross(A, B)`: returns canonical stacking order from [transitionLayerOrder] (`AOverB`
     * gives A higher z-index than B; `BOverA` gives B higher z-index than A), independent of
     * navigation direction. Outside `Cross`: returns slide index order.
     */
    fun sceneZIndex(
        slideIndex: Int,
        slideId: String,
        clock: DeckClock,
        transitionOfSlide: (String) -> TransitionSpec?,
    ): Float {
        val seg = clock.segment
        if (seg is DocSegment.Cross) {
            val order = transitionLayerOrder(transitionOfSlide(seg.fromSlideId))
            if (slideId == seg.fromSlideId) {
                return if (order == SlideLayerOrder.AOverB) 2f else 1f
            }
            if (slideId == seg.toSlideId) {
                return if (order == SlideLayerOrder.AOverB) 1f else 2f
            }
        }
        return slideIndex.toFloat()
    }

    /**
     * Computes the local 2-D affine transform of [node] placed at un-transformed top-left `(x, y)`
     * with laid-out dimensions `(w, h)` inside its parent's content box.
     */
    fun nodeLocalTransform(
        node: NodeSpec,
        x: Double,
        y: Double,
        w: Double,
        h: Double,
    ): Affine2D {
        val ox = node.offset?.x ?: 0.0
        val oy = node.offset?.y ?: 0.0
        val sx = node.scale?.scaleX ?: 1.0
        val sy = node.scale?.scaleY ?: 1.0
        val rot = node.rotation

        var m = Affine2D.translation(x + ox, y + oy)
        if (rot != 0.0 || sx != 1.0 || sy != 1.0) {
            val pivotX = (node.origin?.x ?: 0.5) * w
            val pivotY = (node.origin?.y ?: 0.5) * h
            m = m *
                Affine2D.translation(pivotX, pivotY) *
                Affine2D.rotationDegrees(rot) *
                Affine2D.scale(sx, sy) *
                Affine2D.translation(-pivotX, -pivotY)
        }
        return m
    }

    /**
     * Computes the ancestor-composed 2×2 linear matrix (`rotation * scale` chain) for [nodeId] on
     * [slide] at [beat]. Because the 2×2 linear part depends solely on `rotation` and `scale` down
     * the ancestor chain and never on `(x, y, w, h)`, this enables plan-time shear and singularity
     * checks for flow-laid-out and auto-sized nodes before Lookahead layout runs.
     */
    fun computeDocumentLinearTransform(
        slide: SlideSpec,
        nodeId: String,
        beat: Int = 0,
    ): Affine2D? {
        val chain = findNodeChain(slide.nodes, nodeId) ?: return null
        var linear = Affine2D.Identity
        for (raw in chain) {
            val resolved = JsonMergePatch.resolveNodeAtBeat(raw, beat)
            val rot = resolved.rotation
            val sx = resolved.scale?.scaleX ?: 1.0
            val sy = resolved.scale?.scaleY ?: 1.0
            if (rot != 0.0) linear *= Affine2D.rotationDegrees(rot)
            if (sx != 1.0 || sy != 1.0) linear *= Affine2D.scale(sx, sy)
        }
        return linear
    }

    /** Whether the transform that a pair takes from [geometry] has the position of [nodeId] on [slide]. */
    private fun hasKnownPlace(geometry: DocumentTransformResult, slide: SlideSpec, nodeId: String, beat: Int): Boolean =
        when (geometry) {
            is DocumentTransformResult.Determined -> true
            is DocumentTransformResult.NotDetermined -> geometry.withoutUnknownSize != null || sitsInSlideCorner(slide, nodeId, beat)
        }

    /**
     * Whether [nodeId] has no position because it needs none: it is upright, and it and the stacks around it
     * start in the top left corner of [slide]. A transform without a position is then the right one.
     */
    private fun sitsInSlideCorner(slide: SlideSpec, nodeId: String, beat: Int): Boolean {
        if (computeDocumentLinearTransform(slide, nodeId, beat) != Affine2D.Identity) return false
        val chain = findNodeChain(slide.nodes, nodeId)?.map { JsonMergePatch.resolveNodeAtBeat(it, beat) } ?: return false
        val corner = Vec2(0.0, 0.0)
        return chain.withIndex().all { (index, node) ->
            val parent = chain.getOrNull(index - 1)
            val stack = parent?.stack
            val padding = stack?.let { drawnContainerPadding(it.padding, it.surface?.padding) }
            val position = node.frame.explicitPosition
            (parent == null || stack != null) &&
                (padding == null || (padding.left == 0.0 && padding.top == 0.0)) &&
                (node.offset ?: corner) == corner &&
                if (position != null) position == corner else parseBoxAlignment(node.align ?: stack?.alignItems) == Alignment.TopStart
        }
    }

    private fun satisfiesSpecimenSizeRule(
        node: NodeSpec,
        parentNode: NodeSpec?,
        beat: Int = 0,
        isStartEndpoint: Boolean = false,
    ): Boolean {
        val parentKind = parentNode?.kind
        if (node.kind == NodeKind.Specimen) {
            val w = node.frame?.w
            val h = node.frame?.h
            val weight = node.weight
            val hasExplicitSize = w != null && w > 0.0 && h != null && h > 0.0
            val parentHasWidth = (parentNode?.frame?.w ?: 0.0) > 0.0 || (parentNode?.weight ?: 0.0) > 0.0
            val parentHasHeight = (parentNode?.frame?.h ?: 0.0) > 0.0 || (parentNode?.weight ?: 0.0) > 0.0
            val hasRowWeightedSize = parentKind == NodeKind.Row &&
                parentHasWidth && weight != null && weight > 0.0 && h != null && h > 0.0
            val hasColWeightedSize = parentKind == NodeKind.Column &&
                parentHasHeight && weight != null && weight > 0.0 && w != null && w > 0.0
            if (!hasExplicitSize && !hasRowWeightedSize && !hasColWeightedSize) {
                return false
            }
        }
        for (child in node.children) {
            val present = if (isStartEndpoint) {
                JsonMergePatch.isNodePresentAtStart(child)
            } else {
                JsonMergePatch.isNodePresentAtBeat(child, beat)
            }
            if (!present) continue
            val resolvedChild = JsonMergePatch.resolveNodeAtBeat(child, beat)
            if (!satisfiesSpecimenSizeRule(resolvedChild, parentNode = node, beat = beat, isStartEndpoint = isStartEndpoint)) {
                return false
            }
        }
        return true
    }

    private data class EndpointNodeEntry(
        val raw: NodeSpec,
        val resolved: NodeSpec,
        val parentNode: NodeSpec?,
        val nearestLoupeId: String?,
        /** The opacity of all containers around the node, multiplied. */
        val containerOpacity: Double,
    )

    /** The beat [matchCrossSlidePairs] reads [slide] at: its last beat when left, beat 0 when entered. */
    private fun endpointBeat(slide: SlideSpec, isStartEndpoint: Boolean): Int =
        if (isStartEndpoint) 0 else slide.beats.lastIndex.coerceAtLeast(0)

    private fun endpointEntries(slide: SlideSpec, isStartEndpoint: Boolean): LinkedHashMap<String, EndpointNodeEntry> =
        collectEndpointNodes(slide.nodes, beat = endpointBeat(slide, isStartEndpoint), isStartEndpoint = isStartEndpoint)

    private fun collectEndpointNodes(
        nodes: List<NodeSpec>,
        beat: Int,
        isStartEndpoint: Boolean,
    ): LinkedHashMap<String, EndpointNodeEntry> {
        val map = LinkedHashMap<String, EndpointNodeEntry>()
        fun visit(list: List<NodeSpec>, parentNode: NodeSpec?, nearestLoupeId: String?, containerOpacity: Double) {
            for (raw in list) {
                val present = if (isStartEndpoint) {
                    // During Cross(A, B), nodes on B with a beat-0 enter build are still hidden.
                    TravellingChildPairing.isThereWhenEntered(raw)
                } else {
                    TravellingChildPairing.isThereWhenLeft(raw, beat)
                }
                if (present) {
                    val resolved = JsonMergePatch.resolveNodeAtBeat(raw, beat)
                    map[raw.id] = EndpointNodeEntry(raw, resolved, parentNode, nearestLoupeId, containerOpacity)
                    val childLoupeId = if (resolved.kind == NodeKind.Loupe) resolved.id else nearestLoupeId
                    visit(
                        raw.children,
                        parentNode = resolved,
                        nearestLoupeId = childLoupeId,
                        containerOpacity = containerOpacity * resolved.opacity.coerceIn(0.0, 1.0),
                    )
                }
            }
        }
        visit(nodes, parentNode = null, nearestLoupeId = null, containerOpacity = 1.0)
        return map
    }

    /**
     * Key that pairs nodes across slides: an explicit `match` (never equal to a plain id, so keyed
     * and unkeyed nodes do not pair), otherwise the node id.
     */
    fun pairingKey(node: NodeSpec): String = node.match?.let { "match:$it" } ?: "id:${node.id}"

    /*
     * Match keys compare exactly as written: spaces and case are part of the key. Trimming here would
     * make existing decks whose keys differ only by spaces start to pair. Text typed by an author is
     * trimmed once, where it is typed; a key copied from another element is kept as written.
     * Every comparison of match keys goes through [pairingKey], [pairsWith] or [hasMatchKey].
     */

    /** Whether Magic Move pairs [a] with [b] by key (see [pairingKey]). */
    fun pairsWith(a: NodeSpec, b: NodeSpec): Boolean = pairingKey(a) == pairingKey(b)

    /** Whether [node] has exactly the `match` key [key]. */
    fun hasMatchKey(node: NodeSpec, key: String): Boolean = node.match == key

    fun findNodeChain(nodes: List<NodeSpec>, targetId: String): List<NodeSpec>? {
        for (node in nodes) {
            if (node.id == targetId) return listOf(node)
            val sub = findNodeChain(node.children, targetId)
            if (sub != null) return listOf(node) + sub
        }
        return null
    }
}

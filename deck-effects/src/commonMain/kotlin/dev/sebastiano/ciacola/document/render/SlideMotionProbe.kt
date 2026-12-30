package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.WaveShape
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.LayerState
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.abs

/** One time to look at a slide. Each one is a key of its own, so the frames of a slide are kept by it. */
internal class Moment(val clock: DeckClock, val heldLoop: HeldLoop? = null)

/** An element of a slide and the containers around it, the closest one first. */
internal class SlideElement(val raw: NodeSpec, val parent: SlideElement?) {
    val ancestors: List<SlideElement> = generateSequence(parent) { it.parent }.toList()
}

/** What is known about an element during one whole segment. */
internal class ElementTraits(
    val hasWidth: Boolean,
    val hasHeight: Boolean,
    /** False when the alignment or the container places the element: its place is known only after layout. */
    val isPlaced: Boolean,
    /** Something else than the layer draws what shows (letters, a shader, copies), also for the content. */
    val isDrawnByPieces: Boolean,
    val measuresVisibility: Boolean,
)

/** An element of a resting slide, or one that travels between two slides, in stage coordinates. */
internal class StageRest(
    /** `null` when a container places the element, so its place is not known without layout. */
    private val affine: Affine2D?,
    val width: Double?,
    val height: Double?,
    private val opacity: Double,
) {
    val isPlaced: Boolean get() = affine != null

    /** The pose with [forcedWidth] and [forcedHeight] when they are set, for a size that is not known on both slides. */
    fun pose(
        forcedWidth: Double?,
        forcedHeight: Double?,
        withPlace: Boolean,
        stageSize: Size,
        layer: LayerState = LayerState.Identity,
    ): MotionPose {
        val w = forcedWidth ?: width ?: UNKNOWN_WIDTH
        val h = forcedHeight ?: height ?: UNKNOWN_HEIGHT
        val corners = layerCorners(w, h, layer, affine.takeIf { withPlace } ?: Affine2D.Identity)
        val onStage = if (withPlace && affine != null) {
            stageShare(corners, stageSize.width.toDouble(), stageSize.height.toDouble())
        } else {
            shareWithoutPlace(layer, stageSize)
        }
        return MotionPose(corners, 1.0, opacity * layerVisibility(layer, w, h) * onStage)
    }
}

/** Evaluates the elements of one [slide] while [plan] plays, without drawing them. */
internal class SlideMotionProbe(
    private val slide: SlideSpec,
    private val plan: SegmentPlan,
    private val stageSize: Size,
    private val colorResolver: DocumentColorResolver,
) {
    /** Every element, each container before what is inside it. */
    val elements: List<SlideElement> = buildList {
        fun add(node: NodeSpec, parent: SlideElement?) {
            val element = SlideElement(node, parent)
            add(element)
            node.children.forEach { add(it, element) }
        }
        slide.nodes.forEach { add(it, null) }
    }
    private val byId: Map<String, SlideElement> = elements.associateBy { it.raw.id }
    private val tracksById: Map<String, List<TrackPlan>> = plan.tracks.groupBy { it.nodeId }
    private val frames = HashMap<SlideElement, HashMap<Moment, EvaluatedNodeFrame>>()
    private val nodesAtBeat = HashMap<Pair<String, Int>, NodeSpec>()
    private val nodesAfterBuild = HashMap<Pair<String, Int>, NodeSpec>()
    private val traitsOf = HashMap<SlideElement, ElementTraits>()

    fun element(id: String): SlideElement? = byId[id]

    /** True when a build moves [element], or its container moves it as one of its pieces. */
    fun isActive(element: SlideElement): Boolean =
        tracksOf(element).isNotEmpty() || element.parent?.let { tracksOf(it).isNotEmpty() } == true

    fun frame(element: SlideElement, moment: Moment): EvaluatedNodeFrame =
        frames.getOrPut(element) { HashMap() }.getOrPut(moment) {
            DocumentMotionEvaluator.evaluateNode(
                rawNode = element.raw,
                slide = slide,
                clock = moment.clock,
                segmentPlan = plan,
                stageSize = stageSize,
                densityValue = AUDIT_DENSITY,
                colorResolver = colorResolver,
                reducedMotion = false,
                inheritedDelivery = element.parent?.let { frame(it, moment).childDeliveries[element.raw.id] },
                resolveNodeAtBeat = { node, beat -> nodesAtBeat.getOrPut(node.id to beat) { JsonMergePatch.resolveNodeAtBeat(node, beat) } },
                resolveNodeAfterBuild = { node, index ->
                    nodesAfterBuild.getOrPut(node.id to index) { JsonMergePatch.resolveNodeAfterBuild(node, index) }
                },
                heldLoop = moment.heldLoop,
                containerPlace = element.parent?.takeIf { element.raw.builds.any { build -> build.crossesStageEdge() } }?.let { contentPlace(it, moment) },
            )
        }

    /** Where the children of [container] are on the slide, as the renderer finds it. */
    private fun contentPlace(container: SlideElement, moment: Moment): ContainerPlace =
        (container.parent?.let { contentPlace(it, moment) } ?: ContainerPlace.Slide).inside(frame(container, moment), canBePlaced(container))

    /** False in a row or a column, which ignores the position in the frame. */
    private fun canBePlaced(element: SlideElement): Boolean =
        element.parent.let { it == null || it.raw.kind == NodeKind.Stack || it.raw.kind == NodeKind.Loupe }

    /** The traits of [element] and of everything around it, from the moments that [momentsOf] gives for each. */
    fun traits(element: SlideElement, momentsOf: (SlideElement) -> List<Moment>): Map<SlideElement, ElementTraits> =
        (listOf(element) + element.ancestors).associateWith { part ->
            traitsOf.getOrPut(part) { findTraits(part, momentsOf(part)) }
        }

    private fun findTraits(element: SlideElement, moments: List<Moment>): ElementTraits {
        val seen = moments.map { frame(element, it) }
        val nodes = seen.map { it.resolvedNode }
        val isPlaced = canBePlaced(element) &&
            seen.all { it.placementBlend == null } &&
            nodes.map { it.frame.explicitPosition == null }.distinct().size == 1
        val builds = tracksOf(element).mapNotNull { buildOf(element, it) }
        val byPieces = seen.any {
            it.contentEffect != null || it.layerState.repeat != null || it.textState is DocumentTextRenderState.Build
        } || builds.any { build -> build.delivery.let { it != DeliveryBy.Whole && it != DeliveryBy.Child } || build.effectId in GLYPH_EFFECTS }
        // A container that brings its children in one by one shows nothing itself, unless it has a surface.
        val showsOnlyChildren = seen.any { it.childDeliveries.isNotEmpty() } && nodes.none { it.surface() != null }
        return ElementTraits(
            hasWidth = nodes.all { it.frame?.w != null },
            hasHeight = nodes.all { it.layoutFrameHeight != null },
            isPlaced = isPlaced,
            isDrawnByPieces = byPieces,
            measuresVisibility = !byPieces && !showsOnlyChildren && element.raw.kind != NodeKind.Loupe &&
                element.ancestors.none { traitsOf.getOrPut(it) { findTraits(it, moments) }.isDrawnByPieces },
        )
    }

    /** Where [element] is in its container and how much of it shows, everything around it included. */
    fun pose(element: SlideElement, moment: Moment, traits: Map<SlideElement, ElementTraits>): MotionPose {
        val outer = around(element, moment, traits)
        val own = poseInParent(element, moment, traits.getValue(element), outer)
        val frame = frame(element, moment)
        val drawn = frame.pathTrim?.let { it.visibleFraction.toDouble() * it.alpha } ?: 1.0
        val surface = if (frame.childDeliveries.isEmpty()) 1.0 else frame.surfaceAlpha.toDouble()
        return MotionPose(own.corners, own.stageScale, own.visibility * outer.visibility * drawn * surface)
    }

    /** What the containers around an element do to it. */
    private class Surroundings(
        /** From the element's parent to the stage, or `null` when one of the containers is placed by layout. */
        val toStage: Affine2D?,
        val scale: Double,
        val visibility: Double,
        /** The turn and the scale of all containers, which are always known. Its translation means nothing. */
        val turnAndScale: Affine2D,
    )

    private fun around(element: SlideElement, moment: Moment, traits: Map<SlideElement, ElementTraits>): Surroundings {
        var toStage: Affine2D? = Affine2D.Identity
        var scale = 1.0
        var visibility = 1.0
        var turnAndScale = Affine2D.Identity
        for (container in element.ancestors.asReversed()) {
            val known = traits.getValue(container)
            val pose = poseInParent(container, moment, known, Surroundings(toStage, scale, visibility, turnAndScale))
            visibility *= pose.visibility
            val local = localTransform(container, moment, known)
            scale *= local.averageScale()
            turnAndScale *= local
            val payload = frame(container, moment).resolvedNode.let { it.stack ?: it.row ?: it.column }
            val padding = combinePadding(payload?.padding, payload?.surface?.padding)
            val hasPlace = known.isPlaced && frame(container, moment).resolvedNode.frame.explicitPosition != null
            toStage = if (hasPlace) toStage?.let { it * local * Affine2D.translation(padding.left, padding.top) } else null
        }
        return Surroundings(toStage, scale, visibility, turnAndScale)
    }

    /** The element's own part: its transform, its builds, its opacity, and how much of it is on the stage. */
    private fun poseInParent(element: SlideElement, moment: Moment, known: ElementTraits, outer: Surroundings): MotionPose {
        val frame = frame(element, moment)
        val node = frame.resolvedNode
        val w = width(node, known)
        val h = height(node, known)
        // The builds of a loupe move its lens, not the element.
        val layer = if (element.raw.kind == NodeKind.Loupe) LayerState.Identity else frame.layerState
        val corners = layerCorners(w, h, layer, localTransform(element, moment, known))
        val onStage = if (known.isPlaced && node.frame.explicitPosition != null && outer.toStage != null) {
            stageShare(mapCorners(corners, outer.toStage), stageSize.width.toDouble(), stageSize.height.toDouble())
        } else {
            shareWithoutPlace(layer, stageSize, outer.turnAndScale)
        }
        return MotionPose(corners, outer.scale, share(node.opacity) * layerVisibility(layer, w, h) * onStage)
    }

    private fun localTransform(element: SlideElement, moment: Moment, known: ElementTraits): Affine2D {
        val frame = frame(element, moment)
        val node = frame.resolvedNode
        val position = node.frame.explicitPosition.takeIf { known.isPlaced }
        val path = frame.motionPathDelta
        val onPath = if (known.isPlaced) Affine2D.translation(path.x.toDouble(), path.y.toDouble()) else Affine2D.Identity
        return onPath * CrossSlideGeometry.nodeLocalTransform(
            node = node,
            x = position?.x ?: 0.0,
            y = position?.y ?: 0.0,
            w = width(node, known),
            h = height(node, known),
        )
    }

    /** [element] on a slide at rest, in stage coordinates. */
    fun restOnStage(element: SlideElement, moment: Moment): StageRest {
        val traits = traits(element) { listOf(moment) }
        val outer = around(element, moment, traits)
        val node = frame(element, moment).resolvedNode
        val isPlaced = traits.getValue(element).isPlaced && node.frame.explicitPosition != null
        return StageRest(
            affine = if (isPlaced) outer.toStage?.let { it * localTransform(element, moment, traits.getValue(element)) } else null,
            width = node.frame?.w,
            height = node.layoutFrameHeight,
            opacity = share(node.opacity) * outer.visibility,
        )
    }

    /** The times at which a build of [element], or of a container around it, is meant to cut. */
    fun cuts(element: SlideElement): List<ClosedFloatingPointRange<Float>> =
        (listOf(element) + element.ancestors).flatMap { part ->
            tracksOf(part).flatMap { track ->
                val isCut = track.durationMs < AUDIT_FRAME_MS || buildOf(part, track)?.isMeantToCut() == true
                val instantPieces = track.pieces?.slots.orEmpty().filter { it.durationMs < AUDIT_FRAME_MS }.map {
                    val start = (track.startMs + it.startMs).toFloat()
                    start - CUT_MARGIN_MS..start + it.durationMs + CUT_MARGIN_MS
                }
                if (isCut) listOf(track.range()) else instantPieces
            }
        }

    /** The times at which [element], or a container around it, plays an emphasis. */
    fun shakes(element: SlideElement): List<ClosedFloatingPointRange<Float>> =
        (listOf(element) + element.ancestors).flatMap { part ->
            tracksOf(part).filter { it.kind == TrackKind.Emphasis }.map { it.range() }
        }

    private fun tracksOf(element: SlideElement): List<TrackPlan> = tracksById[element.raw.id].orEmpty()

    private fun buildOf(element: SlideElement, track: TrackPlan): Build? =
        track.buildIndex?.let { element.raw.builds.getOrNull(it) }
            ?: track.buildId?.let { id -> element.raw.builds.firstOrNull { it.id == id } }

    // An element without a size gets a small one, so a turn or a growth is never reported larger than it is.
    private fun width(node: NodeSpec, known: ElementTraits) = node.frame?.w.takeIf { known.hasWidth } ?: UNKNOWN_WIDTH

    private fun height(node: NodeSpec, known: ElementTraits) = node.layoutFrameHeight.takeIf { known.hasHeight } ?: UNKNOWN_HEIGHT
}

/** The time of this track, with a little room for rounding. */
internal fun TrackPlan.range(): ClosedFloatingPointRange<Float> = startMs - CUT_MARGIN_MS..endMs + CUT_MARGIN_MS

/** Builds that show or hide an object at once because the author asked for it. */
internal val CUT_EFFECTS: Set<String?> = setOf(BuildEffects.APPEAR)

/** The density that the stage draws with. A text without a size of its own gets its size, and so its distances, from it. */
internal val AUDIT_DENSITY: Float = DocumentRenderConfig().baseDensity

internal const val UNKNOWN_WIDTH: Double = 200.0
internal const val UNKNOWN_HEIGHT: Double = 100.0

/** Effects that change letters one at a time. Their layer says nothing about what shows. */
private val GLYPH_EFFECTS = setOf(BuildEffects.KEYBOARD, MotionPresetDeclarations.SCRAMBLE, MotionPresetDeclarations.FONT_CYCLE)

private const val CUT_MARGIN_MS = 1.5f

/** Wave shapes that go from one value to another at once. */
private val STEPPED_WAVES = setOf(WaveShape.Square, WaveShape.Saw)
private val STEPPED_WAVE_ARGS = setOf("square", "saw")

private val Build.effectId: String?
    get() = when (this) {
        is Build.Enter -> effect
        is Build.Exit -> effect
        is Build.Emphasis -> effect
        is Build.Change, is Build.Playback, is Build.Sim -> null
    }

private val Build.delivery: DeliveryBy
    get() = when (this) {
        is Build.Enter -> by
        is Build.Exit -> by
        is Build.Emphasis -> by
        is Build.Change, is Build.Playback, is Build.Sim -> DeliveryBy.Whole
    }

private fun Build.isMeantToCut(): Boolean = when (this) {
    is Build.Enter -> effect in CUT_EFFECTS || hasSteps(args, channels)
    is Build.Exit -> effect in CUT_EFFECTS || hasSteps(args, channels)
    is Build.Emphasis -> effect in CUT_EFFECTS || hasSteps(args, channels)
    is Build.Change, is Build.Playback, is Build.Sim -> false
}

private fun hasSteps(args: Map<String, JsonElement>, channels: Map<String, MotionChannelSpec>): Boolean {
    val shape = (args["shape"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
    return shape in STEPPED_WAVE_ARGS || channels.values.any { it.hasSteps() }
}

private fun MotionChannelSpec.hasSteps(): Boolean {
    val window = window
    val hasEmptyWindow = window != null && window.size == 2 && window[1] <= window[0]
    val hasDoubleKey = keyframes.orEmpty().zipWithNext().any { (a, b) -> b.at <= a.at }
    return hasEmptyWindow || hasDoubleKey || wave?.shape in STEPPED_WAVES
}

private fun NodeSpec.surface() = (stack ?: row ?: column)?.surface

private fun share(opacity: Double): Double = if (opacity.isNaN()) opacity else opacity.coerceIn(0.0, 1.0)

/**
 * An estimate of how much of an element is on the stage when only its [layer] is known, and how its containers
 * [turnAndScale] it. It is 0 when that moves the element by a whole stage, which is how far `moveIn` takes an
 * element whose place it does not know. In between it changes evenly: nobody knows when the element crosses the
 * edge, and a switch from 0 to 1 would look like a pop.
 */
private fun shareWithoutPlace(layer: LayerState, stageSize: Size, turnAndScale: Affine2D = Affine2D.Identity): Double {
    val x = turnAndScale.a * layer.translationX + turnAndScale.c * layer.translationY
    val y = turnAndScale.b * layer.translationX + turnAndScale.d * layer.translationY
    val away = maxOf(abs(x) / stageSize.width, abs(y) / stageSize.height)
    return if (away.isNaN()) 1.0 else 1.0 - away.coerceAtMost(1.0)
}

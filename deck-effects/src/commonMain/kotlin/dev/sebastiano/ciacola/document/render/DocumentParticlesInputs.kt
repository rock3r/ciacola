package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.ParticlesSimMapping
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.sim.SimAppearance
import dev.sebastiano.ciacola.sim.SimClock

/** What a particles system reads from a node that one of its fields or bodies follows. */
@Immutable
internal data class ParticlesFollowedNode(val id: String, val text: TextPayload?, val frame: FrameSpec?)

/**
 * Everything a particles system reads from the rest of its slide and from the segment plans.
 *
 * Two inputs are equal when the simulation they give is the same, so [slide] is not compared: the
 * system reads its nodes only for the other values here. This lets the system skip an edit that
 * changes only other nodes or their timing.
 */
@Immutable
internal class ParticlesSlideInputs(
    /**
     * The live slide these inputs were read from. For a reprise it holds the nodes of its
     * [SlideSpec.simulation], which are the ones to look up the followed nodes in.
     */
    val slide: SlideSpec,
    /** When the node appears on its slide: the simulation clock starts then. */
    val appearance: SimAppearance,
    /** The texts and nodes that goal fields and bodies follow. */
    val followed: List<ParticlesFollowedNode>,
    /** The slide positions of [followed] and of the system itself; empty when it follows nothing. */
    val origins: List<Pair<Double, Double>?>,
    /** The width of the area that the system simulates in, or `null` when it fills its parent. */
    val width: Double?,
    /** The height of that area, or `null`. */
    val height: Double?,
) {
    override fun equals(other: Any?): Boolean = this === other ||
        other is ParticlesSlideInputs && appearance == other.appearance && followed == other.followed && origins == other.origins &&
        width == other.width && height == other.height

    override fun hashCode(): Int =
        (((appearance.hashCode() * 31 + followed.hashCode()) * 31 + origins.hashCode()) * 31 + width.hashCode()) * 31 + height.hashCode()
}

/**
 * Reads the [ParticlesSlideInputs] of [rawNode] from [ctx], which must hold the live document and slide.
 *
 * On a reprise they come from its [SlideSpec.simulation], so its system starts with the entrance on the
 * hub, and follows the texts and nodes that the hub's system follows, also those that have left.
 */
@Composable
internal fun rememberParticlesSlideInputs(
    rawNode: NodeSpec,
    payload: ParticlesPayload,
    ctx: DocumentNodeRenderContext,
): ParticlesSlideInputs {
    val slide = ctx.slide
    val source = slide.simulation
    // The simulation clock starts when the node (or a container of it) enters, at the start the
    // segment plan gives that entrance (the same start the motion evaluator draws).
    val renderCache = LocalDocumentRenderCache.current
    val appearance = remember(ctx.document, slide, rawNode.id, renderCache, ctx.reducedMotion) {
        val planForBeat: (Int) -> SegmentPlan = { beat ->
            renderCache?.segmentPlan(source?.slideId ?: slide.id, beat) ?: SegmentPlanner.planSegment(
                document = ctx.document,
                slideId = source?.slideId ?: slide.id,
                beat = beat,
                reducedMotion = ctx.reducedMotion,
                specimens = ctx.config.specimens,
                themeName = ctx.config.themeName ?: ctx.document.defaultTheme,
            )
        }
        ParticlesSimMapping.appearance(source?.nodes ?: slide.nodes, rawNode.id, planForBeat)
    }
    val frame = rawNode.frame
    return remember(slide, rawNode.id, payload, appearance, frame?.w, frame?.h) {
        val nodes = source?.nodes ?: slide.nodes
        // Goal fields and text and node bodies follow their nodes, so an edit to one, or a move of one
        // or of this system (or of a container of either), rebuilds the simulation.
        val followed = (payload.fields.mapNotNull { it.target } + payload.physics?.bodies.orEmpty().mapNotNull { it.text ?: it.node })
            .mapNotNull { id -> findSlideNode(nodes, id) }
            .map { ParticlesFollowedNode(it.id, it.text, it.frame) }
        val origins = if (followed.isEmpty()) emptyList() else (followed.map { it.id } + rawNode.id).map { slideOrigin(nodes, it) }
        // The hub's system simulates in its first-step frame, also when a later step resizes it.
        val area = if (source != null) (findSlideNode(nodes, rawNode.id) ?: rawNode).frame else frame
        ParticlesSlideInputs(
            slide = if (source != null) slide.copy(nodes = nodes) else slide,
            appearance = if (source != null) appearance.shownBy(slide.settledFromBeat ?: 0, payload) else appearance,
            followed = followed,
            origins = origins,
            width = area?.w,
            height = area?.h,
        )
    }
}

/**
 * This appearance, no later than the start of [settledBeat]. A reprise shows its system at once, so an
 * entrance with a long delay on the hub must not leave the system waiting there.
 */
private fun SimAppearance.shownBy(settledBeat: Int, payload: ParticlesPayload): SimAppearance {
    if (withSlide) return this
    val beatMs = (payload.beatMs ?: SimClock.DEFAULT_BEAT_MS.toInt()).coerceAtLeast(1).toLong()
    val latestMs = (settledBeat - beat).coerceAtLeast(0) * beatMs
    return if (delayMs <= latestMs) this else copy(delayMs = latestMs.toInt())
}

/** Whether [desc] is a particles system without `repeat` copies, which composes with [particlesStableContext]. */
internal fun isParticlesLeaf(desc: StructuralNodeDescriptor): Boolean =
    desc.rawNode.kind == NodeKind.Particles &&
        desc.settledNode.kind == NodeKind.Particles &&
        desc.settledNode.repeat == null &&
        !usesRepeater(desc.rawNode)

/**
 * The context a particles system is composed with: a [timingStableContext] that also leaves out the
 * times of the playing segment. The system reads other nodes and its start only from [inputs], and
 * the running clock only while it draws, through [DocumentNodeRenderContext.clockProvider].
 */
internal fun DocumentNodeRenderContext.particlesStableContext(inputs: ParticlesSlideInputs): DocumentNodeRenderContext =
    timingStableContext().copy(
        structuralClock = structuralClock.copy(t = 0f, effMs = 0f),
        segmentPlan = SegmentPlan.Empty,
        particlesInputs = inputs,
    )

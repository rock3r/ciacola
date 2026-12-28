package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import dev.bnorm.storyboard.layout.decorated.DecorationScope
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.LoupeBitmapSampling
import dev.sebastiano.ciacola.document.LoupeCallout
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.LoupeShapes
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.parseBoxAlignment
import dev.sebastiano.ciacola.effects.CalloutLens
import dev.sebastiano.ciacola.effects.GlassLens
import dev.sebastiano.ciacola.effects.GlassLoupeEmergence
import dev.sebastiano.ciacola.effects.GlassLoupeShape
import dev.sebastiano.ciacola.effects.LocalStageAnchorRegistry
import dev.sebastiano.ciacola.effects.LoupeBitmapRegistry
import dev.sebastiano.ciacola.effects.LoupeLensCrossFade
import dev.sebastiano.ciacola.effects.LoupeRecording
import dev.sebastiano.ciacola.effects.LoupeStage
import dev.sebastiano.ciacola.effects.glassOptics
import dev.sebastiano.ciacola.effects.rememberLoupeBitmapRegistry

/**
 * The node [nodeId] that a loupe magnifies, and the [scope] in which the loupe looks for it. A loupe that
 * travels between two slides and changes there has a target on each of them, and [side] tells which one this is.
 */
@Immutable
internal data class LoupeTarget(val scope: DecorationScope, val nodeId: String, val side: LoupeSide? = null) {
    /** What the loupe finds the node by. The two slides can use one id for two different nodes. */
    val key: Any = if (side == null) nodeId else side to nodeId
}

/** One of the two slides that a loupe travels between. */
internal enum class LoupeSide { Outgoing, Incoming }

/**
 * Reports the node [nodeId] to every loupe around it that magnifies it: loupes can be nested. A node that
 * travels between two slides has its id on each of them, or `null` when it is not there.
 */
internal fun Modifier.decorateLoupeTarget(
    targets: List<LoupeTarget>,
    nodeId: String,
    outgoingId: String? = nodeId,
    incomingId: String? = nodeId,
): Modifier {
    var modifier = this
    for (target in targets) {
        val id = when (target.side) {
            null -> nodeId
            LoupeSide.Outgoing -> outgoingId
            LoupeSide.Incoming -> incomingId
        }
        if (target.nodeId == id) modifier = with(target.scope) { modifier.decorate(target.key) }
    }
    return modifier
}

/**
 * True when [node] is a glass loupe or holds one at any depth. Its lens can reach past the node frame,
 * so a fade on such a node must not use a translucent graphics layer, which would cut the lens to the
 * frame (see [unboundedFade]).
 */
internal fun containsGlassLoupe(node: NodeSpec): Boolean =
    node.loupe?.isGlass == true || node.children.any(::containsGlassLoupe)

/** How the lens of a loupe that travels between two slides gets from the one on the [outgoing] slide to the next. */
internal sealed interface LoupeLensChange {
    val outgoing: LoupePayload

    /** How far the loupe has come, from 0 to 1. Read it only in layout and draw code. */
    val share: () -> Float

    /** One lens glides from the target on the outgoing slide to the one on the next slide. */
    class TargetMove(override val outgoing: LoupePayload, override val share: () -> Float) : LoupeLensChange

    /** The lens of the outgoing slide, with its [settings] at each moment, fades into the one of the next slide. */
    class Fade(
        override val outgoing: LoupePayload,
        override val share: () -> Float,
        val settings: () -> LoupePayload,
    ) : LoupeLensChange
}

/**
 * How the lens of a loupe changes on its way from [from] to [to], or `null` when one lens on one target shows
 * all of the way. That is so with the same mode and the same target on both slides, and also when the outgoing
 * slide shows no lens. [childFromIds] gives the outgoing id of each node inside that travels, by its next id.
 */
internal fun loupeLensChange(
    from: NodeSpec,
    to: NodeSpec,
    fromLensVisible: Boolean,
    toLensVisible: Boolean,
    childFromIds: Map<String, String>,
    live: () -> NodeSpec,
    share: () -> Float,
): LoupeLensChange? {
    val outgoing = from.loupe ?: return null
    val incoming = to.loupe ?: return null
    if (!fromLensVisible) return null
    if (outgoing.isGlass != incoming.isGlass) {
        return LoupeLensChange.Fade(outgoing, share) {
            // Read for its state only, so the lens is drawn again while the loupe moves. Its settings stay
            // those of its own slide: a size of the one mode means nothing to the other.
            live()
            outgoing
        }
    }
    val sameKind = from.descendant(outgoing.target)?.kind == to.descendant(incoming.target)?.kind
    val sameTarget = childFromIds[incoming.target] == outgoing.target || (outgoing.target == incoming.target && sameKind)
    // A glass lens with an anchor is on its anchor, whatever its target is.
    val ignoresTarget = incoming.isGlass && outgoing.anchor != null && incoming.anchor != null
    if (sameTarget || ignoresTarget) return null
    return if (sameKind && toLensVisible) {
        LoupeLensChange.TargetMove(outgoing, share)
    } else {
        LoupeLensChange.Fade(outgoing, share) { live().loupe ?: outgoing }
    }
}

private fun NodeSpec.descendant(id: String): NodeSpec? =
    children.firstNotNullOfOrNull { child -> if (child.id == id) child else child.descendant(id) }

/** What the nodes inside [loupe] report themselves to: its target, and with a [change] also the one it had before. */
internal fun DecorationScope.loupeTargets(loupe: LoupePayload, change: LoupeLensChange?): List<LoupeTarget> =
    if (change == null) {
        listOf(LoupeTarget(this, loupe.target))
    } else {
        listOf(
            LoupeTarget(this, change.outgoing.target, LoupeSide.Outgoing),
            LoupeTarget(this, loupe.target, LoupeSide.Incoming),
        )
    }

private val LoupePayload.redrawsBitmaps: Boolean get() = isGlass && bitmapSampling == LoupeBitmapSampling.NEAREST

/**
 * Renders a `loupe` node in its [LoupePayload.mode]: the Keynote-style callout (default) or the
 * in-place glass lens. Every renderer path (live, travelling, static overlay) goes through here so
 * both modes behave the same in magic moves and transitions.
 *
 * With a [change], the other parameters are those of the slide that comes in, and [content] reports to
 * both [loupeTargets].
 */
@Composable
internal fun DocumentLoupeStage(
    loupe: LoupePayload,
    progress: () -> Float,
    ctx: DocumentNodeRenderContext,
    modifier: Modifier,
    emergence: () -> GlassLoupeEmergence = { GlassLoupeEmergence.Resting },
    loupeProvider: (() -> LoupePayload)? = null,
    onLens: ((outline: Path?, coordinates: LayoutCoordinates?) -> Unit)? = null,
    change: LoupeLensChange? = null,
    content: @Composable DecorationScope.() -> Unit,
) {
    val outgoing = (change as? LoupeLensChange.Fade)?.outgoing
    val bitmapRegistry = rememberLoupeBitmapRegistry(loupe.redrawsBitmaps || outgoing?.redrawsBitmaps == true)
    LoupeStage(
        modifier = modifier,
        decorations = emptyList(),
        hasGlassLens = loupe.isGlass || outgoing?.isGlass == true,
        bitmapRegistry = bitmapRegistry,
        lens = { recording ->
            val incomingLens: @Composable BoxScope.(targetBox: () -> Rect?) -> Unit = { targetBox ->
                DocumentLoupeLens(loupe, recording, bitmapRegistry, targetBox, progress, ctx, emergence, loupeProvider, onLens)
            }
            when (change) {
                null -> incomingLens { recording.boxOf(loupe.target) }
                is LoupeLensChange.TargetMove -> incomingLens {
                    val from = recording.boxOf(LoupeSide.Outgoing to change.outgoing.target)
                    val to = recording.boxOf(LoupeSide.Incoming to loupe.target)
                    if (from != null && to != null) lerp(from, to, change.share().coerceIn(0f, 1f)) else to ?: from
                }
                is LoupeLensChange.Fade -> LoupeLensCrossFade(
                    share = change.share,
                    outgoing = {
                        DocumentLoupeLens(
                            loupe = change.outgoing,
                            recording = recording,
                            bitmapRegistry = bitmapRegistry,
                            targetBox = { recording.boxOf(LoupeSide.Outgoing to change.outgoing.target) },
                            progress = { 1f },
                            ctx = ctx,
                            emergence = { GlassLoupeEmergence.Resting },
                            loupeProvider = change.settings,
                            onLens = null,
                        )
                    },
                    incoming = { incomingLens { recording.boxOf(LoupeSide.Incoming to loupe.target) } },
                )
            }
        },
        content = content,
    )
}

/** One lens of a loupe with the settings of [loupe], over the [recording] of what the loupe wraps. */
@Composable
private fun BoxScope.DocumentLoupeLens(
    loupe: LoupePayload,
    recording: LoupeRecording,
    bitmapRegistry: LoupeBitmapRegistry?,
    targetBox: () -> Rect?,
    progress: () -> Float,
    ctx: DocumentNodeRenderContext,
    emergence: () -> GlassLoupeEmergence,
    loupeProvider: (() -> LoupePayload)?,
    onLens: ((outline: Path?, coordinates: LayoutCoordinates?) -> Unit)?,
) {
    val density = LocalDensity.current
    val style = ctx.theme.styles.loupe
    val anchors = LocalStageAnchorRegistry.current
    val targetMotion: () -> Unit = {
        // A Magic Move drives the travelling target with the loupe itself.
        loupeProvider?.invoke()
        anchors?.readMotionOf(loupe.target)
    }
    val lensBg = when (val fill = loupe.lensFill) {
        is Fill.Solid -> ctx.colorResolver.resolve(fill.color, Color.Unspecified)
        else -> Color.Unspecified
    }
    val lensBgProvider: (() -> Color)? = if (loupeProvider != null) {
        {
            when (val fill = loupeProvider().lensFill) {
                is Fill.Solid -> ctx.colorResolver.resolve(fill.color, Color.Unspecified)
                else -> Color.Unspecified
            }
        }
    } else {
        null
    }
    if (!loupe.isGlass) {
        CalloutLens(
            recording = recording,
            targetKey = loupe.target,
            targetBox = targetBox,
            progress = progress,
            loupeAlignment = parseBoxAlignment(loupe.align ?: "centerEnd"),
            loupeDiameter = (loupe.diameter ?: LoupeCallout.DEFAULT_DIAMETER).toStageDp(density),
            zoom = loupe.resolvedZoom.toFloat(),
            lensBackgroundColor = lensBg,
            zoomProvider = if (loupeProvider != null) ({ loupeProvider().resolvedZoom.toFloat() }) else null,
            loupeDiameterProvider = if (loupeProvider != null) ({ (loupeProvider().diameter ?: LoupeCallout.DEFAULT_DIAMETER).toStageDp(density) }) else null,
            loupeAlignmentProvider = if (loupeProvider != null) ({ parseBoxAlignment(loupeProvider().align ?: "centerEnd") }) else null,
            lensBackgroundColorProvider = lensBgProvider,
            targetMotion = targetMotion,
            onLens = onLens,
        )
        return
    }
    val resting = style.glassOptics()
    fun opticsFor(l: LoupePayload) = resting.copy(
        thickness = l.thickness?.toFloat() ?: resting.thickness,
        ior = l.ior?.toFloat() ?: resting.ior,
        dispersion = l.dispersion?.toFloat() ?: resting.dispersion,
        lift = (l.lift ?: 0.0).toFloat(),
    )
    val staticOptics = opticsFor(loupe)
    val staticAnchor = loupe.anchor?.let { Offset(it.x.toFloat(), it.y.toFloat()) }
    // Lift drives size and zoom unless the author pinned them. The document model owns the glass
    // defaults so change builds can hand over between lift-driven and explicit values smoothly.
    val staticLensWidth = loupe.resolvedSize.toStageDp(density)
    GlassLens(
        recording = recording,
        targetBox = targetBox,
        progress = progress,
        anchorInStage = {
            val l = loupeProvider?.invoke()
            if (l != null) l.anchor?.let { Offset(it.x.toFloat(), it.y.toFloat()) } else staticAnchor
        },
        anchorShare = { (loupeProvider?.invoke() ?: loupe).anchorShare.toFloat() },
        lensWidth = {
            val l = loupeProvider?.invoke()
            l?.resolvedSize?.toStageDp(density) ?: staticLensWidth
        },
        shape = {
            val l = loupeProvider?.invoke() ?: loupe
            if (l.shape == LoupeShapes.ROUNDED_RECT) GlassLoupeShape.RoundedRect else GlassLoupeShape.Circle
        },
        aspectRatio = { (loupeProvider?.invoke() ?: loupe).aspectRatio?.toFloat() ?: style.glassAspectRatio },
        cornerRadius = { ((loupeProvider?.invoke() ?: loupe).cornerRadius ?: LoupeGlass.DEFAULT_CORNER_RADIUS).toStageDp(density) },
        zoom = { (loupeProvider?.invoke() ?: loupe).resolvedZoom.toFloat() },
        maxZoom = { (loupeProvider?.invoke() ?: loupe).resolvedMaxZoom.toFloat() },
        bitmapRegistry = bitmapRegistry.takeIf { loupe.redrawsBitmaps },
        lensBackgroundColor = lensBgProvider ?: { lensBg },
        optics = {
            val l = loupeProvider?.invoke()
            if (l != null) opticsFor(l) else staticOptics
        },
        emergence = emergence,
        targetMotion = targetMotion,
        onLens = onLens,
    )
}

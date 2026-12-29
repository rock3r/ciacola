package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.bnorm.storyboard.easel.LocalExportBlursMotion
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DecomposedTransform
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.LiveMotionBlur
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.isWidthlessTextBox
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.effects.v2.LayerState
import kotlin.math.hypot
import kotlin.math.max

/** How long the shutter is open on this mount, in milliseconds. 0 means that nothing gets a motion blur. */
internal val LocalLiveMotionBlurMs = compositionLocalOf { 0f }

/**
 * The shutter time for a mount of [document]. The blur belongs to the deck, so the show, the Studio
 * stage, a captured moment and a normal video all have it. These do not:
 * - reduced motion;
 * - thumbnails and other still pictures, and a mount that turns it off ([DocumentRenderConfig.liveMotionBlur]);
 * - a video export that blurs by drawing each frame several times: the blur would be there twice.
 */
@Composable
internal fun liveMotionBlurMs(
    document: DeckDocument,
    session: RenderSession,
    config: DocumentRenderConfig,
    reducedMotion: Boolean,
    isAnimatedMount: Boolean,
): Float {
    val exportBlurs = LocalExportBlursMotion.current
    val isOn = config.liveMotionBlur && isAnimatedMount && !reducedMotion && !exportBlurs && session.purpose != RenderPurpose.Still
    return if (isOn) LiveMotionBlur.shutterMs(document) else 0f
}

/** Says how much an element or a slide is blurred now. It must be equal to another one that says the same. */
internal interface MotionSmearSource {
    /**
     * True when the answer also comes from measured places that are not snapshot state. It is then asked
     * for at every draw.
     */
    val readsPlaces: Boolean get() = false

    /** The blur of content that is laid out at [size]. It reads the clock, so call it while drawing. */
    fun smearOf(size: Size): MotionSmear?
}

/**
 * Blurs the content along the way that [source] gives. Without a blur, the content is drawn as if this
 * modifier was not there: no layer and no effect. Put it outside the graphics layer that moves the content.
 */
internal expect fun Modifier.liveMotionBlur(source: MotionSmearSource): Modifier

/** Blurs an element while its own builds move it in its container. A container that moves blurs all that is in it, once. */
internal fun Modifier.nodeMotionBlur(
    desc: StructuralNodeDescriptor,
    evalCache: NodeEvalCache?,
    shutterMs: Float,
    overflow: NodeVisualOverflow,
): Modifier {
    if (shutterMs <= 0f || evalCache == null || !desc.isAnimatedOnSegment || desc.isGhostChild) return this
    if (containsLoupe(desc.rawNode)) return this
    return liveMotionBlur(NodeSmearSource(evalCache, desc.rawNode, desc.settledNode, shutterMs / 2, overflow))
}

private data class NodeSmearSource(
    val cache: NodeEvalCache,
    val rawNode: NodeSpec,
    val settledNode: NodeSpec,
    val halfMs: Float,
    val overflow: NodeVisualOverflow,
) : MotionSmearSource {
    private val hasKnownBounds = staysInFrame(rawNode) && staysInFrame(settledNode) && !changesChildren(rawNode)

    override fun smearOf(size: Size): MotionSmear? {
        val now = cache.evaluate()
        // A reveal slides out from behind an edge that stands still. A blur would make that edge soft.
        if (now.isEffectivelyHidden || now.layerState.clip.restBounds != null) return null
        val stack = cache.stackPlaces
        val corners = now.cornersInParent(size, cache.placedByFrame, stack)
        val smear = MotionSmear.of(
            before = cache.evaluateNear(-halfMs).cornersInParent(size, cache.placedByFrame, stack),
            now = corners,
            after = cache.evaluateNear(halfMs).cornersInParent(size, cache.placedByFrame, stack),
            lengthOnStage = cache::lengthOnStage,
        ) ?: return null
        if (!hasKnownBounds || now.layerState.repeat != null) return smear
        // The element is laid out at whole pixels, and its layer adds the rest.
        val laidOut = now.placeInParent(size, cache.placedByFrame, stack)
        val box = corners.cornerBox().translate(
            translateX = now.placeFraction.x - (laidOut?.x ?: 0.0).toFloat(),
            translateY = now.placeFraction.y - (laidOut?.y ?: 0.0).toFloat(),
        )
        return smear.copy(bounds = box.grownFor(corners, size, overflow, now.layerState.blurRadiusPx))
    }
}

/** Blurs an element while a Magic Move takes it to its place on the next slide. */
internal fun Modifier.travelMotionBlur(source: TravelSmearSource?): Modifier = if (source == null) this else liveMotionBlur(source)

internal data class TravelSmearSource(
    val fromNode: NodeSpec,
    val toNode: NodeSpec,
    val halfMs: Float,
    val overflow: NodeVisualOverflow,
    /** What the element can draw past [overflow] only during the move. */
    val growthPx: () -> Float,
    val travel: (offsetMs: Float) -> TravelPlace,
) : MotionSmearSource {
    private val hasKnownBounds = staysInFrame(fromNode) && staysInFrame(toNode)

    override val readsPlaces: Boolean get() = true

    override fun smearOf(size: Size): MotionSmear? {
        val corners = travel(0f).corners(size)
        val smear = MotionSmear.of(before = travel(-halfMs).corners(size), now = corners, after = travel(halfMs).corners(size)) ?: return null
        return if (hasKnownBounds) smear.copy(bounds = corners.cornerBox().grownFor(corners, size, overflow, blurPx = 0f, morePx = growthPx())) else smear
    }
}

/** Where a Magic Move draws an element on the stage. A size is `null` when only the layout knows it. */
internal class TravelPlace(val transform: DecomposedTransform, val dx: Float, val dy: Float, val width: Float?, val height: Float?) {
    fun corners(measured: Size): DoubleArray = transform.cornersOf(Size(width ?: measured.width, height ?: measured.height), dx, dy)
}

/** Blurs a whole slide while a transition such as `push` moves it. */
internal fun Modifier.slideMotionBlur(
    crossCtx: ActiveCrossSlideContext,
    clockProvider: () -> DeckClock,
    stageSize: Size,
    outgoing: Boolean,
    shutterMs: Float,
): Modifier =
    if (shutterMs <= 0f) this else liveMotionBlur(SlideSmearSource(crossCtx, clockProvider, stageSize, outgoing, shutterMs / 2))

private data class SlideSmearSource(
    val crossCtx: ActiveCrossSlideContext,
    val clockProvider: () -> DeckClock,
    val stageSize: Size,
    val outgoing: Boolean,
    val halfMs: Float,
) : MotionSmearSource {
    override fun smearOf(size: Size): MotionSmear? {
        val clock = clockProvider()
        fun layerAt(offsetMs: Float): LayerState =
            crossCtx.composeAt(clock.near(offsetMs), stageSize).let { if (outgoing) it.slideA.layer else it.slideB.layer }
        return slideSmear(before = layerAt(-halfMs), now = layerAt(0f), after = layerAt(halfMs), size = size)
    }
}

/** How far around the frame the blur looks for more of the element: a glow, a soft edge, text that is a little too tall. */
private const val BOUNDS_MARGIN_PX = 64f

private fun Rect.grownFor(corners: DoubleArray, size: Size, overflow: NodeVisualOverflow, blurPx: Float, morePx: Float = 0f): Rect {
    // The overflow is in the element's own pixels. It grows with the element.
    val width = hypot(corners[2] - corners[0], corners[3] - corners[1]).toFloat()
    val height = hypot(corners[6] - corners[0], corners[7] - corners[1]).toFloat()
    val scale = max(1f, max(width / max(size.width, 1f), height / max(size.height, 1f)))
    return inflate(BOUNDS_MARGIN_PX + (overflow.reachPx + morePx + blurPx * 3) * scale)
}

/** A `change` that gives a container other children can put them anywhere. */
private fun changesChildren(node: NodeSpec): Boolean = node.children.isNotEmpty() &&
    node.builds.any { build -> build is Build.Change && CONTAINER_KEYS.any { it in build.set } }

private val CONTAINER_KEYS = listOf(NodeKind.Stack, NodeKind.Row, NodeKind.Column).map { it.payloadKey }

/**
 * Whether all that [node] draws is in its frame or close to it. `false` also means "not known": the blur
 * then takes the whole stage, which costs more but never cuts anything off.
 */
internal fun staysInFrame(node: NodeSpec): Boolean = when {
    containsRepeater(node) -> false
    else -> when (node.kind) {
        NodeKind.Text, NodeKind.Code, NodeKind.Shape, NodeKind.Image, NodeKind.Chart, NodeKind.Table, NodeKind.Zoom -> true
        NodeKind.Stack -> node.children.all { staysInFrame(it) && isInside(it, node) }
        NodeKind.Row -> node.children.all { staysInFrame(it) && isInside(it, node) } && childrenFit(node) { it.frame?.w }
        NodeKind.Column -> node.children.all { staysInFrame(it) && isInside(it, node) } && childrenFit(node) { it.layoutFrameHeight }
        else -> false
    }
}

private fun isInside(child: NodeSpec, container: NodeSpec): Boolean {
    val moves = child.builds.isNotEmpty() || child.rotation != 0.0 ||
        (child.offset?.x ?: 0.0) != 0.0 || (child.offset?.y ?: 0.0) != 0.0 ||
        (child.scale?.scaleX ?: 1.0) != 1.0 || (child.scale?.scaleY ?: 1.0) != 1.0
    if (moves || child.isWidthlessTextBox) return false
    val w = child.frame?.w
    val h = child.layoutFrameHeight
    val position = child.frame.explicitPosition.takeIf { container.kind == NodeKind.Stack }
    // The container gives a child without a size and a place no more room than it has.
    if (position == null && w == null && h == null) return true
    val outerW = container.frame?.w ?: return false
    val outerH = container.layoutFrameHeight ?: return false
    if (position == null) return (w ?: 0.0) <= outerW && (h ?: 0.0) <= outerH
    return w != null && h != null && position.x >= 0 && position.y >= 0 && position.x + w <= outerW && position.y + h <= outerH
}

private fun childrenFit(container: NodeSpec, lengthOf: (NodeSpec) -> Double?): Boolean {
    val known = container.children.mapNotNull(lengthOf)
    if (known.isEmpty()) return true
    val gaps = ((container.row ?: container.column)?.gap ?: 0.0) * (container.children.size - 1)
    return known.sum() + gaps <= (lengthOf(container) ?: return false)
}

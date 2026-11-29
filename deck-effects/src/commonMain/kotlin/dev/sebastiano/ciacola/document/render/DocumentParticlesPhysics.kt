package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.ParticlesPhysicsMapping
import dev.sebastiano.ciacola.document.PhysicsBodyShapes
import dev.sebastiano.ciacola.document.PhysicsBodySpec
import dev.sebastiano.ciacola.document.PhysicsMapping
import dev.sebastiano.ciacola.sim.BodyDef
import dev.sebastiano.ciacola.sim.RigidState
import dev.sebastiano.ciacola.sim.SimTime

/**
 * Pieces of a `text` physics body, in reading order. [boxes] holds `centreX, centreY, w, h`
 * quadruples in particles-node units; [outlines] holds each piece's glyph outline (a platform path)
 * centred on its box; [colors] holds each piece's ARGB text colour.
 */
internal class PhysicsTextPieces(val boxes: FloatArray, val outlines: List<Any>, val colors: IntArray) {
    init {
        require(boxes.size == outlines.size * 4 && colors.size == outlines.size)
    }
}

/**
 * A body's resolved collision look: [colors] (one per collision number, in turn, or `null` to keep
 * the colour), the colour it fades to ([thenColor], or `null` for the body's own, so transparent is a valid
 * target), [opacity] (NaN to keep it) and [fadeSteps] (simulation steps to fade back, 0 to keep the change).
 */
internal class HitLook(val colors: IntArray?, val thenColor: Int?, val opacity: Float, val fadeSteps: Float)

/**
 * How each rigid body is drawn: [colors] is the ARGB fill (0 for an invisible collider), [outlines]
 * the platform path to fill (set for text pieces up front and for polygons on first draw), and
 * [hitLooks] each body's collision look.
 */
internal class PhysicsVisuals(
    val mapping: PhysicsMapping,
    val colors: IntArray,
    val outlines: Array<Any?>,
    val hitLooks: Array<HitLook?> = arrayOfNulls(colors.size),
) {
    val bodies: List<BodyDef> get() = mapping.world.bodies

    /** Body [i]'s ARGB colour in [state], after its collision look. */
    fun colorOf(i: Int, state: RigidState): Int {
        val base = colors[i]
        val look = hitLooks[i] ?: return base
        val at = state.eventStep[i]
        if (at < 0) return base
        val fade = if (look.fadeSteps > 0f) ((state.steps - at) / look.fadeSteps).coerceIn(0f, 1f) else 0f
        var hit = look.colors?.let { it[state.eventIndex[i] % it.size] } ?: base
        if (fade > 0f) hit = lerpArgb(hit, look.thenColor ?: base, fade)
        if (!look.opacity.isNaN()) {
            val target = if (fade > 0f) look.opacity + (1f - look.opacity) * fade else look.opacity
            val a = ((hit ushr 24) * target).toInt().coerceIn(0, 255)
            hit = (hit and 0x00FFFFFF) or (a shl 24)
        }
        return hit
    }
}

internal fun lerpArgb(from: Int, to: Int, t: Float): Int {
    fun ch(shift: Int): Int {
        val a = (from ushr shift) and 0xFF
        val b = (to ushr shift) and 0xFF
        return (a + (b - a) * t + 0.5f).toInt().coerceIn(0, 255) shl shift
    }
    return ch(24) or ch(16) or ch(8) or ch(0)
}

/**
 * Splits [spec]'s text node into pieces laid out exactly as the text node draws them, or `null` when
 * the text cannot be laid out. [fontFamilyResolver] is the composition's `FontFamily.Resolver`.
 */
internal expect fun physicsTextPieces(
    spec: PhysicsBodySpec,
    particlesNode: NodeSpec,
    ctx: DocumentNodeRenderContext,
    fontFamilyResolver: Any?,
): PhysicsTextPieces?

/** Draws every visible body of [bodies] at [scale] pixels per node unit. */
internal expect fun DrawScope.drawPhysicsBodies(bodies: RigidState, visuals: PhysicsVisuals, scale: Float)

/** Maps [payload]'s `physics` block and resolves how each body is drawn; `null` without one. */
internal fun resolvePhysics(
    payload: ParticlesPayload,
    particlesNode: NodeSpec,
    slideNodes: List<NodeSpec>,
    frameW: Float,
    frameH: Float,
    colorResolver: DocumentColorResolver,
    textPieces: (PhysicsBodySpec) -> PhysicsTextPieces?,
): PhysicsVisuals? {
    val physics = payload.physics ?: return null
    val pieces = HashMap<String, PhysicsTextPieces?>()
    fun piecesOf(spec: PhysicsBodySpec) = pieces.getOrPut(spec.id) { textPieces(spec) }
    // Colliders are placed in slide coordinates, so a node in another container still lines up.
    val (originX, originY) = slideOrigin(slideNodes, particlesNode.id)
        ?: ((particlesNode.frame?.x ?: 0.0) to (particlesNode.frame?.y ?: 0.0))
    val nodeBoxes = { spec: PhysicsBodySpec ->
        val id = spec.node
        val f = id?.let { findSlideNode(slideNodes, it) }?.frame
        val at = id?.let { slideOrigin(slideNodes, it) }
        val w = f?.w
        val h = f?.h
        if (f?.x == null || f.y == null || at == null || w == null || h == null) {
            null
        } else {
            floatArrayOf((at.first + w / 2 - originX).toFloat(), (at.second + h / 2 - originY).toFloat(), w.toFloat(), h.toFloat())
        }
    }
    val mapping = ParticlesPhysicsMapping.map(physics, payload.seed, frameW, frameH, { spec -> piecesOf(spec)?.boxes }, nodeBoxes)
    val n = mapping.specOf.size
    val colors = IntArray(n)
    val outlines = arrayOfNulls<Any>(n)
    val hitLooks = arrayOfNulls<HitLook>(n)
    fun argb(token: String?) = token?.let { colorResolver.resolveOrNull(it)?.toArgb() }
    for (i in 0 until n) {
        val spec = physics.bodies[mapping.specOf[i]]
        val piece = mapping.pieceOf[i]
        spec.onCollision?.let { e ->
            val palette = e.colors?.mapNotNull { argb(it) }?.takeIf { it.isNotEmpty() } ?: argb(e.color)?.let { listOf(it) }
            hitLooks[i] = HitLook(
                colors = palette?.toIntArray(),
                thenColor = argb(e.thenColor),
                opacity = e.opacity?.toFloat()?.coerceIn(0f, 1f) ?: Float.NaN,
                fadeSteps = (e.fadeMs ?: 0).coerceAtLeast(0) * SimTime.STEP_HZ / 1000f,
            )
        }
        if (spec.shape == PhysicsBodyShapes.TEXT) {
            val text = piecesOf(spec) ?: continue
            if (piece !in text.outlines.indices) continue
            outlines[i] = text.outlines[piece]
            colors[i] = spec.fill?.let { colorResolver.resolveOrNull(it)?.toArgb() } ?: text.colors[piece]
        } else {
            colors[i] = spec.fill?.let { colorResolver.resolveOrNull(it)?.toArgb() } ?: 0
        }
    }
    return PhysicsVisuals(mapping, colors, outlines, hitLooks)
}

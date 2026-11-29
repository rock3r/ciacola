package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.sim.BodyDef
import dev.sebastiano.ciacola.sim.BodyShape
import dev.sebastiano.ciacola.sim.GroundMode
import dev.sebastiano.ciacola.sim.HitEvent
import dev.sebastiano.ciacola.sim.JointDef
import dev.sebastiano.ciacola.sim.RigidWorldConfig
import dev.sebastiano.ciacola.sim.SimRandom
import dev.sebastiano.ciacola.sim.SvgPolyline

/**
 * A [ParticlePhysics] block resolved into a [RigidWorldConfig].
 *
 * @property ranges body indices of each body spec (a `text` spec owns one body per piece).
 * @property specOf the spec index each body came from.
 * @property pieceOf the piece index of each body within its spec (0 for single bodies).
 */
class PhysicsMapping(
    val world: RigidWorldConfig,
    val ranges: Map<String, IntRange>,
    val specOf: IntArray,
    val pieceOf: IntArray,
)

/** Resolves `physics` blocks onto the rigid-body solver. */
object ParticlesPhysicsMapping {
    /** Scale of `velocityVariance`: a variance of 1 varies each axis by up to ± this many units/s. */
    const val VELOCITY_VARIANCE_SCALE: Float = 200f

    /**
     * Maps [physics] for a node of [frameW] × [frameH] units. [textPieces] returns a `text` body's
     * piece boxes as `centreX, centreY, w, h` quadruples in node units (empty or `null` when the
     * text cannot be laid out). [nodeBoxes] returns a `node` body's frame as `centreX, centreY, w, h`
     * in node units, or `null` when the node has no frame.
     */
    fun map(
        physics: ParticlePhysics,
        seed: Int,
        frameW: Float,
        frameH: Float,
        textPieces: (PhysicsBodySpec) -> FloatArray? = { null },
        nodeBoxes: (PhysicsBodySpec) -> FloatArray? = { null },
    ): PhysicsMapping {
        val bodies = ArrayList<BodyDef>()
        val specOf = ArrayList<Int>()
        val pieceOf = ArrayList<Int>()
        val ranges = LinkedHashMap<String, IntRange>()
        for ((si, spec) in physics.bodies.withIndex()) {
            val start = bodies.size
            val defs = bodiesOf(spec, si, seed, frameW, frameH, textPieces, nodeBoxes)
            defs.forEachIndexed { k, def ->
                bodies += def
                specOf += si
                pieceOf += k
            }
            ranges[spec.id] = start until bodies.size
        }
        val joints = physics.constraints.mapNotNull { joint(it, ranges, bodies) }
        val world = RigidWorldConfig(
            bodies = bodies,
            joints = joints,
            ground = when (physics.ground) {
                PhysicsGroundModes.BOTTOM -> GroundMode.Bottom
                PhysicsGroundModes.EDGES -> GroundMode.Edges
                else -> GroundMode.Off
            },
            width = frameW,
            height = frameH,
            groundFriction = physics.groundFriction.toFloat().coerceAtLeast(0f),
            groundRestitution = physics.groundBounce.toFloat().coerceIn(0f, 1f),
            velocityIterations = physics.iterations.coerceIn(1, 50),
        )
        return PhysicsMapping(world, ranges, specOf.toIntArray(), pieceOf.toIntArray())
    }

    private fun bodiesOf(
        spec: PhysicsBodySpec,
        specIndex: Int,
        seed: Int,
        frameW: Float,
        frameH: Float,
        textPieces: (PhysicsBodySpec) -> FloatArray?,
        nodeBoxes: (PhysicsBodySpec) -> FloatArray?,
    ): List<BodyDef> {
        val cx = spec.at?.x?.toFloat() ?: (frameW / 2f)
        val cy = spec.at?.y?.toFloat() ?: (frameH / 2f)
        fun def(shape: BodyShape, x: Float, y: Float, piece: Int, dynamic: Boolean = spec.dynamic): BodyDef {
            val variance = spec.velocityVariance.toFloat().coerceAtLeast(0f) * VELOCITY_VARIANCE_SCALE
            val stream = 0x5000 + specIndex
            return BodyDef(
                shape = shape,
                dynamic = dynamic,
                x = x,
                y = y,
                angleDeg = spec.angle.toFloat(),
                vx = (spec.velocity?.x ?: 0.0).toFloat() + SimRandom.signed(seed, stream, piece, 1) * variance,
                vy = (spec.velocity?.y ?: 0.0).toFloat() + SimRandom.signed(seed, stream, piece, 2) * variance,
                spinDegPerSec = spec.spin.toFloat() + SimRandom.signed(seed, stream, piece, 3) * spec.spinVariance.toFloat(),
                density = spec.density.toFloat().coerceAtLeast(1e-4f),
                friction = spec.friction.toFloat().coerceAtLeast(0f),
                restitution = spec.bounce.toFloat().coerceIn(0f, 1f),
                linearDamping = spec.linearDamping.toFloat().coerceAtLeast(0f),
                angularDamping = spec.angularDamping.toFloat().coerceAtLeast(0f),
                maxSpeed = spec.maxSpeed?.toFloat() ?: Float.POSITIVE_INFINITY,
                category = 1 shl ((spec.group ?: 1).coerceIn(1, 31) - 1),
                mask = spec.collidesWith?.fold(0) { m, g -> m or (1 shl (g.coerceIn(1, 31) - 1)) } ?: -1,
                held = spec.held && dynamic,
                onHit = spec.onCollision?.let { e ->
                    HitEvent(
                        collisions = e.collisions?.toSet(),
                        impulseX = (e.impulse?.x ?: 0.0).toFloat(),
                        impulseY = (e.impulse?.y ?: 0.0).toFloat(),
                        bounceFactor = e.bounceFactor.toFloat(),
                        spinDegPerSec = e.spin.toFloat(),
                    )
                },
            )
        }
        return when (spec.shape) {
            PhysicsBodyShapes.CIRCLE -> listOf(def(BodyShape.Circle((spec.radius ?: 20.0).toFloat().coerceAtLeast(0.5f)), cx, cy, 0))
            PhysicsBodyShapes.POLYGON -> {
                val pts = spec.points.orEmpty()
                if (pts.size < 3) return emptyList()
                val xs = FloatArray(pts.size) { pts[it].x.toFloat() }
                val ys = FloatArray(pts.size) { pts[it].y.toFloat() }
                val (ox, oy) = BodyShape.Polygon.centreOnCentroid(xs, ys)
                listOf(def(BodyShape.Polygon(xs, ys), cx + ox, cy + oy, 0))
            }
            PhysicsBodyShapes.PATH -> {
                val line = spec.path?.let { SvgPolyline.flatten(it) } ?: return emptyList()
                val p = line.points
                val out = ArrayList<BodyDef>()
                for (i in 1 until p.size / 2) {
                    if (i in line.contourStarts) continue
                    val ax = p[i * 2 - 2]
                    val ay = p[i * 2 - 1]
                    val bx = p[i * 2]
                    val by = p[i * 2 + 1]
                    if ((bx - ax) * (bx - ax) + (by - ay) * (by - ay) < 1e-6f) continue
                    // Each segment is a static body centred on its midpoint.
                    val mx = (ax + bx) / 2f
                    val my = (ay + by) / 2f
                    out += def(BodyShape.Polygon.segment(ax - mx, ay - my, bx - mx, by - my), mx, my, out.size, dynamic = false)
                }
                out
            }
            PhysicsBodyShapes.TEXT -> {
                val boxes = textPieces(spec) ?: return emptyList()
                (0 until boxes.size / 4).mapNotNull { k ->
                    val w = boxes[k * 4 + 2]
                    val h = boxes[k * 4 + 3]
                    if (w <= 0f || h <= 0f) null else def(BodyShape.Polygon.box(w, h), boxes[k * 4], boxes[k * 4 + 1], k)
                }
            }
            PhysicsBodyShapes.NODE -> {
                val box = nodeBoxes(spec)?.takeIf { it.size >= 4 && it[2] > 0f && it[3] > 0f } ?: return emptyList()
                // A node collider stays where the node is drawn, so it is always static.
                listOf(def(BodyShape.Polygon.box(box[2], box[3]), box[0], box[1], 0, dynamic = false))
            }
            else -> listOf(
                def(
                    BodyShape.Polygon.box((spec.w ?: 40.0).toFloat().coerceAtLeast(0.5f), (spec.h ?: 40.0).toFloat().coerceAtLeast(0.5f)),
                    cx,
                    cy,
                    0,
                ),
            )
        }
    }

    private fun joint(spec: PhysicsConstraintSpec, ranges: Map<String, IntRange>, bodies: List<BodyDef>): JointDef? {
        val a = ranges[spec.body]?.takeIf { !it.isEmpty() }?.first ?: return null
        val ax = (spec.anchor?.x ?: 0.0).toFloat()
        val ay = (spec.anchor?.y ?: 0.0).toFloat()
        return when (spec.kind) {
            "pin" -> JointDef.Pin(a, ax, ay)
            "distance" -> {
                val to = spec.to
                if (to == null) {
                    val p = spec.toAnchor ?: return null
                    JointDef.Distance(a, -1, ax, ay, p.x.toFloat(), p.y.toFloat())
                } else {
                    val b = ranges[to]?.takeIf { !it.isEmpty() }?.first ?: return null
                    if (b == a || bodies.isEmpty()) return null
                    JointDef.Distance(a, b, ax, ay, (spec.toAnchor?.x ?: 0.0).toFloat(), (spec.toAnchor?.y ?: 0.0).toFloat())
                }
            }
            else -> null
        }
    }
}

package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A particle system: one or more emitters spawning particles that move under gravity, drag and
 * fields, drawn in one batch. Modelled on Cavalry's Particle Shape (system attributes Seed,
 * Lifespan, Gravity, Drag Force, Mass, Start Frame) with our own emitter and look attributes,
 * which Cavalry does not document.
 *
 * Coordinates are in the node's local slide units (origin at the node frame's top left); angles
 * are in degrees with 0 pointing right and 90 pointing down; times are in milliseconds.
 *
 * The simulation is deterministic: the same slide and beat show the same particles in show mode,
 * previews, stills, PDF and MP4 export. See `docs/DECK-SCHEMA.md` for the beat timing rules.
 */
@Immutable
@Serializable
data class ParticlesPayload(
    val seed: Int = 1,
    /** Hard cap on live particles; new ones are dropped while it is reached. */
    val maxParticles: Int = ParticlesDefaults.MAX_PARTICLES,
    /** Default particle lifespan, varied by ± [lifespanVariance] (a fraction). */
    val lifespanMs: Int = ParticlesDefaults.LIFESPAN_MS,
    val lifespanVariance: Double = 0.0,
    val gravity: ParticleGravity? = null,
    /** Cavalry's Drag Force: per-second velocity decay, divided by [mass]. */
    val drag: Double = 0.0,
    /** Higher mass accelerates more slowly under drag and fields (gravity is unaffected). */
    val mass: Double = 1.0,
    /**
     * Pre-warm: simulation already run when the node appears, so a system can appear warm
     * (Cavalry's Start Frame). With 0 the system appears empty and starts emitting then. Clamped
     * to [ParticlesDefaults.MAX_PRE_ROLL_MS].
     */
    val preRollMs: Int = 0,
    /** Canonical length of a beat for jumps, stills and Timeline scrubbing. */
    val beatMs: Int? = null,
    /** How far into a beat stills, PDF and reduced motion sample the simulation. */
    val stillMs: Int? = null,
    /** Clip particles to the node frame. */
    val clip: Boolean = false,
    val look: ParticleLook = ParticleLook(),
    val emitters: List<ParticleEmitterSpec> = emptyList(),
    /** Stacked fields, applied in order after gravity every step. */
    val fields: List<ParticleFieldSpec> = emptyList(),
    /** Rigid bodies (Forge Dynamics) sharing this system's gravity and clock. */
    val physics: ParticlePhysics? = null,
)

/** Gravity as a Cavalry-style strength (slide units per second²) and direction (degrees, 90 = down). */
@Immutable
@Serializable
data class ParticleGravity(
    val strength: Double = 0.0,
    val direction: Double = 90.0,
)

/**
 * One emitter.
 *
 * Shapes: `point` (at [at]), `line` (from [at] to [to]), `rect` and `ellipse` (centred on [at], [w] ×
 * [h]; inside, or on the outline with [edge]), and `path` (along the SVG [path] in node units).
 * [at] defaults to the node frame's centre.
 */
@Immutable
@Serializable
data class ParticleEmitterSpec(
    val id: String,
    val shape: String = ParticleEmitterShapes.POINT,
    val at: Vec2? = null,
    val to: Vec2? = null,
    val w: Double? = null,
    val h: Double? = null,
    val path: String? = null,
    val edge: Boolean = false,
    /** Particles per second while the emitter is on. */
    val rate: Double = 0.0,
    /** Whether the emitter is on when the slide appears; `sim` builds switch it later. */
    val active: Boolean = true,
    /** Initial speed in slide units per second, varied by ± [speedVariance] (a fraction). */
    val speed: Double = 100.0,
    val speedVariance: Double = 0.0,
    val direction: Double = -90.0,
    /** Full width of the emission cone in degrees. */
    val spread: Double = 0.0,
    /** Emit away from the shape's centre instead of along [direction]. */
    val radial: Boolean = false,
    /** Overrides the system [ParticlesPayload.lifespanMs] for this emitter. */
    val lifespanMs: Int? = null,
    /** Particle size in slide units, varied by ± [sizeVariance] (a fraction). */
    val size: Double = ParticlesDefaults.PARTICLE_SIZE,
    val sizeVariance: Double = 0.0,
    /** Colours (theme tokens or literals); each particle picks one. Defaults to the slide accent. */
    val colors: List<String> = emptyList(),
    val rotation: Double = 0.0,
    val rotationVariance: Double = 0.0,
    /** Spin in degrees per second, varied by ± [spinVariance]. */
    val spin: Double = 0.0,
    val spinVariance: Double = 0.0,
)

/**
 * One field acting on the particles (Cavalry's stacked particle modifiers and Forge fields). Each
 * kind reads only its own attributes; see `docs/DECK-SCHEMA.md` for the kinds and their defaults.
 * [strength] multiplies the field and is what `sim` `strength` builds animate.
 */
@Immutable
@Serializable
data class ParticleFieldSpec(
    val id: String,
    /** One of [ParticleFieldKinds]. */
    val kind: String,
    val strength: Double = 1.0,
    /** Emitter ids the field acts on (all when omitted). */
    val affects: List<String>? = null,
    val falloff: ParticleFalloff? = null,
    /** Centre of an `attractor` or `vortex` (default: the frame centre). */
    val at: Vec2? = null,
    /** `direction`: degrees, 0 = right, 90 = down. */
    val direction: Double? = null,
    /** Push in units/s² (`direction`, `turbulence`), or per unit of distance (`attractor`, `goal`). */
    val force: Double? = null,
    val rotationalForce: Double? = null,
    val drag: Double? = null,
    val minSpeed: Double? = null,
    val maxSpeed: Double? = null,
    /** `turbulence`: eddy size in units. */
    val scale: Double? = null,
    /** `turbulence`: how fast the pattern changes, in noise cells per second. */
    val evolution: Double? = null,
    val radius: Double? = null,
    val spiral: Double? = null,
    val centripetal: Double? = null,
    val angular: Double? = null,
    val clockwise: Boolean? = null,
    /** `path`: SVG path data in node units. */
    val path: String? = null,
    val capture: Double? = null,
    val flow: Double? = null,
    val captureMargin: Double? = null,
    val flowMargin: Double? = null,
    val flowVariance: Double? = null,
    val damping: Double? = null,
    /** `goal`: id of a `text` node on the same slide whose letters the particles fill. */
    val target: String? = null,
    /** `goal`: explicit target points in node units. */
    val points: List<Vec2>? = null,
    /** `goal` on text: distance between target points inside the letters, in slide units. */
    val spacing: Double? = null,
)

/** Field falloff: full strength at [at] (default: the field's centre), none at [radius]. */
@Immutable
@Serializable
data class ParticleFalloff(
    val radius: Double,
    val at: Vec2? = null,
    val curve: Curve? = null,
)

/**
 * Rigid-body physics for a particles node (after Cavalry's Forge Dynamics): ground walls, bodies
 * and constraints. Bodies fall under the system's `gravity`.
 */
@Immutable
@Serializable
data class ParticlePhysics(
    /** One of [PhysicsGroundModes]: no walls, a floor at the frame's bottom, or all four edges. */
    val ground: String = PhysicsGroundModes.OFF,
    val groundFriction: Double = 0.6,
    val groundBounce: Double = 0.1,
    /** Solver velocity iterations (Forge's Velocity Iterations). */
    val iterations: Int = 8,
    /** Whether particles bounce off bodies and walls. */
    val particlesCollide: Boolean = false,
    val particleBounce: Double = 0.3,
    val particleFriction: Double = 0.1,
    val bodies: List<PhysicsBodySpec> = emptyList(),
    val constraints: List<PhysicsConstraintSpec> = emptyList(),
)

/**
 * A rigid body, or with `shape: "text"` one body per piece of a text node (Forge's Level Mode).
 * Positions are node units; `at` is the body's centre.
 */
@Immutable
@Serializable
data class PhysicsBodySpec(
    val id: String,
    /** One of [PhysicsBodyShapes]. */
    val shape: String = PhysicsBodyShapes.BOX,
    val at: Vec2? = null,
    val w: Double? = null,
    val h: Double? = null,
    val radius: Double? = null,
    /** `polygon`: convex outline relative to `at`. */
    val points: List<Vec2>? = null,
    /** `path`: SVG path data in node units; a static chain of segments. */
    val path: String? = null,
    /** `text`: the text node whose pieces become bodies. */
    val text: String? = null,
    /** `text`: `character` (default), `word` or `line`. */
    val by: String? = null,
    /**
     * `text`: keeps only the part of each piece inside this rectangle, in the text node's own units
     * (origin at its frame's top left). Omitted sides are unbounded, but a `w` or `h` without its
     * `x` or `y` starts at 0. Pieces left empty are dropped.
     */
    val crop: FrameSpec? = null,
    /** `node`: the top-level slide node whose frame becomes a static box collider. */
    val node: String? = null,
    val angle: Double = 0.0,
    val dynamic: Boolean = true,
    /** Held bodies wait in place until a `release` sim build. */
    val held: Boolean = false,
    val density: Double = 1.0,
    val friction: Double = 0.4,
    val bounce: Double = 0.1,
    val linearDamping: Double = 0.0,
    val angularDamping: Double = 0.0,
    val maxSpeed: Double? = null,
    /** Starting velocity in units/s, applied when the body is released (or at once). */
    val velocity: Vec2? = null,
    /** Starting spin in degrees per second. */
    val spin: Double = 0.0,
    /** Seeded per-piece variation of the starting velocity (a fraction of 200 units/s) and spin (± degrees/s). */
    val velocityVariance: Double = 0.0,
    val spinVariance: Double = 0.0,
    /** Collision group `1..31` (default 1). */
    val group: Int? = null,
    /** Groups this body collides with (default: all). */
    val collidesWith: List<Int>? = null,
    /** Colour the body is drawn in; without one, a non-text body is an invisible collider. */
    val fill: String? = null,
    /** What happens when the body starts touching another body or the ground. */
    val onCollision: PhysicsCollisionEvent? = null,
    /**
     * Another body this one is rigidly fixed to: it keeps its starting offset from that body, is drawn
     * with it, and takes no part in the simulation itself (no mass, no collisions).
     */
    val attachTo: String? = null,
)

/**
 * A body's collision event (Cavalry's Color, Visibility and Impulse Collision Events). Events come
 * from the simulation, so they replay identically with the same seed and settings.
 */
@Immutable
@Serializable
data class PhysicsCollisionEvent(
    /** Which of the body's collisions trigger the event (0 = the first); default every one. */
    val collisions: List<Int>? = null,
    /** Colour the body changes to. */
    val color: String? = null,
    /** Colours used in turn, one per collision number (overrides [color]). */
    val colors: List<String>? = null,
    /** Colour the change fades to instead of the body's own colour. */
    val thenColor: String? = null,
    /** Opacity the body changes to. */
    val opacity: Double? = null,
    /** Time for the change to fade back; without it the change stays. */
    val fadeMs: Int? = null,
    /** Velocity added on collision, units/s (y down). */
    val impulse: Vec2? = null,
    /** Extra velocity along the bounce, as a multiple of the velocity after the bounce. */
    val bounceFactor: Double = 0.0,
    /** Spin added on collision, degrees/s. */
    val spin: Double = 0.0,
)

/** A `pin` (holds a body's anchor where it starts) or a `distance` link to another body or point. */
@Immutable
@Serializable
data class PhysicsConstraintSpec(
    /** Name a `release` sim build targets to break this constraint (like a nail giving way). */
    val id: String? = null,
    /** `pin` or `distance`. */
    val kind: String,
    val body: String,
    /** `distance`: the other body (omit to link to the fixed point `toAnchor`). */
    val to: String? = null,
    /** Anchor in the body, relative to its centre (default: the centre). */
    val anchor: Vec2? = null,
    /** `distance`: anchor in [to] relative to its centre, or a node-space point without [to]. */
    val toAnchor: Vec2? = null,
)

object PhysicsGroundModes {
    const val OFF: String = "off"
    const val BOTTOM: String = "bottom"
    const val EDGES: String = "edges"
    val ALL: Set<String> = setOf(OFF, BOTTOM, EDGES)
}

object PhysicsBodyShapes {
    const val BOX: String = "box"
    const val CIRCLE: String = "circle"
    const val POLYGON: String = "polygon"
    const val PATH: String = "path"
    const val TEXT: String = "text"
    const val NODE: String = "node"
    val ALL: Set<String> = setOf(BOX, CIRCLE, POLYGON, PATH, TEXT, NODE)
}

/**
 * How particles are drawn, and how they change over their life (our take on Cavalry's Visual
 * modifier). Over-life channels use the motion channel model over the particle's life `0..1`;
 * [opacity] and [scale] multiply, [rotation] adds degrees.
 */
@Immutable
@Serializable
data class ParticleLook(
    /** `dot`, `square`, `glyph` (characters of [glyphs]) or `shape` (the SVG [path]). */
    val kind: String = ParticleLookKinds.DOT,
    /** `glyph` only: characters picked per particle. */
    val glyphs: String? = null,
    /** `glyph` only: declared deck font family. */
    val font: String? = null,
    /** `shape` only: SVG path data, scaled so its bounds fit the particle size. */
    val path: String? = null,
    /** `normal` or `add` (additive glow). */
    val blend: String = ParticleBlendModes.NORMAL,
    /** Rotate each particle to face its direction of travel. */
    val alignToVelocity: Boolean = false,
    val opacity: MotionChannelSpec? = null,
    val scale: MotionChannelSpec? = null,
    val rotation: MotionChannelSpec? = null,
    /** Colour over life; replaces the emitter colour when set. */
    val color: List<GradientStop>? = null,
)

@Serializable
enum class SimAction {
    @SerialName("start") Start,
    @SerialName("stop") Stop,
    @SerialName("burst") Burst,
    @SerialName("freeze") Freeze,
    @SerialName("resume") Resume,
    @SerialName("strength") Strength,
    @SerialName("release") Release,
}

object ParticleEmitterShapes {
    const val POINT: String = "point"
    const val LINE: String = "line"
    const val RECT: String = "rect"
    const val ELLIPSE: String = "ellipse"
    const val PATH: String = "path"
    val ALL: Set<String> = setOf(POINT, LINE, RECT, ELLIPSE, PATH)
}

object ParticleLookKinds {
    const val DOT: String = "dot"
    const val SQUARE: String = "square"
    const val GLYPH: String = "glyph"
    const val SHAPE: String = "shape"
    val ALL: Set<String> = setOf(DOT, SQUARE, GLYPH, SHAPE)
}

object ParticleFieldKinds {
    const val DIRECTION: String = "direction"
    const val DRAG: String = "drag"
    const val SPEED: String = "speed"
    const val TURBULENCE: String = "turbulence"
    const val ATTRACTOR: String = "attractor"
    const val VORTEX: String = "vortex"
    const val PATH: String = "path"
    const val GOAL: String = "goal"
    val ALL: Set<String> = setOf(DIRECTION, DRAG, SPEED, TURBULENCE, ATTRACTOR, VORTEX, PATH, GOAL)
}

object ParticleBlendModes {
    const val NORMAL: String = "normal"
    const val ADD: String = "add"
    val ALL: Set<String> = setOf(NORMAL, ADD)
}

object ParticlesDefaults {
    const val MAX_PARTICLES: Int = 2000

    /** Upper bound lint enforces on [ParticlesPayload.maxParticles] (the measured 60 fps budget). */
    const val PARTICLE_BUDGET: Int = 10_000
    const val LIFESPAN_MS: Int = 2000

    /**
     * Longest pre-warm ([ParticlesPayload.preRollMs]). The simulation runs it in fixed steps when the
     * system is built, so a cap keeps that from stalling a frame. Longer values are clamped.
     */
    const val MAX_PRE_ROLL_MS: Int = 10_000
    const val PARTICLE_SIZE: Double = 6.0
}

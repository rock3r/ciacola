package dev.sebastiano.ciacola.sim

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RigidWorldTest {
    private val g = 1500f

    private fun run(world: RigidWorld, seconds: Float, state: RigidState = world.initialState()): RigidState {
        repeat((seconds * SimTime.STEP_HZ).toInt()) { world.step(state, SimTime.DT, 0f, g) }
        return state
    }

    @Test
    fun aBoxFallsAndRestsOnTheGround() {
        val world = RigidWorld(
            RigidWorldConfig(
                bodies = listOf(BodyDef(BodyShape.Polygon.box(80f, 40f), x = 400f, y = 100f)),
                ground = GroundMode.Bottom,
                width = 800f,
                height = 600f,
            ),
        )
        val s = run(world, 3f)
        assertEquals(580f, s.y[0], 1.5f)
        assertEquals(400f, s.x[0], 0.5f)
        assertEquals(0f, s.angle[0], 1e-3f)
        assertTrue(abs(s.vy[0]) < 5f, "still moving: ${s.vy[0]}")
    }

    @Test
    fun aStackOfTenBoxesStaysUpAndIsDeterministic() {
        val boxes = (0 until 10).map { i -> BodyDef(BodyShape.Polygon.box(60f, 40f), x = 400f, y = 600f - 40f * i - 20f, friction = 0.6f) }
        fun world() = RigidWorld(RigidWorldConfig(bodies = boxes, ground = GroundMode.Bottom, width = 800f, height = 600f))
        val a = run(world(), 6f)
        val b = run(world(), 6f)
        assertEquals(a.contentHash(), b.contentHash())
        for (i in 0 until 10) {
            assertEquals(400f, a.x[i], 4f, "box $i drifted sideways")
            assertEquals(600f - 40f * i - 20f, a.y[i], 4f, "box $i sank or rose")
            assertEquals(0f, a.angle[i], 0.02f, "box $i tilted")
        }
    }

    @Test
    fun bouncyCirclesBounce() {
        val world = RigidWorld(
            RigidWorldConfig(
                bodies = listOf(BodyDef(BodyShape.Circle(20f), x = 100f, y = 100f, restitution = 0.8f)),
                ground = GroundMode.Bottom,
                width = 800f,
                height = 600f,
            ),
        )
        val s = world.initialState()
        var bounced = false
        var lowest = 0f
        repeat(SimTime.STEP_HZ * 2) {
            world.step(s, SimTime.DT, 0f, g)
            lowest = maxOf(lowest, s.y[0])
            if (s.vy[0] < -500f && lowest > 550f) bounced = true
        }
        assertTrue(bounced, "the ball never bounced back up")
        assertTrue(lowest < 584f, "the ball sank into the ground: $lowest")
    }

    @Test
    fun polygonsAndCirclesCollideWithEachOther() {
        val world = RigidWorld(
            RigidWorldConfig(
                bodies = listOf(
                    BodyDef(BodyShape.Polygon.box(200f, 20f), dynamic = false, x = 400f, y = 400f),
                    BodyDef(BodyShape.Circle(15f), x = 400f, y = 200f),
                    BodyDef(BodyShape.Polygon(floatArrayOf(0f, 30f, -30f), floatArrayOf(-30f, 20f, 20f)), x = 330f, y = 100f),
                ),
                width = 800f,
                height = 600f,
            ),
        )
        val s = run(world, 2f)
        assertEquals(375f, s.y[1], 2f)
        assertTrue(s.y[2] < 400f, "the triangle fell through the shelf: ${s.y[2]}")
    }

    @Test
    fun aPinnedBoxSwingsAroundItsPin() {
        val world = RigidWorld(
            RigidWorldConfig(
                bodies = listOf(BodyDef(BodyShape.Polygon.box(100f, 20f), x = 300f, y = 100f)),
                joints = listOf(JointDef.Pin(0, -50f, 0f)),
                width = 800f,
                height = 600f,
            ),
        )
        val s = run(world, 2f)
        val c = kotlin.math.cos(s.angle[0])
        val sn = kotlin.math.sin(s.angle[0])
        val pinX = s.x[0] + c * -50f
        val pinY = s.y[0] + sn * -50f
        assertEquals(250f, pinX, 2f)
        assertEquals(100f, pinY, 2f)
        assertTrue(abs(s.angle[0]) > 0.1f, "the box never swung")
    }

    @Test
    fun aHeavyBodyHangsFromItsPinToo() {
        val world = RigidWorld(
            RigidWorldConfig(
                bodies = listOf(BodyDef(BodyShape.Polygon.box(400f, 300f), x = 400f, y = 200f, density = 10f)),
                joints = listOf(JointDef.Pin(0)),
            ),
        )
        val s = run(world, 1f)
        assertEquals(400f, s.x[0], 2f)
        assertEquals(200f, s.y[0], 2f)
    }

    @Test
    fun breakingANailLetsTheSlateSwingThenFall() {
        // A slate nailed at both top corners, like a sign on a wall.
        val world = RigidWorld(
            RigidWorldConfig(
                bodies = listOf(BodyDef(BodyShape.Polygon.box(400f, 60f), x = 400f, y = 200f)),
                joints = listOf(JointDef.Pin(0, -200f, -30f), JointDef.Pin(0, 200f, -30f)),
            ),
        )
        val s = run(world, 1f)
        assertEquals(200f, s.y[0], 1f)
        assertEquals(0f, s.angle[0], 1e-2f)
        // The right nail gives way: the slate swings down around the left corner, which stays put.
        world.breakJoint(s, 1)
        run(world, 0.5f, s)
        assertTrue(s.angle[0] > 0.5f, "should swing clockwise, angle ${s.angle[0]}")
        val c = kotlin.math.cos(s.angle[0])
        val sn = kotlin.math.sin(s.angle[0])
        assertEquals(200f, s.x[0] + c * -200f - sn * -30f, 2f)
        assertEquals(170f, s.y[0] + sn * -200f + c * -30f, 2f)
        // Then the left nail goes too, and the slate falls freely.
        world.breakJoint(s, 0)
        val y = s.y[0]
        run(world, 0.5f, s)
        assertTrue(s.y[0] > y + 100f, "should fall, y ${s.y[0]} from $y")
        // Breaking is part of the state: snapshots carry it and replays are identical.
        assertTrue(world.snapshot(s).jointBroken.all { it })
    }

    @Test
    fun aDistanceJointKeepsItsLength() {
        val world = RigidWorld(
            RigidWorldConfig(
                bodies = listOf(BodyDef(BodyShape.Circle(10f), x = 500f, y = 100f)),
                joints = listOf(JointDef.Distance(0, -1, bx = 300f, by = 100f)),
                width = 800f,
                height = 600f,
            ),
        )
        val s = run(world, 1f)
        val d = sqrt((s.x[0] - 300f) * (s.x[0] - 300f) + (s.y[0] - 100f) * (s.y[0] - 100f))
        assertEquals(200f, d, 4f)
        assertTrue(s.y[0] > 150f, "the pendulum never fell")
    }

    @Test
    fun heldBodiesWaitForRelease() {
        val world = RigidWorld(
            RigidWorldConfig(
                bodies = listOf(BodyDef(BodyShape.Polygon.box(20f, 20f), x = 100f, y = 100f, held = true, vx = 200f)),
                ground = GroundMode.Bottom,
                width = 800f,
                height = 600f,
            ),
        )
        val s = run(world, 1f)
        assertEquals(100f, s.y[0])
        assertEquals(0f, s.vx[0])
        world.release(s, 0)
        run(world, 0.2f, s)
        assertTrue(s.y[0] > 110f)
        assertTrue(s.x[0] > 130f)
    }

    @Test
    fun collisionGroupsFilterContacts() {
        val world = RigidWorld(
            RigidWorldConfig(
                bodies = listOf(BodyDef(BodyShape.Polygon.box(20f, 20f), x = 100f, y = 500f, mask = 0)),
                ground = GroundMode.Bottom,
                width = 800f,
                height = 600f,
            ),
        )
        assertTrue(run(world, 1f).y[0] > 620f)
    }

    @Test
    fun aPileOfLettersSettlesInsideTheEdges() {
        val bodies = (0 until 60).map { i ->
            val w = 30f + SimRandom.unit(9, i) * 40f
            BodyDef(
                BodyShape.Polygon.box(w, 60f),
                x = 200f + (i % 15) * 50f,
                y = 80f + (i / 15) * 70f,
                angleDeg = SimRandom.signed(9, i, 1) * 20f,
                spinDegPerSec = SimRandom.signed(9, i, 2) * 90f,
            )
        }
        val world = RigidWorld(RigidWorldConfig(bodies = bodies, ground = GroundMode.Edges, width = 1000f, height = 600f))
        val s = run(world, 6f)
        var speed = 0f
        for (i in 0 until 60) {
            assertTrue(s.x[i] in 0f..1000f && s.y[i] in 0f..600f, "body $i escaped to ${s.x[i]}, ${s.y[i]}")
            speed = maxOf(speed, sqrt(s.vx[i] * s.vx[i] + s.vy[i] * s.vy[i]))
        }
        assertTrue(speed < 40f, "the pile is still moving: $speed")
    }

    private fun particleAt(x: Float, y: Float, size: Float) = ParticleStore(1).also {
        it.count = 1
        it.x[0] = x
        it.y[0] = y
        it.size[0] = size
    }

    @Test
    fun particlesNearACellEdgeStillHitTheBodyInTheNextCell() {
        val world = RigidWorld(RigidWorldConfig(bodies = listOf(BodyDef(BodyShape.Circle(30f), dynamic = false, x = 100f, y = 100f))))
        val p = particleAt(100f, 69f, 8f)
        world.collideParticles(world.initialState(), p, bounce = 0f, friction = 0f)
        assertEquals(66f, p.y[0], 1e-3f)
    }

    @Test
    fun particlesPassThroughABodyInNoCollisionGroup() {
        // An attached body's placeholder: static, category 0 and mask 0, drawn with its parent.
        val placeholder = BodyDef(BodyShape.Circle(30f), dynamic = false, x = 100f, y = 100f, category = 0, mask = 0)
        val world = RigidWorld(RigidWorldConfig(bodies = listOf(placeholder)))
        val p = particleAt(100f, 75f, 8f)
        world.collideParticles(world.initialState(), p, bounce = 0f, friction = 0f)
        assertEquals(75f, p.y[0])
        // A huge one, checked against every particle, is skipped too.
        val wall = RigidWorld(RigidWorldConfig(bodies = listOf(placeholder.copy(shape = BodyShape.Polygon.box(4000f, 60f)))))
        val q = particleAt(100f, 75f, 8f)
        wall.collideParticles(wall.initialState(), q, bounce = 0f, friction = 0f)
        assertEquals(75f, q.y[0])
    }

    @Test
    fun farApartBodiesKeepTheParticleGridSmall() {
        val world = RigidWorld(
            RigidWorldConfig(
                bodies = listOf(
                    BodyDef(BodyShape.Circle(30f), dynamic = false, x = 100f, y = 100f),
                    BodyDef(BodyShape.Polygon.box(40f, 40f), x = 1e8f, y = 1e8f),
                ),
            ),
        )
        val p = particleAt(100f, 69f, 8f)
        world.collideParticles(world.initialState(), p, bounce = 0f, friction = 0f)
        assertEquals(66f, p.y[0], 1e-3f)
        // Particles spread across a huge area still get a bounded grid.
        val wide = ParticleStore(2).also {
            it.count = 2
            it.x[0] = 100f; it.y[0] = 69f; it.size[0] = 8f
            it.x[1] = 1e8f; it.y[1] = 1e8f; it.size[1] = 8f
        }
        world.collideParticles(world.initialState(), wide, bounce = 0f, friction = 0f)
        assertEquals(66f, wide.y[0], 1e-3f)
    }

    @Test
    fun particlesBesideABoxCornerAreNotPushed() {
        val world = RigidWorld(RigidWorldConfig(bodies = listOf(BodyDef(BodyShape.Polygon.box(100f, 100f), dynamic = false))))
        // Within 4 units of both faces' planes, but about 4.2 from the corner itself.
        val clear = particleAt(53f, 53f, 8f)
        world.collideParticles(world.initialState(), clear, bounce = 0f, friction = 0f)
        assertEquals(53f, clear.x[0])
        assertEquals(53f, clear.y[0])
        // Closer than its radius to the corner: pushed straight away from it.
        val touching = particleAt(52f, 52f, 8f)
        world.collideParticles(world.initialState(), touching, bounce = 0f, friction = 0f)
        assertEquals(touching.x[0], touching.y[0], 1e-4f)
        assertEquals(4f, sqrt((touching.x[0] - 50f) * (touching.x[0] - 50f) + (touching.y[0] - 50f) * (touching.y[0] - 50f)), 1e-3f)
    }
}

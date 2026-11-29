package dev.sebastiano.ciacola.sim

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Collision counting and hit events come from the simulation, so they replay identically. */
class RigidHitEventsTest {
    private fun world(event: HitEvent?, restitution: Float = 0f, y: Float = 100f, vy: Float = 0f) = RigidWorld(
        RigidWorldConfig(
            bodies = listOf(BodyDef(BodyShape.Polygon.box(80f, 40f), x = 400f, y = y, vy = vy, restitution = restitution, onHit = event)),
            ground = GroundMode.Bottom,
            width = 800f,
            height = 600f,
            groundRestitution = 0f,
        ),
    )

    private fun run(world: RigidWorld, seconds: Float, state: RigidState = world.initialState()): RigidState {
        repeat((seconds * SimTime.STEP_HZ).toInt()) { world.step(state, SimTime.DT, 0f, 1500f) }
        return state
    }

    @Test
    fun aBoxLandingWithoutBounceCountsOneCollision() {
        val s = run(world(HitEvent()), 3f)
        assertEquals(1, s.hits[0])
        assertEquals(0, s.eventIndex[0])
        assertTrue(s.eventStep[0] in 1 until s.steps, "event at ${s.eventStep[0]} of ${s.steps}")
    }

    @Test
    fun anUpwardImpulseKicksTheBoxBackUpOnEveryLanding() {
        val kicked = run(world(HitEvent(impulseY = -600f)), 3f)
        assertTrue(kicked.hits[0] >= 3, "only ${kicked.hits[0]} collisions")
        // Only the first collision triggers: the box lands for good on the second.
        val once = run(world(HitEvent(collisions = setOf(0), impulseY = -600f)), 3f)
        assertEquals(2, once.hits[0])
        assertEquals(0, once.eventIndex[0])
    }

    @Test
    fun withoutAnEventCollisionsAreStillCountedButNothingTriggers() {
        val s = run(world(null), 3f)
        assertEquals(1, s.hits[0])
        assertEquals(-1, s.eventStep[0])
    }

    @Test
    fun aBounceFactorAmplifiesTheBounceOnTouchingNotTheApproach() {
        // The box starts 1.5 units above the ground, inside the speculative margin, moving down
        // 3 units a step: the first step only slows it so it arrives, and the next one bounces.
        val w = world(HitEvent(bounceFactor = 0.5f), restitution = 0.6f, y = 578.5f, vy = 720f)
        val s = w.initialState()
        var steps = 0
        var yBefore = s.y[0]
        while (s.eventStep[0] < 0 && steps < 3 * SimTime.STEP_HZ) {
            yBefore = s.y[0]
            w.step(s, SimTime.DT, 0f, 1500f)
            steps++
        }
        assertTrue(s.eventStep[0] >= 0, "the box never landed")
        // Box bottom is y + 20 and the ground is at 600: the hit step starts with the box touching.
        assertTrue(yBefore + 20f >= 600f - RigidWorld.SLOP, "event fired with the box at $yBefore, still in the air")
        assertTrue(s.vy[0] < 0f, "the box should be moving up after the hit, vy = ${s.vy[0]}")
    }

    @Test
    fun smallHopsInsideTheSpeculativeMarginStillCountEachLanding() {
        // A box resting on the ground is kicked up at 62 units/s by every collision. Under
        // 1500 units/s² gravity it rises under 2 units: past SLOP but inside the speculative
        // margin, so the contact is kept, yet each landing is an impact and a new collision.
        val w = world(HitEvent(impulseY = -62f), y = 580f)
        val s = w.initialState()
        repeat(SimTime.STEP_HZ) {
            w.step(s, SimTime.DT, 0f, 1500f)
            assertTrue(s.arbiters.isNotEmpty(), "the hop left the speculative margin at step $it")
        }
        assertTrue(s.hits[0] >= 5, "only ${s.hits[0]} collisions")
    }

    @Test
    fun hitEventsReplayIdentically() {
        val a = run(world(HitEvent(impulseY = -400f, spinDegPerSec = 90f)), 2f)
        val b = run(world(HitEvent(impulseY = -400f, spinDegPerSec = 90f)), 2f)
        assertEquals(a.contentHash(), b.contentHash())
    }
}

package dev.sebastiano.ciacola.sim

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Collision counting and hit events come from the simulation, so they replay identically. */
class RigidHitEventsTest {
    private fun world(event: HitEvent?, restitution: Float = 0f) = RigidWorld(
        RigidWorldConfig(
            bodies = listOf(BodyDef(BodyShape.Polygon.box(80f, 40f), x = 400f, y = 100f, restitution = restitution, onHit = event)),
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
    fun hitEventsReplayIdentically() {
        val a = run(world(HitEvent(impulseY = -400f, spinDegPerSec = 90f)), 2f)
        val b = run(world(HitEvent(impulseY = -400f, spinDegPerSec = 90f)), 2f)
        assertEquals(a.contentHash(), b.contentHash())
    }
}

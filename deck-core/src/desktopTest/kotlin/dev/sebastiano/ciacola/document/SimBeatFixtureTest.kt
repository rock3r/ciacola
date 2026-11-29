package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.sim.ParticleSimulation
import dev.sebastiano.ciacola.sim.SimClock
import dev.sebastiano.ciacola.sim.SimClockMode
import dev.sebastiano.ciacola.sim.SimScript
import dev.sebastiano.ciacola.sim.SimSegment
import dev.sebastiano.ciacola.sim.SimState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The 4-beat fixture of #79 (burst, release, attractor on, settle): stepping back lands on the
 * state the audience first saw, and canonical playback (stills, PDF, export) is repeatable.
 */
class SimBeatFixtureTest {
    private val text = """
        {
          "format": 1,
          "id": "fixture",
          "slides": [
            {
              "id": "s0",
              "beats": [{}, {}, {}, {}],
              "nodes": [
                {
                  "id": "n0",
                  "frame": { "x": 0, "y": 0, "w": 800, "h": 600 },
                  "particles": {
                    "seed": 9,
                    "lifespanMs": 8000,
                    "gravity": { "strength": 900, "direction": 90 },
                    "emitters": [ { "id": "pop", "at": { "x": 400, "y": 200 }, "active": false, "radial": true, "speed": 300 } ],
                    "fields": [ { "id": "pull", "kind": "attractor", "at": { "x": 400, "y": 300 }, "force": 2, "strength": 0 } ],
                    "physics": {
                      "ground": "edges",
                      "particlesCollide": true,
                      "bodies": [
                        { "id": "crates", "w": 60, "h": 60, "at": { "x": 300, "y": 100 }, "held": true, "velocityVariance": 0.5, "spinVariance": 60 },
                        { "id": "ball", "shape": "circle", "radius": 25, "at": { "x": 500, "y": 100 }, "held": true,
                          "onCollision": { "impulse": { "x": 0, "y": -200 }, "collisions": [0] } }
                      ]
                    }
                  },
                  "builds": [
                    { "kind": "sim", "beat": 1, "action": "burst", "target": "pop", "count": 400 },
                    { "kind": "sim", "beat": 2, "action": "release", "staggerMs": 150 },
                    { "kind": "sim", "beat": 3, "action": "strength", "target": "pull", "value": 1, "tweenMs": 600 }
                  ]
                }
              ]
            }
          ]
        }
    """.trimIndent()

    /** The fixture played through the beat clock; [skipBuild] leaves out that build to compare against. */
    private class Show(text: String, skipBuild: Int? = null) {
        val node: NodeSpec
        val payload: ParticlesPayload
        val mapping: PhysicsMapping
        val clock = SimClock(beatMs = 2000.0, stillMs = 1000.0)
        val sim: ParticleSimulation
        val events: List<dev.sebastiano.ciacola.sim.BeatSimEvent>
        var now = 0.0

        init {
            val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(text)).document
            node = doc.slides[0].nodes[0]
            payload = assertNotNull(node.particles)
            mapping = ParticlesPhysicsMapping.map(assertNotNull(payload.physics), payload.seed, 800f, 600f)
            sim = ParticleSimulation(ParticlesSimMapping.config(payload, 800f, 600f, { null }, -1, physics = mapping))
            val builds = node.builds.filterIndexed { i, _ -> i != skipBuild }
            events = ParticlesSimMapping.beatEvents(payload, builds, mapping)
        }

        fun frame(segment: SimSegment, t: Float, effMs: Float, mode: SimClockMode = SimClockMode.Live): Long {
            clock.update(segment, t, effMs, now, mode)
            sim.schedule = SimScript.schedule(events, clock, sim.config.preRollMs)
            return sim.stateAtMs(clock.simMs).contentHash()
        }

        /** The canonical still of [beat]: the state stills, PDF and jumps show. */
        fun still(beat: Int): SimState {
            clock.update(SimSegment.Rest(beat), 1f, 400f, now, SimClockMode.Canonical)
            sim.schedule = SimScript.schedule(events, clock, sim.config.preRollMs)
            return sim.stateAtMs(clock.simMs)
        }

        fun rest(beat: Int, forMs: Double): Long {
            var h = frame(SimSegment.Rest(beat), 0f, 0f)
            var elapsed = 0.0
            while (elapsed < forMs) {
                now += FRAME
                elapsed += FRAME
                h = frame(SimSegment.Rest(beat), 0f, 0f)
            }
            return h
        }

        fun step(fromBeat: Int, backward: Boolean = false): Long {
            val effMs = 400f
            var t = if (backward) effMs else 0f
            while (if (backward) t >= 0f else t <= effMs) {
                frame(SimSegment.Beat(fromBeat), t, effMs)
                now += FRAME
                t += if (backward) -FRAME.toFloat() else FRAME.toFloat()
            }
            return frame(SimSegment.Beat(fromBeat), if (backward) 0f else effMs, effMs)
        }

        companion object {
            const val FRAME = 1000.0 / 60.0
        }
    }

    @Test
    fun `stepping back through every beat restores the state first shown on entering it`() {
        val show = Show(text)
        show.rest(0, 800.0)
        val entries = HashMap<Int, Long>()
        for (beat in 1..3) {
            show.step(beat - 1)
            entries[beat] = show.rest(beat, 0.0)
            show.rest(beat, 1700.0)
        }
        for (beat in 3 downTo 2) {
            show.step(beat - 1, backward = true)
            assertEquals(entries[beat - 1], show.rest(beat - 1, 0.0), "back to beat ${beat - 1}")
        }
        // Forward again from beat 1 after resting as long as the first time: live rests run in real
        // time, so the release beat replays from the same entry state.
        show.rest(1, 1700.0)
        show.step(1)
        assertEquals(entries[2], show.rest(2, 0.0))
    }

    @Test
    fun `canonical playback of the fixture is repeatable`() {
        fun canonical(beat: Int, t: Float): Long {
            val show = Show(text)
            return show.frame(if (t >= 1f) SimSegment.Rest(beat) else SimSegment.Beat(beat - 1), t, 400f, SimClockMode.Canonical)
        }
        for (beat in 1..3) assertEquals(canonical(beat, 1f), canonical(beat, 1f), "beat $beat")
    }

    @Test
    fun `each build changes its beat's still against the same show without it`() {
        // Builds are, in order: the beat 1 burst, the beat 2 release and the beat 3 strength tween.
        // Each pair is sampled at the same tick, so only the build can make the difference.
        val burst = Show(text).still(1)
        val noBurst = Show(text, skipBuild = 0).still(1)
        assertEquals(burst.tick, noBurst.tick)
        assertTrue(burst.particles.count > 0, "the burst emits")
        assertEquals(0, noBurst.particles.count)

        val released = assertNotNull(Show(text).still(2).bodies)
        val held = Show(text, skipBuild = 1).still(2)
        val heldBodies = assertNotNull(held.bodies)
        assertEquals(Show(text).still(2).tick, held.tick)
        val start = assertNotNull(Show(text).still(1).bodies)
        for (i in 0 until 2) {
            assertEquals(start.y[i], heldBodies.y[i], "body $i stays held without the release")
            assertTrue(released.y[i] > start.y[i] + 50f, "body $i falls once released: ${start.y[i]} to ${released.y[i]}")
        }

        val pulled = Show(text).still(3)
        val unpulled = Show(text, skipBuild = 2).still(3)
        assertEquals(pulled.tick, unpulled.tick)
        assertTrue(pulled.particles.count > 0, "the burst is still alive at beat 3")
        assertEquals(unpulled.particles.count, pulled.particles.count)
        assertNotEquals(unpulled.particles.contentHash(), pulled.particles.contentHash(), "the attractor moves the particles")
    }
}

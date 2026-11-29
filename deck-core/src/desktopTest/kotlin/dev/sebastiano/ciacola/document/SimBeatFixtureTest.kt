package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.sim.ParticleSimulation
import dev.sebastiano.ciacola.sim.SimClock
import dev.sebastiano.ciacola.sim.SimClockMode
import dev.sebastiano.ciacola.sim.SimScript
import dev.sebastiano.ciacola.sim.SimSegment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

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
                    "lifespanMs": 4000,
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

    private class Show(text: String) {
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
            events = ParticlesSimMapping.beatEvents(payload, node.builds, mapping)
        }

        fun frame(segment: SimSegment, t: Float, effMs: Float, mode: SimClockMode = SimClockMode.Live): Long {
            clock.update(segment, t, effMs, now, mode)
            sim.schedule = SimScript.schedule(events, clock, sim.config.preRollMs)
            return sim.stateAtMs(clock.simMs).contentHash()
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
        // Forward again from beat 1: the release beat replays from the same entry state.
        show.step(1)
        assertEquals(entries[2], show.rest(2, 0.0))
    }

    @Test
    fun `canonical playback of the fixture is repeatable and the builds change it`() {
        fun canonical(beat: Int, t: Float): Long {
            val show = Show(text)
            return show.frame(if (t >= 1f) SimSegment.Rest(beat) else SimSegment.Beat(beat - 1), t, 400f, SimClockMode.Canonical)
        }
        for (beat in 1..3) assertEquals(canonical(beat, 1f), canonical(beat, 1f), "beat $beat")
        assertNotEquals(canonical(1, 1f), canonical(2, 1f))
        assertNotEquals(canonical(2, 1f), canonical(3, 1f))
    }
}

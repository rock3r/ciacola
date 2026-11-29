package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.sim.AttractorField
import dev.sebastiano.ciacola.sim.DirectionField
import dev.sebastiano.ciacola.sim.GoalField
import dev.sebastiano.ciacola.sim.ParticleSimulation
import dev.sebastiano.ciacola.sim.PathField
import dev.sebastiano.ciacola.sim.SimClock
import dev.sebastiano.ciacola.sim.SimClockMode
import dev.sebastiano.ciacola.sim.SimEvent
import dev.sebastiano.ciacola.sim.SimScript
import dev.sebastiano.ciacola.sim.SimSegment
import dev.sebastiano.ciacola.sim.SimTime
import dev.sebastiano.ciacola.sim.TurbulenceField
import dev.sebastiano.ciacola.sim.VortexField
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** `particles` fields and `strength` sim builds: decoding, validation and mapping (#77). */
class ParticleFieldsValidationTest {

    private fun deck(fields: String, builds: String = "[]") = """
        {
          "format": 1,
          "id": "p",
          "slides": [
            {
              "id": "s0",
              "beats": [{}, {}, {}],
              "nodes": [
                { "id": "word", "frame": { "x": 100, "y": 200, "w": 600, "h": 200 }, "text": { "value": "Hi", "size": 120 } },
                {
                  "id": "n0",
                  "frame": { "x": 0, "y": 0, "w": 800, "h": 600 },
                  "particles": { "emitters": [ { "id": "a", "rate": 50 }, { "id": "b", "rate": 50 } ], "fields": $fields },
                  "builds": $builds
                }
              ]
            }
          ]
        }
    """.trimIndent()

    private fun issues(fields: String, builds: String = "[]"): List<DocumentIssue> =
        when (val decoded = DeckDocumentCodec.decode(deck(fields, builds))) {
            is DeckDecodeResult.Success -> decoded.lintIssues
            is DeckDecodeResult.Failure -> decoded.errors
            else -> error("unexpected $decoded")
        }

    private fun codes(fields: String, builds: String = "[]") =
        issues(fields, builds).map { it.code }.filter { it.startsWith("PARTICLES") || it.startsWith("SIM") }

    private val everyKind = """[
        { "id": "push", "kind": "direction", "direction": 0, "force": 50 },
        { "id": "air", "kind": "drag", "drag": 0.5, "affects": ["a"] },
        { "id": "cap", "kind": "speed", "maxSpeed": 400 },
        { "id": "swirl", "kind": "turbulence", "scale": 80, "force": 300, "strength": 0 },
        { "id": "pull", "kind": "attractor", "at": { "x": 400, "y": 300 }, "force": 1, "falloff": { "radius": 300, "curve": "easeIn" } },
        { "id": "whirl", "kind": "vortex", "radius": 250, "spiral": 200, "centripetal": 40, "clockwise": false },
        { "id": "river", "kind": "path", "path": "M0 300 L800 300", "capture": 100, "flow": 200, "flowVariance": 0.2 },
        { "id": "spell", "kind": "goal", "target": "word", "spacing": 8 },
        { "id": "dots", "kind": "goal", "points": [ { "x": 10, "y": 10 }, { "x": 20, "y": 20 } ] }
    ]"""

    @Test
    fun `every field kind validates and maps in order`() {
        assertEquals(emptyList(), codes(everyKind))
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(deck(everyKind))).document
        val payload = assertNotNull(doc.slides[0].nodes[1].particles)
        var askedFor: String? = null
        val config = ParticlesSimMapping.config(payload, 800f, 600f, { null }, -1, textTargets = { field ->
            askedFor = field.target
            floatArrayOf(1f, 2f)
        })
        assertEquals("word", askedFor)
        assertEquals(9, config.forces.size)
        assertIs<DirectionField>(config.forces[0])
        assertIs<TurbulenceField>(config.forces[3])
        val pull = assertIs<AttractorField>(config.forces[4])
        assertEquals(400f, pull.x)
        assertIs<VortexField>(config.forces[5])
        assertIs<PathField>(config.forces[6])
        assertContentEquals(floatArrayOf(1f, 2f), assertIs<GoalField>(config.forces[7]).targets)
        assertContentEquals(floatArrayOf(10f, 10f, 20f, 20f), assertIs<GoalField>(config.forces[8]).targets)
        assertEquals(listOf(1f, 1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f), config.initialForceStrengths)
        val air = config.forces[1] as dev.sebastiano.ciacola.sim.SimField
        assertContentEquals(booleanArrayOf(true, false), air.affects)
    }

    @Test
    fun `bad fields are reported`() {
        val problems = codes(
            """[
                { "id": "x", "kind": "magnet" },
                { "id": "x", "kind": "drag", "drag": -1 },
                { "id": "p", "kind": "path" },
                { "id": "g", "kind": "goal" },
                { "id": "h", "kind": "goal", "target": "nowhere" },
                { "id": "i", "kind": "goal", "target": "n0" },
                { "id": "s", "kind": "speed", "minSpeed": 50, "maxSpeed": 10, "affects": ["zzz"] },
                { "id": "f", "kind": "attractor", "falloff": { "radius": 0 } }
            ]""",
        )
        for (code in listOf(
            "PARTICLES_UNKNOWN_FIELD", "PARTICLES_DUPLICATE_FIELD", "PARTICLES_BAD_RANGE", "PARTICLES_MISSING_FIELD_SOURCE",
            "PARTICLES_UNKNOWN_GOAL", "PARTICLES_UNKNOWN_EMITTER",
        )) {
            assertTrue(code in problems, "$code missing from $problems")
        }
        assertEquals(2, problems.count { it == "PARTICLES_UNKNOWN_GOAL" })
    }

    @Test
    fun `strength eases and falloff curves are range checked`() {
        val fields = """[
            { "id": "swirl", "kind": "turbulence", "strength": 0 },
            { "id": "f", "kind": "attractor", "falloff": { "radius": 100, "curve": { "bezier": [2, 0, 1, 1] } } }
        ]"""
        val all = issues(
            fields,
            """[ { "kind": "sim", "beat": 1, "action": "strength", "target": "swirl", "value": 1, "tweenMs": 800,
                   "ease": { "spring": { "damping": 0.5, "stiffness": -1 } } } ]""",
        )
        val stiffness = all.single { it.code == "SPRING_STIFFNESS_OUT_OF_RANGE" }
        assertTrue(stiffness.address.endsWith("/ease"), stiffness.address)
        val bezier = all.single { it.code == "BEZIER_X_OUT_OF_RANGE" }
        assertTrue(bezier.address.endsWith("/falloff/curve"), bezier.address)
    }

    @Test
    fun `attributes the kind ignores are warned about`() {
        val problems = issues("""[ { "id": "d", "kind": "drag", "drag": 1, "spiral": 3 } ]""")
        val warning = problems.single { it.code == "PARTICLES_FIELD_ATTRIBUTE_IGNORED" }
        assertEquals(IssueSeverity.LintWarning, warning.severity)
        assertTrue("spiral" in warning.message)
    }

    @Test
    fun `strength builds need a field target and a value`() {
        val fields = """[ { "id": "swirl", "kind": "turbulence", "strength": 0 } ]"""
        assertEquals(
            emptyList(),
            codes(fields, """[ { "kind": "sim", "beat": 1, "action": "strength", "target": "swirl", "value": 1, "tweenMs": 800, "ease": "easeInOut" } ]"""),
        )
        val bad = codes(
            fields,
            """[
                { "kind": "sim", "beat": 1, "action": "strength", "target": "a", "value": 1 },
                { "kind": "sim", "beat": 1, "action": "strength", "target": "swirl" },
                { "kind": "sim", "beat": 2, "action": "strength", "value": 1, "tweenMs": -5 }
            ]""",
        )
        for (code in listOf("SIM_UNKNOWN_TARGET", "SIM_BAD_RANGE", "SIM_MISSING_TARGET")) {
            assertTrue(code in bad, "$code missing from $bad")
        }
        // Lint warnings run only on a deck that loads, so the ignored tween gets a deck of its own.
        val ignored = codes(fields, """[ { "kind": "sim", "beat": 1, "action": "freeze", "value": 1 } ]""")
        assertEquals(listOf("SIM_TWEEN_IGNORED"), ignored)
    }

    @Test
    fun `strength builds tween the field on their beat and replay identically`() {
        val text = deck(
            """[ { "id": "push", "kind": "direction", "direction": 0, "force": 100, "strength": 0 } ]""",
            """[ { "kind": "sim", "beat": 1, "action": "strength", "target": "push", "value": 1, "tweenMs": 500, "ease": "linear" } ]""",
        )
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(text)).document
        val node = doc.slides[0].nodes[1]
        val payload = assertNotNull(node.particles)
        val events = ParticlesSimMapping.beatEvents(payload, node.builds)
        val clock = SimClock(beatMs = 2000.0, stillMs = 1000.0)
        clock.update(SimSegment.Rest(1), 0f, 0f, 0.0, SimClockMode.Canonical)
        val schedule = SimScript.schedule(events, clock, 0.0)
        val tween = assertIs<SimEvent.ForceStrength>(schedule.events.single())
        assertEquals(SimTime.ticksAt(2000.0), tween.tick)
        assertEquals(SimTime.ticksAt(500.0), tween.durationTicks)
        assertEquals(0.5f, schedule.forceStrengthAt(0, tween.tick + tween.durationTicks / 2, 0f), 1e-3f)

        fun run(): Long {
            val config = ParticlesSimMapping.config(payload, 800f, 600f, { null }, -1)
            return ParticleSimulation(config, schedule).stateAtMs(clock.simMs).contentHash()
        }
        assertEquals(run(), run())
    }

    @Test
    fun `fields survive a canonical round trip`() {
        val text = deck(
            everyKind,
            """[ { "kind": "sim", "beat": 1, "action": "strength", "target": "swirl", "value": 1, "tweenMs": 800, "ease": "easeInOut" } ]""",
        )
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(text)).document
        val again = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(CanonicalJson.print(doc))).document
        assertEquals(doc, again)
    }
}

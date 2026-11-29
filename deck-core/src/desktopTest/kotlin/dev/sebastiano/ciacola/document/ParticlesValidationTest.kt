package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.sim.EmitterShape
import dev.sebastiano.ciacola.sim.ParticleSimulation
import dev.sebastiano.ciacola.sim.SimClock
import dev.sebastiano.ciacola.sim.SimClockMode
import dev.sebastiano.ciacola.sim.SimEvent
import dev.sebastiano.ciacola.sim.SimScript
import dev.sebastiano.ciacola.sim.SimSegment
import dev.sebastiano.ciacola.sim.SimTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** `particles` payload and `sim` build decoding, validation and mapping onto the simulation core (#76). */
class ParticlesValidationTest {

    private fun deck(particles: String, builds: String = "[]") = """
        {
          "format": 1,
          "id": "p",
          "slides": [
            {
              "id": "s0",
              "beats": [{}, {}, {}],
              "nodes": [
                { "id": "n0", "frame": { "x": 0, "y": 0, "w": 800, "h": 600 }, "particles": $particles, "builds": $builds }
              ]
            }
          ]
        }
    """.trimIndent()

    /** Load errors make decoding fail, so they come back from [DeckDecodeResult.Failure]. */
    private fun issues(particles: String, builds: String = "[]"): List<DocumentIssue> =
        when (val decoded = DeckDocumentCodec.decode(deck(particles, builds))) {
            is DeckDecodeResult.Success -> decoded.lintIssues
            is DeckDecodeResult.Failure -> decoded.errors
            else -> error("unexpected $decoded")
        }

    private val fountain = """
        { "emitters": [ { "id": "f", "shape": "point", "rate": 100 }, { "id": "b", "shape": "ellipse", "w": 10, "h": 10, "active": false } ] }
    """.trimIndent()

    @Test
    fun `a valid system with sim builds has no issues`() {
        val problems = issues(
            fountain,
            """[
                { "kind": "sim", "beat": 1, "action": "burst", "target": "b", "count": 50 },
                { "kind": "sim", "beat": 1, "action": "stop", "target": "f", "delayMs": 200 },
                { "kind": "sim", "beat": 2, "action": "freeze" }
            ]""",
        )
        assertEquals(
            emptyList(),
            problems.filter { it.severity != IssueSeverity.LintWarning || it.code.startsWith("PARTICLES") || it.code.startsWith("SIM") },
        )
    }

    @Test
    fun `bad ranges, missing sources and unknown targets are reported`() {
        val codes = issues(
            """{ "maxParticles": 0, "lifespanMs": -1, "emitters": [
                { "id": "l", "shape": "line" },
                { "id": "r", "shape": "rect", "w": 10 },
                { "id": "p", "shape": "path", "path": "" },
                { "id": "x", "shape": "star" },
                { "id": "x", "spread": 400 }
            ], "look": { "kind": "glyph", "blend": "screen" } }""",
            """[
                { "kind": "sim", "beat": 1, "action": "burst", "target": "nope", "count": 1 },
                { "kind": "sim", "beat": 1, "action": "burst", "target": "l" },
                { "kind": "sim", "beat": 2, "action": "start" }
            ]""",
        ).map { it.code }.toSet()
        for (expected in listOf(
            "PARTICLES_BAD_RANGE", "PARTICLES_MISSING_EMITTER_SOURCE", "PARTICLES_UNKNOWN_EMITTER_SHAPE",
            "PARTICLES_DUPLICATE_EMITTER", "PARTICLES_MISSING_GLYPHS", "PARTICLES_UNKNOWN_BLEND",
            "SIM_UNKNOWN_TARGET", "SIM_MISSING_TARGET",
        )) {
            assertTrue(expected in codes, "$expected missing from $codes")
        }
    }

    @Test
    fun `cap over budget and empty systems are warnings`() {
        val problems = issues("""{ "maxParticles": 20000, "emitters": [] }""")
        val byCode = problems.associateBy { it.code }
        assertEquals(IssueSeverity.LintWarning, byCode["PARTICLES_CAP_EXCEEDED"]?.severity)
        assertEquals(IssueSeverity.LintWarning, byCode["PARTICLES_NO_EMITTERS"]?.severity)
    }

    @Test
    fun `sim builds on other nodes are rejected`() {
        val json = """
            {
              "format": 1, "id": "p",
              "slides": [ { "id": "s0", "beats": [{}, {}], "nodes": [
                { "id": "t", "text": { "value": "hi" }, "builds": [ { "kind": "sim", "beat": 1, "action": "freeze" } ] }
              ] } ]
            }
        """.trimIndent()
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json))
        assertTrue(decoded.lintIssues.any { it.code == "SIM_ON_NON_DYNAMIC_NODE" }, "${decoded.lintIssues}")
    }

    @Test
    fun `payload maps onto the simulation and builds fire on their beats`() {
        val doc = assertIs<DeckDecodeResult.Success>(
            DeckDocumentCodec.decode(
                deck(
                    """{ "seed": 3, "gravity": { "strength": 100, "direction": 90 }, "emitters": [
                        { "id": "f", "rate": 100, "colors": ["#FF0000"] },
                        { "id": "b", "shape": "path", "path": "M0 0 L100 0", "active": false }
                    ] }""",
                    """[ { "kind": "sim", "beat": 1, "action": "burst", "target": "b", "count": 40, "delayMs": 100 } ]""",
                ),
            ),
        ).document
        val node = doc.slides[0].nodes[0]
        val payload = assertNotNull(node.particles)
        val config = ParticlesSimMapping.config(payload, 800f, 600f, { if (it == "#FF0000") 0xFFFF0000.toInt() else null }, -1)
        assertEquals(3, config.seed)
        assertEquals(100f, config.gravityY, 1e-3f)
        assertEquals(EmitterShape.Point(400f, 300f), config.emitters[0].shape)
        assertEquals(0xFFFF0000.toInt(), config.emitters[0].colors.single())
        assertIs<EmitterShape.Polyline>(config.emitters[1].shape)

        val events = ParticlesSimMapping.beatEvents(payload, node.builds)
        val clock = SimClock(beatMs = 2000.0, stillMs = 1000.0)
        clock.update(SimSegment.Rest(0), 0f, 0f, 0.0, SimClockMode.Canonical)
        assertEquals(0, SimScript.schedule(events, clock, 0.0).events.size)
        clock.update(SimSegment.Rest(1), 0f, 0f, 0.0, SimClockMode.Canonical)
        val burst = assertIs<SimEvent.Burst>(SimScript.schedule(events, clock, 0.0).events.single())
        assertEquals(SimTime.ticksAt(2000.0 + 100.0), burst.tick)

        val sim = ParticleSimulation(config, SimScript.schedule(events, clock, 0.0))
        val state = sim.stateAtMs(clock.simMs)
        assertEquals(40, (0 until state.particles.count).count { state.particles.emitter[it] == 1 })
    }

    @Test
    fun `particles nodes survive a canonical round trip`() {
        val text = deck(fountain, """[ { "kind": "sim", "beat": 1, "action": "burst", "target": "b", "count": 5 } ]""")
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(text)).document
        val printed = CanonicalJson.print(doc)
        val again = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed)).document
        assertEquals(doc, again)
        assertTrue("\"kind\": \"sim\"" in printed, printed)
    }
}

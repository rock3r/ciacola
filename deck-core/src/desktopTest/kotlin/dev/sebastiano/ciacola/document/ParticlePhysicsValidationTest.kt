package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.sim.BodyShape
import dev.sebastiano.ciacola.sim.GroundMode
import dev.sebastiano.ciacola.sim.JointDef
import dev.sebastiano.ciacola.sim.ParticleSimulation
import dev.sebastiano.ciacola.sim.RigidWorld
import dev.sebastiano.ciacola.sim.SimClock
import dev.sebastiano.ciacola.sim.SimClockMode
import dev.sebastiano.ciacola.sim.SimEvent
import dev.sebastiano.ciacola.sim.SimScript
import dev.sebastiano.ciacola.sim.SimSegment
import dev.sebastiano.ciacola.sim.SimTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** `physics` blocks and `release` sim builds: decoding, validation and mapping (#78). */
class ParticlePhysicsValidationTest {

    private fun deck(physics: String, builds: String = "[]", titleOpacity: Double = 0.0) = """
        {
          "format": 1,
          "id": "p",
          "slides": [
            {
              "id": "s0",
              "beats": [{}, {}, {}],
              "nodes": [
                { "id": "title", "frame": { "x": 100, "y": 200, "w": 600, "h": 200 }, "opacity": $titleOpacity, "text": { "value": "Hi there", "size": 120 } },
                {
                  "id": "n0",
                  "frame": { "x": 0, "y": 0, "w": 800, "h": 600 },
                  "particles": { "emitters": [ { "id": "a", "rate": 50 } ], "physics": $physics },
                  "builds": $builds
                }
              ]
            }
          ]
        }
    """.trimIndent()

    private fun issues(physics: String, builds: String = "[]", titleOpacity: Double = 0.0): List<DocumentIssue> =
        when (val decoded = DeckDocumentCodec.decode(deck(physics, builds, titleOpacity))) {
            is DeckDecodeResult.Success -> decoded.lintIssues
            is DeckDecodeResult.Failure -> decoded.errors
            else -> error("unexpected $decoded")
        }

    private fun codes(physics: String, builds: String = "[]", titleOpacity: Double = 0.0) =
        issues(physics, builds, titleOpacity).map { it.code }.filter { it.startsWith("PHYSICS") || it.startsWith("SIM") }

    private val everyShape = """{
        "ground": "bottom",
        "particlesCollide": true,
        "bodies": [
            { "id": "crate", "w": 60, "h": 40, "at": { "x": 200, "y": 100 }, "fill": "accent" },
            { "id": "ball", "shape": "circle", "radius": 20, "at": { "x": 300, "y": 100 }, "held": true },
            { "id": "wedge", "shape": "polygon", "points": [ { "x": 0, "y": 0 }, { "x": 60, "y": 0 }, { "x": 0, "y": 40 } ], "dynamic": false },
            { "id": "ramp", "shape": "path", "path": "M0 500 L400 550 L800 500", "dynamic": false },
            { "id": "letters", "shape": "text", "text": "title", "held": true, "velocityVariance": 0.5, "spinVariance": 90 }
        ],
        "constraints": [
            { "kind": "pin", "body": "crate", "anchor": { "x": -30, "y": 0 } },
            { "kind": "distance", "body": "ball", "to": "crate" },
            { "kind": "distance", "body": "ball", "toAnchor": { "x": 300, "y": 0 } }
        ]
    }"""

    private fun mapping(seed: Int = 7): PhysicsMapping {
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(deck(everyShape))).document
        val physics = assertNotNull(doc.slides[0].nodes[1].particles?.physics)
        // Two letters' worth of piece boxes stand in for the laid-out title.
        return ParticlesPhysicsMapping.map(physics, seed, 800f, 600f, textPieces = { floatArrayOf(150f, 250f, 40f, 60f, 200f, 250f, 40f, 60f) })
    }

    @Test
    fun `every body shape validates and maps in order`() {
        assertEquals(emptyList(), codes(everyShape))
        val m = mapping()
        val bodies = m.world.bodies
        assertEquals(0..0, m.ranges["crate"])
        assertEquals(1..1, m.ranges["ball"])
        assertEquals(2..2, m.ranges["wedge"])
        assertEquals(3..4, m.ranges["ramp"], "a two-segment path is two static bodies")
        assertEquals(5..6, m.ranges["letters"], "one body per text piece")
        assertIs<BodyShape.Circle>(bodies[1].shape)
        assertTrue(bodies[1].held)
        assertTrue(!bodies[2].dynamic && !bodies[3].dynamic && !bodies[4].dynamic)
        assertEquals(150f, bodies[5].x)
        assertEquals(1, m.pieceOf[6])
        assertEquals(4, m.specOf[6])
        assertEquals(GroundMode.Bottom, m.world.ground)
        assertEquals(3, m.world.joints.size)
        assertIs<JointDef.Pin>(m.world.joints[0])
        assertEquals(-1, assertIs<JointDef.Distance>(m.world.joints[2]).b, "a distance to a point has no second body")
    }

    @Test
    fun `seeded per-piece variance is stable for a seed and differs across seeds`() {
        val a = mapping(7).world.bodies
        val b = mapping(7).world.bodies
        val c = mapping(8).world.bodies
        for (i in 5..6) {
            assertEquals(a[i].vx, b[i].vx)
            assertEquals(a[i].spinDegPerSec, b[i].spinDegPerSec)
        }
        assertNotEquals(a[5].vx, a[6].vx, "pieces vary individually")
        assertNotEquals(a[5].vx, c[5].vx, "another seed varies differently")
    }

    @Test
    fun `bad bodies and constraints are reported`() {
        val problems = codes(
            """{
                "ground": "lava",
                "iterations": 0,
                "bodies": [
                    { "id": "x", "shape": "blob" },
                    { "id": "x", "w": 10 },
                    { "id": "c", "shape": "circle" },
                    { "id": "v", "shape": "polygon", "points": [ { "x": 0, "y": 0 }, { "x": 10, "y": 10 }, { "x": 20, "y": 0 }, { "x": 10, "y": 5 } ] },
                    { "id": "t", "shape": "text", "text": "n0" },
                    { "id": "g", "w": 10, "h": 10, "group": 40, "bounce": 2 }
                ],
                "constraints": [
                    { "kind": "spring", "body": "x" },
                    { "kind": "distance", "body": "ghost" }
                ]
            }""",
        )
        for (code in listOf(
            "PHYSICS_UNKNOWN_GROUND", "PHYSICS_BAD_RANGE", "PHYSICS_UNKNOWN_SHAPE", "PHYSICS_DUPLICATE_BODY", "PHYSICS_MISSING_SHAPE",
            "PHYSICS_CONCAVE_POLYGON", "PHYSICS_UNKNOWN_TEXT", "PHYSICS_UNKNOWN_CONSTRAINT", "PHYSICS_UNKNOWN_BODY",
            "PHYSICS_MISSING_ANCHOR",
        )) {
            assertTrue(code in problems, "$code missing from $problems")
        }
        // Lint warnings run only on a deck that loads, so the held static body gets a deck of its own.
        val heldStatic = """{ "bodies": [ { "id": "g", "w": 10, "h": 10, "dynamic": false, "held": true } ] }"""
        val held = codes(heldStatic)
        assertTrue("PHYSICS_HELD_STATIC" in held, "$held")
    }

    @Test
    fun `node bodies are static boxes over the node's frame`() {
        val physics = """{ "bodies": [ { "id": "shelf", "shape": "node", "node": "title" } ] }"""
        assertEquals(emptyList(), codes(physics))
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(deck(physics))).document
        val spec = assertNotNull(doc.slides[0].nodes[1].particles?.physics)
        val m = ParticlesPhysicsMapping.map(spec, 1, 800f, 600f, nodeBoxes = { floatArrayOf(400f, 300f, 600f, 200f) })
        val body = m.world.bodies.single()
        assertTrue(!body.dynamic)
        assertEquals(400f, body.x)
        assertEquals(300f, body.y)
        val missing = codes("""{ "bodies": [ { "id": "a", "shape": "node" }, { "id": "b", "shape": "node", "node": "ghost" } ] }""")
        assertTrue("PHYSICS_MISSING_SHAPE" in missing && "PHYSICS_UNKNOWN_BODY" in missing, "$missing")
    }

    @Test
    fun `collision events validate and map onto the body`() {
        val physics = """{ "ground": "bottom", "bodies": [ { "id": "b", "w": 20, "h": 20,
            "onCollision": { "collisions": [0, 2], "colors": ["accent", "#FF0000"], "opacity": 0.5, "fadeMs": 300,
                             "impulse": { "x": 0, "y": -200 }, "bounceFactor": 0.5, "spin": 45 } } ] }"""
        assertEquals(emptyList(), codes(physics))
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(deck(physics))).document
        val spec = assertNotNull(doc.slides[0].nodes[1].particles?.physics)
        val hit = assertNotNull(ParticlesPhysicsMapping.map(spec, 1, 800f, 600f).world.bodies.single().onHit)
        assertEquals(setOf(0, 2), hit.collisions)
        assertEquals(-200f, hit.impulseY)
        assertEquals(0.5f, hit.bounceFactor)
        assertEquals(45f, hit.spinDegPerSec)
        val bad = issues(
            """{ "bodies": [ { "id": "b", "w": 20, "h": 20,
                "onCollision": { "collisions": [-1], "opacity": 2, "fadeMs": -5, "colors": [], "thenColor": "accent" } } ] }""",
        )
        val badCodes = bad.map { it.code }
        assertTrue("PHYSICS_BAD_RANGE" in badCodes && "PARTICLES_BAD_COLOR" in badCodes, "$badCodes")
        assertTrue(bad.none { it.code == "PHYSICS_THEN_COLOR_IGNORED" }, "fadeMs is set, even if negative")
        val ignored = codes("""{ "bodies": [ { "id": "b", "w": 20, "h": 20, "onCollision": { "thenColor": "accent" } } ] }""")
        assertTrue("PHYSICS_THEN_COLOR_IGNORED" in ignored, "$ignored")
    }

    @Test
    fun `a visible text node split into bodies is warned about`() {
        val physics = """{ "bodies": [ { "id": "l", "shape": "text", "text": "title" } ] }"""
        assertEquals(emptyList(), codes(physics))
        val warning = issues(physics, titleOpacity = 1.0).single { it.code == "PHYSICS_TEXT_VISIBLE" }
        assertEquals(IssueSeverity.LintWarning, warning.severity)
    }

    @Test
    fun `a text body crop validates, and is ignored on other shapes`() {
        val ok = """{ "bodies": [ { "id": "l", "shape": "text", "text": "title", "crop": { "x": 40, "w": 30 } } ] }"""
        assertEquals(emptyList(), codes(ok))
        val bad = codes("""{ "bodies": [ { "id": "l", "shape": "text", "text": "title", "crop": { "w": 0 } } ] }""")
        assertTrue("PHYSICS_BAD_RANGE" in bad, "$bad")
        val ignored = codes("""{ "bodies": [ { "id": "b", "w": 20, "h": 20, "crop": { "x": 4 } } ] }""")
        assertEquals(listOf("PHYSICS_CROP_IGNORED"), ignored)
    }

    @Test
    fun `release builds can break a named constraint, and attached bodies ride on their parent`() {
        val physics = """{
            "bodies": [
                { "id": "slate", "w": 400, "h": 60, "at": { "x": 400, "y": 200 } },
                { "id": "slash", "w": 300, "h": 6, "at": { "x": 420, "y": 210 }, "angle": 10, "attachTo": "slate", "fill": "danger" }
            ],
            "constraints": [
                { "id": "nail-left", "kind": "pin", "body": "slate", "anchor": { "x": -200, "y": -30 } },
                { "id": "nail-right", "kind": "pin", "body": "slate", "anchor": { "x": 200, "y": -30 } }
            ]
        }"""
        val ok = """[ { "kind": "sim", "beat": 1, "action": "release", "target": "nail-right" } ]"""
        assertEquals(emptyList(), codes(physics, ok))
        val unknown = codes(physics, """[ { "kind": "sim", "beat": 1, "action": "release", "target": "nail-top" } ]""")
        assertTrue("SIM_UNKNOWN_TARGET" in unknown, "$unknown")

        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(deck(physics, ok)))
        val node = decoded.document.slides.single().nodes.single { it.id == "n0" }
        val mapping = ParticlesPhysicsMapping.map(node.particles!!.physics!!, seed = 1, frameW = 800f, frameH = 600f)
        assertEquals(mapOf("nail-left" to 0, "nail-right" to 1), mapping.jointIds)
        // The slash keeps its offset in the slate's frame and takes no part in the simulation.
        assertEquals(0, mapping.attachedTo[1])
        assertEquals(20f, mapping.attachOffsets[3], 1e-3f)
        assertEquals(10f, mapping.attachOffsets[4], 1e-3f)
        assertEquals(Math.toRadians(10.0).toFloat(), mapping.attachOffsets[5], 1e-4f)
        val slash = mapping.world.bodies[1]
        assertTrue(!slash.dynamic && slash.category == 0 && slash.mask == 0)
        val events = ParticlesSimMapping.beatEvents(node.particles!!, node.builds, mapping)
        val fired = events.single().event(5L)
        assertEquals(SimEvent.BreakJoints(5L, listOf(1)), fired)
    }

    @Test
    fun `a body tied to an attached label falls with the sign the label is glued to`() {
        val physics = """{
            "bodies": [
                { "id": "sign", "w": 400, "h": 60, "at": { "x": 400, "y": 100 } },
                { "id": "label", "w": 100, "h": 20, "at": { "x": 420, "y": 110 }, "attachTo": "sign" },
                { "id": "weight", "shape": "circle", "radius": 10, "at": { "x": 420, "y": 200 } }
            ],
            "constraints": [
                { "id": "chain", "kind": "distance", "body": "weight", "to": "label", "toAnchor": { "x": 0, "y": 10 } },
                { "id": "inside", "kind": "distance", "body": "label", "to": "sign" }
            ]
        }"""
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(deck(physics)))
        val node = decoded.document.slides.single().nodes.single { it.id == "n0" }
        val mapping = ParticlesPhysicsMapping.map(node.particles!!.physics!!, seed = 1, frameW = 800f, frameH = 600f)
        // The chain holds the sign at the label's point. A label cannot be tied to its own sign.
        assertEquals(mapOf("chain" to 0), mapping.jointIds)
        val chain = assertIs<JointDef.Distance>(mapping.world.joints.single())
        assertEquals(0, chain.b)
        assertEquals(20f, chain.bx, 1e-3f)
        assertEquals(20f, chain.by, 1e-3f)

        // Nothing holds the sign, so the weight falls with it instead of hanging in the air.
        val world = RigidWorld(mapping.world)
        val state = world.initialState()
        repeat(240) { world.step(state, 1f / 240f, 0f, 1000f) }
        assertTrue(state.y[0] > 400f, "the sign fell: ${state.y[0]}")
        assertTrue(state.y[2] > 400f, "the weight fell with it: ${state.y[2]}")
    }

    @Test
    fun `bad attachments are reported`() {
        val unknown = codes("""{ "bodies": [ { "id": "a", "w": 10, "h": 10, "attachTo": "ghost" } ] }""")
        assertTrue("PHYSICS_UNKNOWN_BODY" in unknown, "$unknown")
        val chained = codes(
            """{ "bodies": [
                { "id": "a", "w": 10, "h": 10 },
                { "id": "b", "w": 10, "h": 10, "attachTo": "a" },
                { "id": "c", "w": 10, "h": 10, "attachTo": "b" }
            ] }""",
        )
        assertEquals(listOf("PHYSICS_ATTACH_IGNORED"), chained)
        val clash = codes("""{ "bodies": [ { "id": "a", "w": 10, "h": 10 } ], "constraints": [ { "id": "a", "kind": "pin", "body": "a" } ] }""")
        assertTrue("PHYSICS_DUPLICATE_BODY" in clash, "$clash")
        // A constraint joins bodies only: naming another constraint's id is an unknown body.
        val onConstraint = codes(
            """{ "bodies": [ { "id": "a", "w": 10, "h": 10 } ], "constraints": [
                { "id": "nail", "kind": "pin", "body": "a" },
                { "kind": "pin", "body": "nail" },
                { "kind": "distance", "body": "a", "to": "nail" }
            ] }""",
        )
        assertEquals(2, onConstraint.count { it == "PHYSICS_UNKNOWN_BODY" }, "$onConstraint")
    }

    @Test
    fun `a physics-only system without emitters is not warned about`() {
        val physicsOnly = deck("""{ "bodies": [ { "id": "l", "shape": "text", "text": "title" } ] }""")
            .replace(""""emitters": [ { "id": "a", "rate": 50 } ], """, "")
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(physicsOnly))
        assertTrue(decoded.lintIssues.none { it.code == "PARTICLES_NO_EMITTERS" }, "${decoded.lintIssues}")
    }

    @Test
    fun `release builds need held bodies and a known target`() {
        val ok = """[ { "kind": "sim", "beat": 1, "action": "release", "target": "letters", "staggerMs": 40 } ]"""
        assertEquals(emptyList(), codes(everyShape, ok))
        val bad = codes(
            everyShape,
            """[
                { "kind": "sim", "beat": 1, "action": "release", "target": "nobody" },
                { "kind": "sim", "beat": 1, "action": "release", "staggerMs": -1 }
            ]""",
        )
        for (code in listOf("SIM_UNKNOWN_TARGET", "SIM_BAD_RANGE")) assertTrue(code in bad, "$code missing from $bad")
        val stagger = codes(everyShape, """[ { "kind": "sim", "beat": 2, "action": "burst", "target": "a", "count": 10, "staggerMs": 50 } ]""")
        assertTrue("SIM_STAGGER_IGNORED" in stagger, "$stagger")
        val unheld = """{ "bodies": [ { "id": "b", "w": 10, "h": 10 } ] }"""
        assertTrue("SIM_NOTHING_HELD" in codes(unheld, """[ { "kind": "sim", "beat": 1, "action": "release" } ]"""))
    }

    @Test
    fun `releasing a body twice and builds outlasting the still are warned about`() {
        val twice = codes(
            everyShape,
            """[
                { "kind": "sim", "beat": 1, "action": "release", "target": "ball" },
                { "kind": "sim", "beat": 2, "action": "release" }
            ]""",
        )
        assertTrue("SIM_RELEASE_CONFLICT" in twice, "$twice")
        val separate = codes(
            everyShape,
            """[
                { "kind": "sim", "beat": 1, "action": "release", "target": "ball" },
                { "kind": "sim", "beat": 2, "action": "release", "target": "letters" }
            ]""",
        )
        assertTrue("SIM_RELEASE_CONFLICT" !in separate, "$separate")
        // "Hi there" is seven letters: six 200 ms gaps end 1200 ms in, past the 1000 ms still.
        val slow = codes(everyShape, """[ { "kind": "sim", "beat": 1, "action": "release", "target": "letters", "staggerMs": 200 } ]""")
        assertTrue("SIM_OUTLASTS_STILL" in slow, "$slow")
        val fast = codes(everyShape, """[ { "kind": "sim", "beat": 1, "action": "release", "target": "letters", "staggerMs": 150 } ]""")
        assertTrue("SIM_OUTLASTS_STILL" !in fast, "$fast")
        val late = codes(everyShape, """[ { "kind": "sim", "beat": 1, "action": "release", "target": "ball", "delayMs": 1500 } ]""")
        assertTrue("SIM_OUTLASTS_STILL" in late, "a release after the still point leaves the body held in stills: $late")
    }

    @Test
    fun `staggered releases let go of one piece at a time and replay identically`() {
        val text = deck(everyShape, """[ { "kind": "sim", "beat": 1, "action": "release", "target": "letters", "staggerMs": 100 } ]""")
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(text)).document
        val node = doc.slides[0].nodes[1]
        val payload = assertNotNull(node.particles)
        val m = mapping(payload.seed)
        val events = ParticlesSimMapping.beatEvents(payload, node.builds, m)
        val clock = SimClock(beatMs = 2000.0, stillMs = 1000.0)
        clock.update(SimSegment.Rest(2), 0f, 0f, 0.0, SimClockMode.Canonical)
        val schedule = SimScript.schedule(events, clock, 0.0)
        val releases = schedule.events.filterIsInstance<SimEvent.Release>()
        assertEquals(listOf(listOf(5), listOf(6)), releases.map { it.bodies })
        assertEquals(SimTime.ticksAt(100.0), releases[1].tick - releases[0].tick)

        fun run(): Long {
            val config = ParticlesSimMapping.config(payload, 800f, 600f, { null }, -1, physics = m)
            return ParticleSimulation(config, schedule).stateAtMs(clock.simMs).contentHash()
        }
        assertEquals(run(), run())
    }

    @Test
    fun `untargeted staggered releases skip static and unheld bodies`() {
        val text = deck(everyShape, """[ { "kind": "sim", "beat": 1, "action": "release", "staggerMs": 100 } ]""")
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(text)).document
        val node = doc.slides[0].nodes[1]
        val payload = assertNotNull(node.particles)
        val events = ParticlesSimMapping.beatEvents(payload, node.builds, mapping(payload.seed))
        val clock = SimClock(beatMs = 2000.0, stillMs = 1000.0)
        clock.update(SimSegment.Rest(2), 0f, 0f, 0.0, SimClockMode.Canonical)
        val releases = SimScript.schedule(events, clock, 0.0).events.filterIsInstance<SimEvent.Release>()
        // The held ball and the two held letters, one stagger apart; the crate, wedge and ramp take no slot.
        assertEquals(listOf(listOf(1), listOf(5), listOf(6)), releases.map { it.bodies })
        assertEquals(SimTime.ticksAt(100.0), releases[1].tick - releases[0].tick)
        assertEquals(SimTime.ticksAt(100.0), releases[2].tick - releases[1].tick)
    }

    @Test
    fun `physics survives a canonical round trip`() {
        val text = deck(everyShape, """[ { "kind": "sim", "beat": 1, "action": "release", "staggerMs": 40 } ]""")
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(text)).document
        val again = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(CanonicalJson.print(doc))).document
        assertEquals(doc, again)
    }
}

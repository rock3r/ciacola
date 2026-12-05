package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.sim.SimAppearance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** When a `particles` node appears (its clock origin), and the pre-warm limit. */
class ParticlesAppearanceTest {

    private fun enter(beat: Int, delayMs: Int? = null) = Build.Enter(beat = beat, effect = "appear", delayMs = delayMs)

    private fun exit(beat: Int) = Build.Exit(beat = beat, effect = "appear")

    private fun particles(builds: List<Build> = emptyList()) =
        NodeSpec(id = "p", particles = ParticlesPayload(), builds = builds)

    @Test
    fun `a node without enter builds appears with the slide`() {
        assertEquals(SimAppearance.SLIDE_START, ParticlesSimMapping.appearance(listOf(particles()), "p"))
        assertEquals(SimAppearance.SLIDE_START, ParticlesSimMapping.appearance(emptyList(), "missing"))
    }

    @Test
    fun `a node that enters on a beat appears then, after the build delay`() {
        assertEquals(SimAppearance(2, 0), ParticlesSimMapping.appearance(listOf(particles(listOf(enter(2)))), "p"))
        assertEquals(SimAppearance(1, 150), ParticlesSimMapping.appearance(listOf(particles(listOf(enter(1, 150)))), "p"))
    }

    @Test
    fun `a node is hidden until its first enter, whatever exits come before it`() {
        // The renderer hides a node with an enter build until its first enter beat.
        assertEquals(SimAppearance(3, 0), ParticlesSimMapping.appearance(listOf(particles(listOf(exit(1), enter(3)))), "p"))
    }

    @Test
    fun `an enter and an exit on the same beat appear on that beat in either order`() {
        assertEquals(SimAppearance(2, 0), ParticlesSimMapping.appearance(listOf(particles(listOf(enter(2), exit(2)))), "p"))
        assertEquals(SimAppearance(2, 0), ParticlesSimMapping.appearance(listOf(particles(listOf(exit(2), enter(2)))), "p"))
    }

    @Test
    fun `a same-beat enter then exit appears when the planned entrance starts`() {
        val p = particles(
            listOf(
                Build.Enter(id = "in", beat = 1, effect = "fade", delayMs = 300, durationMs = 400),
                Build.Exit(id = "out", beat = 1, effect = "fade", durationMs = 400),
            ),
        )
        val doc = document(listOf(p))
        val track = SegmentPlanner.planSegment(doc, "s0", 1).tracks.single { it.nodeId == "p" && it.kind == TrackKind.Enter }
        assertEquals(SimAppearance(1, track.startMs), appearanceIn(doc, "p"))
        assertEquals(300, track.startMs)
    }

    @Test
    fun `a node appears when its last container to enter does`() {
        val inner = NodeSpec(id = "inner", builds = listOf(enter(1)), stack = ContainerPayload(children = listOf(particles())))
        val outer = NodeSpec(id = "outer", builds = listOf(enter(3)), stack = ContainerPayload(children = listOf(inner)))
        assertEquals(SimAppearance(3, 0), ParticlesSimMapping.appearance(listOf(outer), "p"))
        val shallow = NodeSpec(id = "outer", stack = ContainerPayload(children = listOf(inner)))
        assertEquals(SimAppearance(1, 0), ParticlesSimMapping.appearance(listOf(shallow), "p"))
    }

    @Test
    fun `an entrance sequenced after another build appears when its planned track starts`() {
        val lead = NodeSpec(
            id = "lead",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 100.0, h = 100.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
            builds = listOf(Build.Enter(id = "slow", beat = 1, effect = "fade", durationMs = 2000)),
        )
        val p = particles(listOf(Build.Enter(id = "late", beat = 1, effect = "appear", after = "lead#slow", delayMs = 100)))
        val doc = document(listOf(lead, p))
        val plan = SegmentPlanner.planSegment(doc, "s0", 1)
        val track = plan.tracks.single { it.nodeId == "p" && it.kind == TrackKind.Enter }
        // The track runs after the 2 s fade (plus its own delay); the raw delay alone would be 100 ms.
        assertEquals(2100, track.startMs)
        assertEquals(SimAppearance(1, track.startMs), appearanceIn(doc, "p"))
    }

    @Test
    fun `a node in a child-staggered container appears when its own slot starts`() {
        val children = (0 until 3).map { i ->
            NodeSpec(
                id = "c$i",
                frame = FrameSpec(x = i * 100.0, y = 0.0, w = 100.0, h = 100.0),
                shape = ShapePayload(geometry = ShapeGeometry.Rect),
            )
        } + NodeSpec(id = "p", frame = FrameSpec(x = 300.0, y = 0.0, w = 100.0, h = 100.0), particles = ParticlesPayload())
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 100.0),
            stack = ContainerPayload(children = children),
            builds = listOf(
                Build.Enter(id = "in", beat = 2, effect = "appear", by = DeliveryBy.Child, stagger = Stagger(ms = 300), delayMs = 50),
            ),
        )
        val doc = document(listOf(group))
        val track = SegmentPlanner.planSegment(doc, "s0", 2).tracks.single { it.nodeId == "group" && it.kind == TrackKind.Enter }
        val slot = assertNotNull(track.pieces?.slot("p"))
        // The particle system is the fourth child, so its slot starts three stagger steps in.
        assertEquals(900, slot.startMs)
        assertEquals(SimAppearance(2, track.startMs + slot.startMs), appearanceIn(doc, "p"))
    }

    private fun appearanceIn(doc: DeckDocument, id: String): SimAppearance {
        val slide = doc.slides.single()
        return ParticlesSimMapping.appearance(slide.nodes, id) { beat -> SegmentPlanner.planSegment(doc, slide.id, beat) }
    }

    private fun document(nodes: List<NodeSpec>) = DeckDocument(
        id = "d",
        slides = listOf(SlideSpec(id = "s0", beats = List(3) { BeatSpec() }, nodes = nodes)),
    )

    @Test
    fun `pre-warm is clamped to the limit in mapping and warned about in validation`() {
        val over = ParticlesPayload(preRollMs = 60_000)
        assertEquals(ParticlesDefaults.MAX_PRE_ROLL_MS, ParticlesSimMapping.preRollMs(over))
        val config = ParticlesSimMapping.config(over, 100f, 100f, { null }, -1)
        assertEquals(ParticlesDefaults.MAX_PRE_ROLL_MS.toDouble(), config.preRollMs)

        val issue = issues(60_000).single { it.code == "PARTICLES_PRE_ROLL_CLAMPED" }
        assertEquals(IssueSeverity.LintWarning, issue.severity)
        assertNull(issues(ParticlesDefaults.MAX_PRE_ROLL_MS).firstOrNull { it.code == "PARTICLES_PRE_ROLL_CLAMPED" })
    }

    private fun issues(preRollMs: Int): List<DocumentIssue> {
        val json = """
            {
              "format": 1,
              "id": "p",
              "slides": [
                {
                  "id": "s0",
                  "nodes": [
                    { "id": "n0", "frame": { "x": 0, "y": 0, "w": 800, "h": 600 },
                      "particles": { "preRollMs": $preRollMs, "emitters": [ { "id": "f", "rate": 10 } ] } }
                  ]
                }
              ]
            }
        """.trimIndent()
        return when (val decoded = DeckDocumentCodec.decode(json)) {
            is DeckDecodeResult.Success -> decoded.lintIssues
            is DeckDecodeResult.Failure -> decoded.errors
            else -> error("unexpected $decoded")
        }
    }
}

package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What the particle systems of a return slide read from the hub ([SlideSpec.simulation]). */
class SimulationSourceTest {

    private val word = NodeSpec(
        id = "word",
        frame = FrameSpec(10.0, 20.0, 300.0, 80.0),
        text = TextPayload(RichTextValue.Plain("Hello")),
        builds = listOf(Build.Exit(beat = 1, effect = "dissolve")),
    )

    private fun dust(vararg builds: Build, particles: ParticlesPayload = ParticlesPayload(emitters = listOf(ParticleEmitterSpec(id = "e", rate = 10.0)))) =
        NodeSpec(id = "dust", frame = FrameSpec(0.0, 0.0, 400.0, 300.0), particles = particles, builds = builds.toList())

    private fun enter(beat: Int, delayMs: Int? = null) = Build.Enter(beat = beat, effect = "dissolve", delayMs = delayMs)

    private fun deck(vararg nodes: NodeSpec, overrides: Map<String, JsonObject> = emptyMap()) = DeckDocument(
        id = "simulation-source",
        slides = listOf(
            SlideSpec(id = "hub", beats = List(3) { BeatSpec() }, nodes = nodes.toList()),
            SlideSpec(id = "between"),
            SlideSpec(id = "back", reprise = "hub", overrides = overrides),
        ),
    )

    private fun DeckDocument.back(): SlideSpec = ZoomNavigation.resolveReprises(this).slides.last()

    @Test
    fun `only a return slide that shows particles has a simulation source`() {
        val source = assertNotNull(deck(word, dust(enter(1))).back().simulation)
        assertEquals("hub", source.slideId)
        assertEquals(listOf(word, dust(enter(1))), source.nodes)

        assertNull(deck(word).back().simulation, "no particles")
        assertNull(deck(word, dust(Build.Exit(beat = 1, effect = "dissolve"))).back().simulation, "the particles have left the hub")
        val inStack = NodeSpec(id = "stack", stack = ContainerPayload(children = listOf(dust())))
        assertNotNull(deck(inStack).back().simulation, "particles in a container")
        assertNull(ZoomNavigation.resolveReprises(deck(dust())).slides.first().simulation, "the hub itself")
    }

    @Test
    fun `an override wins for the values it names and the hub for the others`() {
        val overrides = mapOf(
            "word" to buildJsonObject { put("frame", buildJsonObject { put("x", 200) }) },
            "dust" to buildJsonObject {
                put("particles", buildJsonObject { put("seed", 9) })
                put("builds", JsonArray(emptyList()))
            },
        )
        val stack = NodeSpec(id = "stack", stack = ContainerPayload(children = listOf(dust(enter(1)))))
        val nodes = assertNotNull(deck(word, stack, overrides = overrides).back().simulation).nodes
        assertEquals(word.copy(frame = FrameSpec(200.0, 20.0, 300.0, 80.0)), nodes.first())
        assertEquals(dust(enter(1)).let { it.copy(particles = it.particles!!.copy(seed = 9)) }, nodes.last().children.single())
    }

    @Test
    fun `resolving a filled in return slide again changes nothing`() {
        val once = ZoomNavigation.resolveReprises(deck(word, dust(enter(1))))
        assertEquals(once, ZoomNavigation.resolveReprises(once))
    }

    private fun keyOfBack(document: DeckDocument) = SegmentPlanner.slideLintCacheKey(ZoomNavigation.resolveReprises(document), 2)

    @Test
    fun `an edit on the hub that only the simulation shows changes the key of the return slide`() {
        val key = keyOfBack(deck(word, dust(enter(1))))
        assertEquals(key, keyOfBack(deck(word, dust(enter(1)))))
        assertNotEquals(key, keyOfBack(deck(word, dust(enter(2)))), "the step of the entrance")
        val other = word.copy(text = TextPayload(RichTextValue.Plain("Bye")))
        assertNotEquals(key, keyOfBack(deck(other, dust(enter(1)))), "a text that has left the hub")
        assertEquals(keyOfBack(deck(word)), keyOfBack(deck(other)), "without particles nothing of that text shows")
    }

    @Test
    fun `a drag of an entrance on the hub changes only build timing on the return slide`() {
        fun back(delayMs: Int) = deck(word, dust(enter(1, delayMs))).back()
        assertNotEquals(back(0), back(100), "the simulation starts later")
        assertTrue(BuildTimingEquivalence.sameIgnoringBuildTiming(back(0), back(100)))
    }

    private fun DeckDocument.keptAfterDeletingTheHub(): SlideSpec = DeckSlideEdits.deleteSlide(this, "hub").first.slides.last()

    @Test
    fun `a return slide without its hub gets the time its particles had run as pre-warm`() {
        fun preRollMs(node: NodeSpec): Int {
            val kept = deck(node).keptAfterDeletingTheHub()
            assertNull(kept.simulation)
            return kept.nodes.single().particles!!.preRollMs
        }
        val payload = dust().particles!!
        assertEquals(4_000, preRollMs(dust()), "two steps of 2 s")
        assertEquals(2_000, preRollMs(dust(enter(1))))
        assertEquals(0, preRollMs(dust(enter(2))))
        assertEquals(1_500, preRollMs(dust(particles = payload.copy(preRollMs = 500, beatMs = 500))), "on top of its own")
        assertEquals(ParticlesDefaults.MAX_PRE_ROLL_MS, preRollMs(dust(particles = payload.copy(preRollMs = 9_000))), "never over the limit")
        val stop = Build.Sim(beat = 1, action = SimAction.Stop, target = "e")
        assertEquals(0, preRollMs(dust(stop)), "a build cannot act in the pre-warm")
    }
}

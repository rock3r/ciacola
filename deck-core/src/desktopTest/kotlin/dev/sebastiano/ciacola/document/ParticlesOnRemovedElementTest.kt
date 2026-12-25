package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject

/**
 * Particles whose text or element is deleted, or left behind by a paste, lose only what they took from
 * it. The edits go through the store, which refuses an edit that leaves a load error.
 */
class ParticlesOnRemovedElementTest {

    private fun text(id: String) = NodeSpec(
        id = id,
        frame = FrameSpec(100.0, 100.0, 400.0, 80.0),
        text = TextPayload(value = RichTextValue.Plain("Words")),
    )

    private fun box(id: String) = NodeSpec(
        id = id,
        frame = FrameSpec(100.0, 300.0, 100.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    private fun system(particles: ParticlesPayload, vararg builds: Build) =
        NodeSpec(id = "dust", frame = FrameSpec(0.0, 0.0, 800.0, 600.0), particles = particles, builds = builds.toList())

    private fun goal(target: String?, points: List<Vec2>? = null, id: String = "goal") =
        ParticleFieldSpec(id = id, kind = ParticleFieldKinds.GOAL, target = target, points = points)

    private fun letters(text: String) = PhysicsBodySpec(id = "letters", shape = PhysicsBodyShapes.TEXT, text = text, held = true)

    private fun crate(id: String = "crate", attachTo: String? = null) =
        PhysicsBodySpec(id = id, shape = PhysicsBodyShapes.BOX, w = 40.0, h = 40.0, held = true, attachTo = attachTo)

    private fun strength(target: String) = Build.Sim(beat = 1, action = SimAction.Strength, target = target, value = 0.0)

    private fun release(target: String) = Build.Sim(beat = 1, action = SimAction.Release, target = target)

    /** A change build that sets the values of [particles] that are not the defaults. */
    private fun change(beat: Int, particles: ParticlesPayload) = Build.Change(
        beat = beat,
        set = JsonObject(
            mapOf("particles" to JsonMergePatch.strictJson.encodeToJsonElement(ParticlesPayload.serializer(), particles)),
        ),
    )

    private val wind = ParticleFieldSpec(id = "wind", kind = ParticleFieldKinds.DIRECTION, direction = 0.0, force = 20.0)
    private val emitter = ParticleEmitterSpec(id = "source", rate = 10.0)

    private fun storeOf(vararg nodes: NodeSpec) = DeckDocumentStore(
        DeckDocument(
            id = "links",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(id = "s", beats = List(3) { BeatSpec() }, nodes = nodes.toList()),
                SlideSpec(id = "other", beats = List(3) { BeatSpec() }),
            ),
        ).also { doc ->
            val errors = DeckDocumentCodec.validate(doc).filter { it.severity == IssueSeverity.LoadError }
            assertTrue(errors.isEmpty(), "the deck of the test is not valid: $errors")
        },
        initialLoad = DeckLoadState.Loaded,
    )

    private fun DeckDocumentStore.particlesOn(slideId: String): NodeSpec =
        document.slides.single { it.id == slideId }.nodes.single { it.particles != null }

    private fun DeckDocumentStore.mustEdit(label: String, transform: (DeckDocument) -> DeckDocument) =
        assertTrue(edit(label, transform), "'$label' was refused: $lastRejectedEditErrors")

    private fun dustAfterDeleting(id: String, vararg nodes: NodeSpec): NodeSpec {
        val store = storeOf(*nodes)
        store.mustEdit("Delete") { DeckStructureEdits.deleteNode(it, "s", id, removeReferences = true) }
        return store.particlesOn("s")
    }

    /** The particles from [nodes] pasted on the other slide without the elements [left] behind. */
    private fun dustPastedWithout(left: Set<String>, vararg nodes: NodeSpec): NodeSpec {
        val store = storeOf(*nodes)
        val clipboard = nodes.filter { it.id !in left }
        store.mustEdit("Paste") { DeckStructureEdits.insertCopiedNodes(it, "other", clipboard, offsetX = 0.0, offsetY = 0.0).first }
        return store.particlesOn("other")
    }

    private fun NodeSpec.particlesAt(beat: Int): ParticlesPayload = JsonMergePatch.resolveNodeAtBeat(this, beat).particles!!

    @Test
    fun `deleting the text of a goal field takes the field and its builds`() {
        val start = Build.Sim(beat = 1, action = SimAction.Start, target = "source")
        val payload = ParticlesPayload(seed = 7, emitters = listOf(emitter), fields = listOf(goal("word"), wind))
        val dust = dustAfterDeleting("word", text("word"), system(payload, strength("goal"), strength("wind"), start))
        assertEquals(payload.copy(fields = listOf(wind)), dust.particles)
        assertEquals(listOf(strength("wind"), start), dust.builds)
    }

    @Test
    fun `a goal field with points of its own loses only its text`() {
        val points = listOf(Vec2(10.0, 10.0), Vec2(20.0, 20.0))
        val payload = ParticlesPayload(emitters = listOf(emitter), fields = listOf(goal("word", points)))
        val nodes = arrayOf(text("word"), system(payload, strength("goal")))
        for (dust in listOf(dustAfterDeleting("word", *nodes), dustPastedWithout(setOf("word"), *nodes))) {
            assertEquals(listOf(goal(null, points)), dust.particles!!.fields)
            assertEquals(listOf<Build>(strength("goal")), dust.builds)
        }
    }

    @Test
    fun `deleting the text of a body takes what depends on the body`() {
        val floor = Vec2(0.0, 500.0)
        val kept = PhysicsConstraintSpec(id = "rope", kind = "distance", body = "crate", toAnchor = floor)
        val physics = ParticlePhysics(
            ground = PhysicsGroundModes.BOTTOM,
            bodies = listOf(letters("word"), crate(), crate(id = "sign", attachTo = "letters")),
            constraints = listOf(
                PhysicsConstraintSpec(id = "nail", kind = "pin", body = "letters"),
                PhysicsConstraintSpec(id = "chain", kind = "distance", body = "crate", to = "letters", toAnchor = floor),
                kept,
            ),
        )
        val builds = arrayOf<Build>(release("letters"), release("nail"), release("chain"), release("crate"), release("rope"))
        val nodes = arrayOf(text("word"), system(ParticlesPayload(physics = physics), *builds))
        for (dust in listOf(dustAfterDeleting("word", *nodes), dustPastedWithout(setOf("word"), *nodes))) {
            assertEquals(physics.copy(bodies = listOf(crate(), crate(id = "sign")), constraints = listOf(kept)), dust.particles!!.physics)
            assertEquals(listOf<Build>(release("crate"), release("rope")), dust.builds)
        }
    }

    @Test
    fun `deleting the element of a node body takes the body`() {
        val wall = PhysicsBodySpec(id = "wall", shape = PhysicsBodyShapes.NODE, node = "card")
        val physics = ParticlePhysics(
            bodies = listOf(wall, crate()),
            constraints = listOf(PhysicsConstraintSpec(kind = "distance", body = "crate", to = "wall")),
        )
        val dust = dustAfterDeleting("card", box("card"), system(ParticlesPayload(physics = physics)))
        assertEquals(ParticlePhysics(bodies = listOf(crate())), dust.particles!!.physics)
    }

    @Test
    fun `deleting a container takes the links to the text in it`() {
        val group = NodeSpec(id = "group", frame = FrameSpec(0.0, 0.0, 800.0, 200.0), stack = ContainerPayload(children = listOf(text("word"))))
        val payload = ParticlesPayload(
            emitters = listOf(emitter),
            fields = listOf(goal("word"), wind),
            physics = ParticlePhysics(bodies = listOf(letters("word"), crate())),
        )
        val dust = dustAfterDeleting("group", group, system(payload, strength("goal"), release("letters")))
        assertEquals(payload.copy(fields = listOf(wind), physics = ParticlePhysics(bodies = listOf(crate()))), dust.particles)
        assertEquals(emptyList(), dust.builds)
    }

    @Test
    fun `particles that only had the deleted text stay with their settings`() {
        val payload = ParticlesPayload(seed = 7, gravity = ParticleGravity(strength = 900.0), physics = ParticlePhysics(bodies = listOf(letters("word"))))
        val dust = dustAfterDeleting("word", text("word"), system(payload, release("letters")))
        val left = dust.particles!!
        assertEquals(7, left.seed)
        assertEquals(payload.gravity, left.gravity)
        assertEquals(emptyList(), left.physics?.bodies.orEmpty())
        assertEquals(emptyList(), dust.builds)
    }

    @Test
    fun `particles pasted without their text still arrive`() {
        val payload = ParticlesPayload(
            emitters = listOf(emitter),
            fields = listOf(goal("word"), wind),
            physics = ParticlePhysics(bodies = listOf(letters("word"), crate())),
        )
        val dust = dustPastedWithout(setOf("word"), text("word"), system(payload, strength("goal"), release("letters"), release("crate")))
        assertEquals(payload.copy(fields = listOf(wind), physics = ParticlePhysics(bodies = listOf(crate()))), dust.particles)
        assertEquals(listOf<Build>(release("crate")), dust.builds)
    }

    @Test
    fun `a later step that aims at a removed text keeps the aim it had before`() {
        val payload = ParticlesPayload(emitters = listOf(emitter), fields = listOf(goal("a")))
        val aimed = change(1, ParticlesPayload(fields = listOf(goal("b").copy(strength = 2.0), goal("b", id = "second"), wind)))
        val nodes = arrayOf(text("a"), text("b"), system(payload, aimed, strength("goal")))

        val deleted = dustAfterDeleting("b", *nodes)
        assertEquals(listOf(goal("a")), deleted.particlesAt(0).fields)
        assertEquals(listOf(goal("a").copy(strength = 2.0), wind), deleted.particlesAt(1).fields)
        assertTrue(strength("goal") in deleted.builds)

        val pasted = dustPastedWithout(setOf("b"), *nodes)
        assertEquals(listOf(goal("a-copy").copy(strength = 2.0), wind), pasted.particlesAt(1).fields)
    }

    @Test
    fun `a later step loses the bodies of a removed text and what joins them`() {
        val physics = ParticlePhysics(bodies = listOf(crate()))
        val rope = PhysicsConstraintSpec(kind = "distance", body = "crate", toAnchor = Vec2(0.0, 0.0))
        val later = ParticlePhysics(
            bodies = listOf(crate(), letters("word"), crate(id = "sign", attachTo = "letters")),
            constraints = listOf(PhysicsConstraintSpec(kind = "distance", body = "crate", to = "letters"), rope),
        )
        val nodes = arrayOf(text("word"), system(ParticlesPayload(physics = physics), change(1, ParticlesPayload(physics = later))))
        for (dust in listOf(dustAfterDeleting("word", *nodes), dustPastedWithout(setOf("word"), *nodes))) {
            assertEquals(physics, dust.particlesAt(0).physics)
            assertEquals(ParticlePhysics(bodies = listOf(crate(), crate(id = "sign")), constraints = listOf(rope)), dust.particlesAt(1).physics)
        }
    }

    @Test
    fun `a body that a later step makes from a removed text stays as it was with what joins it`() {
        val plain = ParticlePhysics(
            bodies = listOf(crate(id = "letters"), crate(id = "sign", attachTo = "letters")),
            constraints = listOf(PhysicsConstraintSpec(id = "nail", kind = "pin", body = "letters")),
        )
        // The change names only the bodies: the nail comes from the step before.
        val lettered = change(2, ParticlesPayload(physics = ParticlePhysics(bodies = listOf(letters("word"), crate(id = "sign", attachTo = "letters")))))
        val nodes = arrayOf(text("word"), system(ParticlesPayload(physics = plain), lettered, release("nail")))
        for (dust in listOf(dustAfterDeleting("word", *nodes), dustPastedWithout(setOf("word"), *nodes))) {
            for (beat in 0..2) assertEquals(plain, dust.particlesAt(beat).physics, "step $beat")
            assertTrue(release("nail") in dust.builds)
        }

        // The hub can still be deleted, and its return slide keeps the particles of the last step.
        val store = storeOf(*nodes)
        store.mustEdit("Delete") { DeckStructureEdits.deleteNode(it, "s", "word", removeReferences = true) }
        store.mustEdit("Add return") { doc -> doc.copy(slides = doc.slides + SlideSpec(id = "return", reprise = "s")) }
        store.mustEdit("Delete slide") { DeckSlideEdits.deleteSlide(it, "s").first }
        assertEquals(plain, store.particlesOn("return").particlesAt(0).physics)
    }

    @Test
    fun `a return slide loses a body made from a text that had left, with what joins it`() {
        val plain = ParticlePhysics(
            bodies = listOf(crate(id = "letters"), crate(id = "sign", attachTo = "letters")),
            constraints = listOf(PhysicsConstraintSpec(id = "nail", kind = "pin", body = "letters")),
        )
        val lettered = change(2, ParticlesPayload(physics = ParticlePhysics(bodies = listOf(letters("word"), crate(id = "sign", attachTo = "letters")))))
        val leaving = text("word").copy(builds = listOf(Build.Exit(beat = 1, effect = "dissolve")))
        val store = storeOf(leaving, system(ParticlesPayload(physics = plain), lettered))
        store.mustEdit("Add return") { doc -> doc.copy(slides = doc.slides + SlideSpec(id = "return", reprise = "s")) }
        store.mustEdit("Delete slide") { DeckSlideEdits.deleteSlide(it, "s").first }
        assertEquals(ParticlePhysics(bodies = listOf(crate(id = "sign"))), store.particlesOn("return").particlesAt(0).physics)
    }

    @Test
    fun `a body that stays as it was follows the step in what it is fixed to`() {
        val plain = ParticlePhysics(bodies = listOf(crate(id = "wall"), crate(id = "letters", attachTo = "wall")))
        val alone = change(1, ParticlesPayload(physics = ParticlePhysics(bodies = listOf(letters("word")))))
        val dust = dustAfterDeleting("word", text("word"), system(ParticlesPayload(physics = plain), alone))
        assertEquals(listOf(crate(id = "letters")), dust.particlesAt(1).physics?.bodies)
    }

    @Test
    fun `a later step that joins a removed body loses the joint`() {
        val payload = ParticlesPayload(physics = ParticlePhysics(bodies = listOf(letters("word"), crate())))
        val joined = ParticlePhysics(constraints = listOf(PhysicsConstraintSpec(kind = "distance", body = "crate", to = "letters")))
        val dust = dustAfterDeleting("word", text("word"), system(payload, change(1, ParticlesPayload(physics = joined))))
        assertEquals(ParticlePhysics(bodies = listOf(crate())), dust.particlesAt(1).physics)
    }

    @Test
    fun `particles copied with their text or duplicated beside it keep every link`() {
        val payload = ParticlesPayload(
            emitters = listOf(emitter),
            fields = listOf(goal("word")),
            physics = ParticlePhysics(
                bodies = listOf(letters("word"), crate(attachTo = "letters")),
                constraints = listOf(PhysicsConstraintSpec(id = "nail", kind = "pin", body = "letters")),
            ),
        )
        val later = change(2, ParticlesPayload(fields = listOf(goal("word").copy(strength = 2.0))))
        val source = system(payload, strength("goal"), release("letters"), release("nail"), later)
        fun assertLinkedTo(text: String, copy: NodeSpec) {
            val bodies = listOf(letters(text), crate(attachTo = "letters"))
            assertEquals(payload.copy(fields = listOf(goal(text)), physics = payload.physics!!.copy(bodies = bodies)), copy.particles)
            assertEquals(source.builds.filterIsInstance<Build.Sim>(), copy.builds.filterIsInstance<Build.Sim>())
            assertEquals(listOf(goal(text).copy(strength = 2.0)), copy.particlesAt(2).fields)
        }
        assertLinkedTo("word-copy", dustPastedWithout(emptySet(), text("word"), source))

        val store = storeOf(text("word"), source)
        store.mustEdit("Duplicate") { DeckStructureEdits.duplicateNodes(it, "s", listOf("dust")).first }
        assertLinkedTo("word", store.document.slides.first().nodes.single { it.id == "dust-copy" })
    }

    @Test
    fun `deleting another element leaves the particles as they are`() {
        val payload = ParticlesPayload(
            emitters = listOf(emitter),
            fields = listOf(goal("word")),
            physics = ParticlePhysics(bodies = listOf(letters("word"))),
        )
        val dust = system(payload, strength("goal"), release("letters"), change(2, ParticlesPayload(fields = listOf(goal("word"), wind))))
        assertEquals(dust, dustAfterDeleting("card", text("word"), box("card"), dust))
    }

    @Test
    fun `a return slide keeps its particles without a text that had left when its hub is deleted`() {
        val physics = ParticlePhysics(bodies = listOf(letters("title"), crate()))
        val leaving = text("title").copy(builds = listOf(Build.Exit(beat = 1, effect = "dissolve")))
        val dust = system(
            ParticlesPayload(emitters = listOf(emitter), fields = listOf(goal("title"), wind), physics = physics),
            strength("goal"),
            release("letters"),
            release("crate"),
        )
        val store = storeOf(leaving, dust)
        store.mustEdit("Add return") { doc -> doc.copy(slides = doc.slides + SlideSpec(id = "return", reprise = "s")) }
        store.mustEdit("Delete slide") { DeckSlideEdits.deleteSlide(it, "s").first }

        val kept = store.particlesOn("return")
        assertEquals(listOf(wind), kept.particles?.fields)
        assertEquals(listOf(crate()), kept.particles?.physics?.bodies)
        assertEquals(listOf("crate"), kept.builds.map { (it as Build.Sim).target })
    }

    @Test
    fun `a return slide keeps the aim of its particles at a text that is still there when its hub is deleted`() {
        val store = storeOf(text("title"), system(ParticlesPayload(emitters = listOf(emitter), fields = listOf(goal("title")))))
        store.mustEdit("Add return") { doc -> doc.copy(slides = doc.slides + SlideSpec(id = "return", reprise = "s")) }
        store.mustEdit("Delete slide") { DeckSlideEdits.deleteSlide(it, "s").first }
        assertEquals(listOf(goal("title")), store.particlesOn("return").particles?.fields)
    }
}

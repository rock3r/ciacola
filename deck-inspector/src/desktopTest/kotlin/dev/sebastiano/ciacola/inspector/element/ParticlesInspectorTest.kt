package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticleFieldSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The particles inspector edits the whole slide's simulation settings, never a beat's change build. */
class ParticlesInspectorTest {

    private fun controller(): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val doc = DeckDocument(
            id = "p",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "sparks",
                            particles = ParticlesPayload(
                                emitters = listOf(ParticleEmitterSpec(id = "a", rate = 10.0), ParticleEmitterSpec(id = "b", rate = 20.0)),
                                fields = listOf(ParticleFieldSpec(id = "swirl", kind = "turbulence")),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 1)
        c.selectNode("sparks")
        return store to c
    }

    private fun sparks(store: DeckDocumentStore) = store.document.slides.first().nodes.first()

    @Test
    fun `edits on a later beat still change the base node and are undoable`() {
        val (store, c) = controller()
        assertTrue(c.editParticles("Reseed") { it.copy(seed = it.seed + 1) })
        assertEquals(2, sparks(store).particles?.seed)
        assertTrue(sparks(store).builds.none { it is Build.Change }, "no change build on beat 1")
        store.undo()
        assertEquals(1, sparks(store).particles?.seed)
    }

    @Test
    fun `emitter and field edits touch only the picked entry`() {
        val (store, c) = controller()
        c.editParticles("Rate") { p -> p.withEmitter(1) { it.copy(rate = 99.0) } }
        c.editParticles("Strength") { p -> p.withField(0) { it.copy(strength = 0.5) } }
        val p = sparks(store).particles!!
        assertEquals(listOf(10.0, 99.0), p.emitters.map { it.rate })
        assertEquals(0.5, p.fields.single().strength)
        // Out-of-range picks change nothing.
        c.editParticles("Rate") { q -> q.withEmitter(5) { it.copy(rate = 1.0) } }
        assertEquals(listOf(10.0, 99.0), sparks(store).particles!!.emitters.map { it.rate })
    }
}

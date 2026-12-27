package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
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
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The particles inspector edits the whole slide's simulation settings, never a beat's change build. */
@OptIn(ExperimentalTestApi::class)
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

    private fun DocumentElementInspectorController.editSparks(label: String, transform: (ParticlesPayload) -> ParticlesPayload) =
        editParticles(label, target = nodeEditTarget(listOf("sparks")), transform = transform)

    @Test
    fun `edits on a later beat still change the base node and are undoable`() {
        val (store, c) = controller()
        assertTrue(c.editSparks("Reseed") { it.copy(seed = it.seed + 1) })
        assertEquals(2, sparks(store).particles?.seed)
        assertTrue(sparks(store).builds.none { it is Build.Change }, "no change build on beat 1")
        store.undo()
        assertEquals(1, sparks(store).particles?.seed)
    }

    @Test
    fun `emitter and field edits touch only the picked entry`() {
        val (store, c) = controller()
        c.editSparks("Rate") { p -> p.withEmitter("b") { it.copy(rate = 99.0) } }
        c.editSparks("Strength") { p -> p.withField("swirl") { it.copy(strength = 0.5) } }
        val p = sparks(store).particles!!
        assertEquals(listOf(10.0, 99.0), p.emitters.map { it.rate })
        assertEquals(0.5, p.fields.single().strength)
        // An emitter that is gone changes nothing.
        c.editSparks("Rate") { q -> q.withEmitter("gone") { it.copy(rate = 1.0) } }
        assertEquals(listOf(10.0, 99.0), sparks(store).particles!!.emitters.map { it.rate })
    }

    /** Types a rate for emitter `a` without saving it, then runs [change]. */
    private fun ComposeUiTest.typeRateThen(c: DocumentElementInspectorController, change: ComposeUiTest.() -> Unit) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        val rate = onNodeWithTag("ciacola-scrub-input-ciacola-particles-emitter-rate", useUnmergedTree = true)
        rate.performClick()
        rate.performTextReplacement("55")
        waitForIdle()
        change()
        waitForIdle()
    }

    @Test
    fun `a typed rate stays with its emitter when another one takes its place`() = runComposeUiTest {
        val (store, c) = controller()
        typeRateThen(c) {
            runOnIdle {
                // As a reload of the deck file does when somebody added an emitter in front.
                c.editSparks("Add emitter") { it.copy(emitters = listOf(ParticleEmitterSpec(id = "new", rate = 5.0)) + it.emitters) }
            }
            waitForIdle()
            onNodeWithTag("ciacola-scrub-input-ciacola-particles-emitter-rate", useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        }
        assertEquals(mapOf("new" to 5.0, "a" to 55.0, "b" to 20.0), sparks(store).particles!!.emitters.associate { it.id to it.rate })
    }

    @Test
    fun `a reload that adds an emitter and a field in front keeps the shown ones`() = runComposeUiTest {
        val (store, c) = controller()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        runOnIdle {
            val document = store.document
            val slide = document.slides.single()
            val p = sparks(store).particles!!
            val changed = p.copy(
                emitters = listOf(ParticleEmitterSpec(id = "new", rate = 5.0)) + p.emitters,
                fields = listOf(ParticleFieldSpec(id = "wind", kind = "turbulence")) + p.fields,
            )
            store.applyExternalChange(document.copy(slides = listOf(slide.copy(nodes = listOf(sparks(store).copy(particles = changed))))))
        }
        waitForIdle()
        for ((tag, value) in listOf("emitter-rate" to "55", "field-strength" to "0.25")) {
            val field = onNodeWithTag("ciacola-scrub-input-ciacola-particles-$tag", useUnmergedTree = true)
            field.performClick()
            field.performTextReplacement(value)
            field.performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
        }
        val p = sparks(store).particles!!
        assertEquals(mapOf("new" to 5.0, "a" to 55.0, "b" to 20.0), p.emitters.associate { it.id to it.rate })
        assertEquals(mapOf("wind" to 1.0, "swirl" to 0.25), p.fields.associate { it.id to it.strength })
    }

    @Test
    fun `a typed rate stays with its emitter when another one is picked`() = runComposeUiTest {
        val (store, c) = controller()
        typeRateThen(c) {
            onNodeWithTag("ciacola-particles-emitter", useUnmergedTree = true).performMouseInput { click() }
            waitForIdle()
            onAllNodesWithText("B").let { it[it.fetchSemanticsNodes().lastIndex] }.performClick()
        }
        assertEquals(listOf(55.0, 20.0), sparks(store).particles!!.emitters.map { it.rate })
    }

    @Test
    fun `a note says that only the first of several selected systems changes`() = runComposeUiTest {
        val system = { id: String -> NodeSpec(id = id, particles = ParticlesPayload()) }
        val doc = DeckDocument(id = "p", slides = listOf(SlideSpec(id = "s1", nodes = listOf(system("sparks"), system("smoke")))))
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("sparks")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-particles-first-only-note", useUnmergedTree = true).assertDoesNotExist()

        runOnIdle { c.selectNodes(setOf("sparks", "smoke"), primaryId = "sparks") }
        waitForIdle()
        onNodeWithTag("ciacola-particles-first-only-note", useUnmergedTree = true)
            .assertTextEquals("Only the first selected particle system changes.")
        press(onNodeWithTag("ciacola-particles-reseed", useUnmergedTree = true))
        assertEquals(listOf(2, 1), store.document.slides.single().nodes.map { it.particles?.seed })
    }

    @Test
    fun `a repelling force can be typed and stepped`() = runComposeUiTest {
        val (store, c) = controller()
        c.editSparks("Repel") { it.copy(fields = listOf(ParticleFieldSpec(id = "push", kind = "attractor", force = -5.0))) }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        val force = onNodeWithTag("ciacola-scrub-input-ciacola-particles-field-force", useUnmergedTree = true)
        force.performClick()
        force.performKeyInput { pressKey(Key.DirectionUp) }
        waitForIdle()
        assertEquals(-4.0, sparks(store).particles!!.fields.single().force, "one step up from -5")

        force.performTextReplacement("-2.5")
        force.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(-2.5, sparks(store).particles!!.fields.single().force)
    }
}

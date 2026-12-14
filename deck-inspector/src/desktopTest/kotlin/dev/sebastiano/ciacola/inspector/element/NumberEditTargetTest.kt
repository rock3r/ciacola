package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.RepeatRamp
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * A number typed in a Design section field and saved only after the selection moves goes to the node
 * it was typed for, never to the newly selected one (#504 review). One test per field kind that the
 * number style change made a field: repeat, particles, loupe and specimen parameters.
 */
@OptIn(ExperimentalTestApi::class)
class NumberEditTargetTest {

    private val specimens = deckSpecimens {
        specimen("demo.shader", "Demo Shader") {
            uniformFloat(name = "intensity", default = 0.5f, range = 0f..1f, step = 0.05f, label = "Intensity")
            content {}
        }
    }

    private fun setup(a: NodeSpec, b: NodeSpec): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val doc = DeckDocument(id = "targets", slides = listOf(SlideSpec(id = "s1", nodes = listOf(a, b))))
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store, specimens = specimens)
        controller.selectLocation("s1", 0)
        controller.selectNode("a")
        return store to controller
    }

    private fun node(id: String, block: NodeSpec.() -> NodeSpec) =
        NodeSpec(id = id, frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0)).block()

    /** A shape, so a node that only adds `repeat` still has the one payload a node needs. */
    private val rect = ShapePayload(geometry = ShapeGeometry.Rect)

    /** A lens over its own text child, as a loupe must be. */
    private fun lens(id: String) = LoupePayload(
        target = "$id-target",
        zoom = 2.0,
        children = listOf(NodeSpec(id = "$id-target", text = TextPayload(value = RichTextValue.Plain("zoom me")))),
    )

    private fun DeckDocumentStore.node(id: String) = document.slides.single().nodes.first { it.id == id }

    /** Types [text] into the field [tag] of node `a`, selects `b` without saving, then presses nothing more. */
    private fun ComposeUiTest.typeThenSelectOther(controller: DocumentElementInspectorController, tag: String, text: String) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        val field = onNodeWithTag("ciacola-scrub-input-$tag", useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement(text)
        waitForIdle()
        runOnIdle { controller.selectNode("b") }
        waitForIdle()
        // Whatever the field holds now belongs to `b`; leaving it must not write `a`'s edit again.
        onNodeWithTag("ciacola-scrub-input-$tag", useUnmergedTree = true).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
    }

    @Test
    fun `a repeat edit goes to the node it was typed for`() = runComposeUiTest {
        val (store, c) = setup(
            node("a") { copy(shape = rect, repeat = RepeatSpec(opacity = RepeatRamp(to = 1.0))) },
            node("b") { copy(shape = rect, repeat = RepeatSpec(opacity = RepeatRamp(to = 1.0))) },
        )
        typeThenSelectOther(c, "ciacola-repeat-opacity", "40")
        assertEquals(0.4, store.node("a").repeat?.opacity?.to)
        assertEquals(1.0, store.node("b").repeat?.opacity?.to, "The newly selected node is unchanged")
    }

    @Test
    fun `a particles edit goes to the node it was typed for`() = runComposeUiTest {
        val (store, c) = setup(
            node("a") { copy(particles = ParticlesPayload(drag = 0.0)) },
            node("b") { copy(particles = ParticlesPayload(drag = 0.0)) },
        )
        typeThenSelectOther(c, "ciacola-particles-drag", "1.5")
        assertEquals(1.5, store.node("a").particles?.drag)
        assertEquals(0.0, store.node("b").particles?.drag, "The newly selected node is unchanged")
    }

    @Test
    fun `a particles pre-warm edit goes to the node it was typed for`() = runComposeUiTest {
        val (store, c) = setup(
            node("a") { copy(particles = ParticlesPayload(preRollMs = 0)) },
            node("b") { copy(particles = ParticlesPayload(preRollMs = 0)) },
        )
        typeThenSelectOther(c, "ciacola-particles-preRollMs", "500")
        assertEquals(500, store.node("a").particles?.preRollMs)
        assertEquals(0, store.node("b").particles?.preRollMs, "The newly selected node is unchanged")
    }

    @Test
    fun `a loupe edit goes to the node it was typed for`() = runComposeUiTest {
        val (store, c) = setup(
            node("a") { copy(loupe = lens("a")) },
            node("b") { copy(loupe = lens("b")) },
        )
        typeThenSelectOther(c, "ciacola-loupe-zoom", "3")
        assertEquals(3.0, store.node("a").loupe?.zoom)
        assertEquals(2.0, store.node("b").loupe?.zoom, "The newly selected node is unchanged")
    }

    @Test
    fun `a specimen parameter edit goes to the node it was typed for`() = runComposeUiTest {
        val params = mapOf("intensity" to JsonPrimitive(0.5))
        val (store, c) = setup(
            node("a") { copy(specimen = SpecimenPayload(ref = "demo.shader", params = params)) },
            node("b") { copy(specimen = SpecimenPayload(ref = "demo.shader", params = params)) },
        )
        typeThenSelectOther(c, "specimen-param-intensity", "0.8")
        fun intensity(id: String) = store.node(id).specimen?.params?.get("intensity")?.jsonPrimitive?.content?.toDouble() ?: Double.NaN
        assertEquals(0.8, intensity("a"), 1e-6)
        assertEquals(0.5, intensity("b"), 1e-6, "The newly selected node is unchanged")
    }
}

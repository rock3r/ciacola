package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/** A specimen parameter is saved on the specimen, slide and build it was edited on, and only when it changes. */
@OptIn(ExperimentalTestApi::class)
class SpecimenParamTargetTest {

    private val specimens = deckSpecimens {
        specimen("demo.shader", "Demo Shader") {
            uniformFloat(name = "intensity", default = 0.5f, range = 0f..1f, step = 0.05f, label = "Intensity")
            string(name = "caption", default = "Hello", label = "Caption")
            choice(name = "mode", default = "soft", choices = listOf("soft", "hard"), label = "Mode")
            color(name = "tint", default = Color(0xFF112233), label = "Tint")
            content {}
        }
    }

    private fun specimen(id: String) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0),
        specimen = SpecimenPayload(ref = "demo.shader", params = mapOf("intensity" to JsonPrimitive(0.5))),
    )

    private fun setup(vararg slides: SlideSpec): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val store = DeckDocumentStore(DeckDocument(id = "targets", slides = slides.toList()), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store, specimens = specimens)
        controller.selectLocation("s1", 0)
        controller.selectNode("a")
        return store to controller
    }

    private fun ComposeUiTest.typeInto(controller: DocumentElementInspectorController, tag: String, text: String) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        val field = onNodeWithTag(tag, useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement(text)
        waitForIdle()
    }

    private fun DeckDocumentStore.param(slideId: String, nodeId: String, name: String): String? =
        document.slides.single { it.id == slideId }.nodes.single { it.id == nodeId }.specimen?.params?.get(name)?.jsonPrimitive?.content

    @Test
    fun `a number typed on one slide stays there when the next slide has the same element`() = runComposeUiTest {
        val (store, c) = setup(
            SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = listOf(specimen("a"))),
            SlideSpec(id = "s2", beats = listOf(BeatSpec()), nodes = listOf(specimen("a"))),
        )
        val tag = "ciacola-scrub-input-specimen-param-intensity"
        typeInto(c, tag, "0.8")
        runOnIdle { c.selectLocation("s2", 0) }
        waitForIdle()
        // Enter saves what the field holds, so an edit kept for the new slide would show here.
        onNodeWithTag(tag, useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(0.8, store.param("s1", "a", "intensity")?.toDouble() ?: Double.NaN, 1e-6)
        assertEquals(0.5, store.param("s2", "a", "intensity")?.toDouble() ?: Double.NaN, 1e-6, "The other slide is unchanged")
    }

    @Test
    fun `typed text is saved on its own specimen when another one is selected`() = runComposeUiTest {
        val (store, c) = setup(SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = listOf(specimen("a"), specimen("b"))))
        typeInto(c, "ciacola-specimen-param-caption", "Typed for a")
        runOnIdle { c.selectNode("b") }
        waitForIdle()
        assertEquals("Typed for a", store.param("s1", "a", "caption"))
        assertEquals(null, store.param("s1", "b", "caption"), "The newly selected specimen is unchanged")
        runOnIdle { store.undo() }
        assertEquals(null, store.param("s1", "a", "caption"))
        assertFalse(store.canUndo, "The text is one undo step")
    }

    @Test
    fun `picking the choice a specimen already shows adds nothing to a later build`() {
        val (store, c) = setup(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(specimen("a"))))
        val mode = assertIs<ParamSpec.ChoiceParam>(specimens.find("demo.shader")?.param("mode"))
        c.selectLocation("s1", 1)
        c.editAllBuilds = false
        assertFalse(c.setSpecimenChoiceParam(mode, "soft"))
        assertFalse(store.canUndo)
        assertTrue(c.setSpecimenChoiceParam(mode, "hard"))
        assertEquals(1, store.document.slides.single().nodes.single().builds.size)
    }

    @Test
    fun `picking the colour a specimen already shows adds nothing to a later build`() {
        val (store, c) = setup(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(specimen("a"))))
        val tint = assertIs<ParamSpec.ColorParam>(specimens.find("demo.shader")?.param("tint"))
        c.selectLocation("s1", 1)
        c.editAllBuilds = false
        assertFalse(c.setSpecimenColorParam(tint, shownSpecimenColor(tint, null)))
        assertFalse(store.canUndo)
        assertTrue(c.setSpecimenColorParam(tint, "accent"))
        assertEquals(1, store.document.slides.single().nodes.single().builds.size)
    }
}

package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticlePhysics
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.RepeatColorRamp
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * The primary selected element can be absent on this build. The sections then show the first present
 * element, and every control must edit that one and leave the absent primary alone.
 */
@OptIn(ExperimentalTestApi::class)
class AbsentPrimaryEditsTest {

    private val specimens = deckSpecimens {
        specimen("demo.shader", "Demo Shader") {
            uniformFloat(name = "intensity", default = 0.5f, range = 0f..1f, step = 0.05f, label = "Intensity")
            boolean(name = "glow", default = false, label = "Glow")
            choice(name = "mode", default = "soft", choices = listOf("soft", "hard"), label = "Mode")
            color(name = "tint", default = Color(0xFF112233), label = "Tint")
            content {}
        }
        specimen("demo.other", "Other Demo") {
            boolean(name = "other", default = false, label = "Other")
            content {}
        }
    }

    private val frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0)
    private val entersOnBuildOne = listOf(Build.Enter(beat = 1, effect = "dissolve"))
    private val lateText = TextPayload(value = RichTextValue.Plain("Later"))
    private val rect = ShapePayload(geometry = ShapeGeometry.Rect)

    private fun shader(vararg params: Pair<String, JsonPrimitive>) = SpecimenPayload(ref = "demo.shader", params = mapOf(*params))

    /** `shown` is on every build and `late` enters on Build 1. Both are selected, `late` is the primary, and [beat] is active. */
    private fun setup(shown: NodeSpec, late: NodeSpec, beat: Int = 0): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val nodes = listOf(shown.copy(id = "shown", frame = frame), late.copy(id = "late", frame = frame, builds = entersOnBuildOne))
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes)
        val store = DeckDocumentStore(DeckDocument(id = "absent", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store, specimens = specimens)
        controller.selectLocation("s1", 1)
        controller.selectNode("shown")
        controller.selectNode("late", additive = true)
        controller.selectLocation("s1", beat)
        assertEquals("late", controller.selectedNodeId)
        return store to controller
    }

    private fun DeckDocumentStore.node(id: String) = document.slides.single().nodes.single { it.id == id }

    private fun DeckDocumentStore.param(id: String, name: String) = node(id).specimen?.params?.get(name)?.jsonPrimitive?.content

    private fun ComposeUiTest.show(controller: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.click(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().performClick()
        waitForIdle()
    }

    /** The checkbox inside the row [rowTag]. */
    private fun ComposeUiTest.checkbox(rowTag: String) =
        onNode(isToggleable() and hasAnyAncestor(hasTestTag(rowTag)), useUnmergedTree = true)

    private fun ComposeUiTest.toggle(rowTag: String) {
        checkbox(rowTag).performScrollTo().performClick()
        waitForIdle()
    }

    @Test
    fun `parameter edits reach the shown specimen when the absent primary is not one`() = runComposeUiTest {
        val (store, c) = setup(NodeSpec(id = "", specimen = shader()), NodeSpec(id = "", text = lateText))
        val late = store.node("late")
        show(c)

        click("ciacola-specimen-param-glow")
        assertEquals("true", store.param("shown", "glow"))

        val intensity = onNodeWithTag("ciacola-scrub-input-specimen-param-intensity", useUnmergedTree = true)
        intensity.performClick()
        intensity.performTextReplacement("0.8")
        intensity.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(0.8, store.param("shown", "intensity")?.toDouble() ?: Double.NaN, 1e-6)

        val declaration = specimens.find("demo.shader")
        val mode = assertIs<ParamSpec.ChoiceParam>(declaration?.param("mode"))
        val tint = assertIs<ParamSpec.ColorParam>(declaration?.param("tint"))
        runOnIdle {
            assertTrue(c.setSpecimenChoiceParam(mode, "hard"))
            assertTrue(c.setSpecimenColorParam(tint, "accent"))
        }
        assertEquals("hard", store.param("shown", "mode"))
        assertEquals("accent", store.param("shown", "tint"))
        assertEquals(late, store.node("late"), "The absent element is left alone")
    }

    @Test
    fun `parameter edits leave an absent primary of the same type alone`() = runComposeUiTest {
        val (store, c) = setup(NodeSpec(id = "", specimen = shader()), NodeSpec(id = "", specimen = shader()))
        val late = store.node("late")
        show(c)
        click("ciacola-specimen-param-glow")
        assertEquals("true", store.param("shown", "glow"))
        assertEquals(late, store.node("late"), "The absent specimen is left alone")
    }

    @Test
    fun `parameter edits never give an absent primary of another type a foreign parameter`() = runComposeUiTest {
        val (store, c) = setup(NodeSpec(id = "", specimen = shader()), NodeSpec(id = "", specimen = SpecimenPayload(ref = "demo.other")))
        val late = store.node("late")
        show(c)
        click("ciacola-specimen-param-glow")
        assertEquals("true", store.param("shown", "glow"))
        assertEquals(late, store.node("late"), "The other specimen type gains nothing")
    }

    @Test
    fun `a parameter's modified dot and reset belong to the shown specimen`() = runComposeUiTest {
        val (store, c) = setup(
            NodeSpec(id = "", specimen = shader("intensity" to JsonPrimitive(0.8))),
            NodeSpec(id = "", specimen = shader("glow" to JsonPrimitive(true))),
        )
        val late = store.node("late")
        show(c)
        onNodeWithTag("ciacola-specimen-param-glow-modified-dot", useUnmergedTree = true).assertDoesNotExist()
        click("ciacola-specimen-param-intensity-modified-dot")
        assertEquals(null, store.param("shown", "intensity"), "The dot resets the shown specimen")
        assertEquals(late, store.node("late"), "The absent specimen is left alone")
    }

    @Test
    fun `parameter edits still reach every present specimen of the same type`() = runComposeUiTest {
        val (store, c) = setup(NodeSpec(id = "", specimen = shader()), NodeSpec(id = "", specimen = shader()), beat = 1)
        assertEquals(listOf("late", "shown"), c.specimenPeerIds())
        show(c)
        click("ciacola-specimen-param-glow")
        assertEquals("true", store.param("shown", "glow"))
        assertEquals("true", store.param("late", "glow"))
    }

    @Test
    fun `repeat checkboxes edit the shown element and not the absent primary`() = runComposeUiTest {
        val (store, c) = setup(NodeSpec(id = "", shape = rect), NodeSpec(id = "", shape = rect))
        val late = store.node("late")
        show(c)
        toggle("ciacola-repeat-enabled")
        assertEquals(DefaultRepeat, store.node("shown").repeat)
        checkbox("ciacola-repeat-enabled").assertIsOn()

        toggle("ciacola-repeat-original")
        toggle("ciacola-repeat-colors")
        assertEquals(DefaultRepeat.copy(original = false, colors = null), store.node("shown").repeat)
        assertEquals(late, store.node("late"), "The absent element is left alone")
    }

    @Test
    fun `a color ramp that is turned off and on again has its own colours`() = runComposeUiTest {
        val ramp = RepeatSpec(count = 5, colors = RepeatColorRamp(from = "#112233", to = "danger"))
        val (store, c) = setup(NodeSpec(id = "", shape = rect, repeat = ramp), NodeSpec(id = "", shape = rect))
        show(c)
        toggle("ciacola-repeat-colors")
        assertEquals(null, store.node("shown").repeat?.colors)
        toggle("ciacola-repeat-colors")
        assertEquals(ramp, store.node("shown").repeat)
    }

    @Test
    fun `a repeat edit still goes to the primary alone when it is present`() = runComposeUiTest {
        val (store, c) = setup(NodeSpec(id = "", shape = rect), NodeSpec(id = "", shape = rect), beat = 1)
        show(c)
        toggle("ciacola-repeat-enabled")
        assertEquals(DefaultRepeat, store.node("late").repeat)
        assertEquals(null, store.node("shown").repeat, "The section shows and edits one element")
    }

    @Test
    fun `particle buttons and checkboxes edit the shown system and not the absent primary`() = runComposeUiTest {
        val system = ParticlesPayload(emitters = listOf(ParticleEmitterSpec(id = "a", rate = 10.0)), physics = ParticlePhysics())
        val (store, c) = setup(NodeSpec(id = "", particles = system), NodeSpec(id = "", particles = system))
        val late = store.node("late")
        show(c)
        click("ciacola-particles-reseed")
        toggle("ciacola-particles-emitter-active")
        toggle("ciacola-particles-particlesCollide")
        val edited = store.node("shown").particles
        assertEquals(system.seed + 1, edited?.seed)
        assertEquals(!system.emitters.single().active, edited?.emitters?.single()?.active)
        assertEquals(true, edited?.physics?.particlesCollide)
        assertEquals(late, store.node("late"), "The absent system is left alone")
    }

    @Test
    fun `the loupe's modified dots belong to the shown loupe`() = runComposeUiTest {
        val target = listOf(NodeSpec(id = "target", text = lateText))
        val lateTarget = listOf(NodeSpec(id = "late-target", text = lateText))
        val (_, c) = setup(
            NodeSpec(id = "", loupe = LoupePayload(target = "target", children = target, diameter = 300.0)),
            NodeSpec(id = "", loupe = LoupePayload(target = "late-target", children = lateTarget, zoom = 3.0)),
        )
        show(c)
        onNodeWithTag("ciacola-loupe-diameter-modified-dot", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-loupe-zoom-modified-dot", useUnmergedTree = true).assertDoesNotExist()
    }
}

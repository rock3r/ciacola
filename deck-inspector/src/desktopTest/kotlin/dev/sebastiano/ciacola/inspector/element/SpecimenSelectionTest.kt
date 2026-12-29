package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The Parameters section with several specimens selected: it compares and edits those of the first one's kind. */
@OptIn(ExperimentalTestApi::class)
class SpecimenSelectionTest {

    private val specimens = deckSpecimens {
        specimen("demo.shader", "Demo Shader") {
            uniformFloat(name = "intensity", default = 0.5f, range = 0f..1f, step = 0.05f, label = "Intensity")
            boolean(name = "glow", default = false, label = "Glow")
            string(name = "caption", default = "Hello", label = "Caption")
            choice(name = "mode", default = "soft", choices = listOf("soft", "hard"), label = "Mode")
            color(name = "tint", default = Color(0xFF1122AA), label = "Tint")
            content {}
        }
        specimen("demo.other", "Other Demo") {
            uniformFloat(name = "intensity", default = 0.1f, range = 0f..1f, step = 0.05f, label = "Intensity")
            content {}
        }
    }

    private val changed = mapOf(
        "intensity" to JsonPrimitive(0.8),
        "glow" to JsonPrimitive(true),
        "caption" to JsonPrimitive("Bye"),
        "mode" to JsonPrimitive("hard"),
        "tint" to JsonPrimitive("accent"),
    )

    private fun shader(id: String, params: Map<String, JsonElement> = emptyMap()) =
        NodeSpec(id = id, specimen = SpecimenPayload(ref = "demo.shader", params = params))

    /** Shows a slide with [nodes] all selected, the first one first, on build [beat]. */
    private fun ComposeUiTest.show(vararg nodes: NodeSpec, beat: Int = 0): DeckDocumentStore {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "specimens", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store, specimens = specimens)
        c.selectLocation("s1", beat)
        c.editAllBuilds = false
        c.selectNodes(nodes.map { it.id }.toSet(), primaryId = nodes.first().id)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        return store
    }

    private fun DeckDocumentStore.nodes() = document.slides.single().nodes

    private fun DeckDocumentStore.params(name: String) = nodes().map { it.specimen?.params?.get(name) }

    private fun ComposeUiTest.tagged(tag: String) = onNodeWithTag(tag, useUnmergedTree = true)

    private fun ComposeUiTest.caption() = tagged("ciacola-specimen-param-caption")

    @Test
    fun differentValuesShowMixedInEveryRow() = runComposeUiTest {
        show(shader("a"), shader("b", changed))
        tagged("ciacola-scrub-placeholder-specimen-param-intensity").assertTextEquals("Mixed")
        toggle("ciacola-specimen-param-glow").assert(mixedState)
        tagged("ciacola-specimen-param-caption-placeholder").assertTextEquals("Mixed")
        assertPickerShows("ciacola-specimen-param-mode", "Mixed")
        tagged("ciacola-specimen-param-tint-value-name").assertTextEquals("Mixed")
        press(tagged("ciacola-specimen-param-tint-token-dropdown"))
        tagged("ciacola-specimen-param-tint-hue-bar")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "233 degrees")) // the first one's #1122AA
    }

    @Test
    fun aStoredDefaultIsNotMixedWithAMissingValue() = runComposeUiTest {
        val defaults = mapOf(
            "intensity" to JsonPrimitive(0.5),
            "glow" to JsonPrimitive(false),
            "caption" to JsonPrimitive("Hello"),
            "mode" to JsonPrimitive("soft"),
            "tint" to JsonPrimitive("#1122aa"),
        )
        show(shader("a"), shader("b", defaults))
        tagged("ciacola-scrub-placeholder-specimen-param-intensity").assertDoesNotExist()
        toggle("ciacola-specimen-param-glow").assertIsOff()
        caption().assertTextEquals("Hello")
        assertPickerShows("ciacola-specimen-param-mode", "Soft")
        onNodeWithTag("ciacola-specimen-param-tint-swatch", useUnmergedTree = true).assertExists()
    }

    @Test
    fun aMixedCheckboxTurnsOnTheOnesThatAreOff() = runComposeUiTest {
        val on = shader("a", mapOf("glow" to JsonPrimitive(true)))
        val store = show(on, shader("b"), beat = 1)
        press(toggle("ciacola-specimen-param-glow"))
        toggle("ciacola-specimen-param-glow").assertIsOn()
        assertEquals(on, store.nodes().first(), "It was on already, so this build needs no change for it")
        runOnIdle { store.undo() }
        waitForIdle()
        toggle("ciacola-specimen-param-glow").assert(mixedState)
        assertFalse(store.canUndo, "One undo step")
    }

    @Test
    fun aSpecimenThatThisStepSwapsIsEditedWithTheKindItShows() = runComposeUiTest {
        val swap = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("specimen") { put("ref", "demo.shader") } })
        val swapped = NodeSpec(id = "a", specimen = SpecimenPayload(ref = "demo.other"), builds = listOf(swap))
        val store = show(swapped, shader("b"), beat = 1)
        tagged("ciacola-specimen-first-kind-note").assertDoesNotExist()
        press(toggle("ciacola-specimen-param-glow"))
        assertEquals(
            listOf<JsonElement?>(JsonPrimitive(true), JsonPrimitive(true)),
            store.nodes().map { JsonMergePatch.resolveNodeAtBeat(it, 1).specimen?.params?.get("glow") },
            "Both show the shader on this step",
        )
    }

    @Test
    fun aMixedTextIsLeftAloneWhenNothingIsTyped() {
        for (leave in listOf(Key.Tab, Key.Escape)) runComposeUiTest {
            val nodes = arrayOf(shader("a"), shader("b", changed))
            val store = show(*nodes)
            caption().performClick()
            caption().performKeyInput { pressKey(leave) }
            waitForIdle()
            assertEquals(nodes.toList(), store.nodes())
            assertFalse(store.canUndo, "No undo step")
        }
    }

    @Test
    fun escPutsTheTextBackAndKeepsTheSelection() = runComposeUiTest {
        val store = show(shader("a"))
        caption().performClick()
        caption().performTextReplacement("Typed")
        waitForIdle()
        // Held: the repeats must not clear the selection.
        caption().performKeyInput {
            keyDown(Key.Escape)
            advanceEventTime(1_000)
            keyUp(Key.Escape)
        }
        waitForIdle()
        caption().assertTextEquals("Hello") // The row is still there, so the element is still selected.
        caption().performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        assertFalse(store.canUndo, "Nothing was saved")
    }

    @Test
    fun theTextOfTheFirstOneCanBeTypedForAll() = runComposeUiTest {
        val store = show(shader("a", mapOf("caption" to JsonPrimitive("Hi"))), shader("b", changed))
        caption().performClick()
        caption().performTextInput("Hi")
        caption().performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        assertEquals(listOf<JsonElement?>(JsonPrimitive("Hi"), JsonPrimitive("Hi")), store.params("caption"))
        caption().assertTextEquals("Hi")
    }

    @Test
    fun theDotResetsAValueThatOnlyTheSecondOneChanged() = runComposeUiTest {
        val other = NodeSpec(id = "c", specimen = SpecimenPayload(ref = "demo.other", params = mapOf("intensity" to JsonPrimitive(0.9))))
        val store = show(shader("a"), shader("b", changed), other)
        press(tagged("ciacola-specimen-param-intensity-modified-dot"))
        assertEquals(listOf(null, null, JsonPrimitive(0.9)), store.params("intensity"))
        runOnIdle { store.undo() }
        assertEquals(listOf(null, JsonPrimitive(0.8), JsonPrimitive(0.9)), store.params("intensity"))
        assertFalse(store.canUndo, "One undo step")
    }

    @Test
    fun aNoteSaysThatOnlyTheFirstKindChanges() = runComposeUiTest {
        // The other kind has another intensity, which is not compared.
        show(shader("a"), shader("b"), NodeSpec(id = "c", specimen = SpecimenPayload(ref = "demo.other")))
        tagged("ciacola-specimen-first-kind-note").assertTextEquals("Only the specimens of the first selected kind change.")
        tagged("ciacola-scrub-placeholder-specimen-param-intensity").assertDoesNotExist()
    }

    @Test
    fun specimensOfOneKindNeedNoNote() = runComposeUiTest {
        show(shader("a"), shader("b"), NodeSpec(id = "c"))
        tagged("ciacola-specimen-first-kind-note").assertDoesNotExist()
    }
}

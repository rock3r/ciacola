package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/** The Colors section edits `auroraFill`'s colour list as theme tokens and custom colours, never as typed text. */
@OptIn(ExperimentalTestApi::class)
class ColorListInspectorTest {

    private fun aurora(args: Map<String, JsonElement> = emptyMap()) = Build.Emphasis(
        beat = 1,
        effect = TextGlyphPresetDeclarations.AURORA_FILL,
        by = DeliveryBy.Word,
        durationMs = 2000,
        args = args,
    )

    private fun deckWith(build: Build): DeckDocument {
        val doc = TimelineFixtures.deck()
        return doc.copy(
            slides = doc.slides.map { slide ->
                slide.copy(nodes = slide.nodes.map { if (it.id == "s1:prose") it.copy(builds = listOf(build)) else it })
            },
        )
    }

    private fun DocumentTimelineController.build() =
        store.document.slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds.single()

    private fun DocumentTimelineController.colors(): String? =
        BuildEffectEdits.argsOf(build())[TextGlyphPresetDeclarations.AURORA_COLORS]?.jsonPrimitive?.content

    private fun ComposeUiTest.show(build: Build): DocumentTimelineController {
        val controller = TimelineFixtures.controller(deckWith(build))
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" }
        controller.selectTrack(track.trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 900.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.node(tag: String) = onNodeWithTag(tag, useUnmergedTree = true).also { it.performScrollTo() }

    @Test
    fun `a legacy list shows one row per colour, with a hex field only for custom colours`() = runComposeUiTest {
        show(aurora(mapOf("colors" to JsonPrimitive("accent, secondary, #7CE0C3"))))
        node("ciacola-animate-section-track-colors").assertIsDisplayed()
        node("ciacola-track-colors-0-swatch").assertIsDisplayed()
        node("ciacola-track-colors-2-hex").assertIsDisplayed()
        onNodeWithTag("ciacola-track-colors-0-hex", useUnmergedTree = true).assertDoesNotExist()
        // Three is the most; the up button of the first and the down button of the last do nothing.
        node("ciacola-track-colors-add").assertIsNotEnabled()
        node("ciacola-track-colors-0-up").assertIsNotEnabled()
        node("ciacola-track-colors-2-down").assertIsNotEnabled()
        // The comma-separated text is never offered as a typed argument.
        onNodeWithTag("ciacola-effect-arg-colors", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `adding, reordering, removing and typing a custom colour each edit the list in one undo step`() = runComposeUiTest {
        val controller = show(aurora())
        node("ciacola-track-colors-1-remove").assertIsNotEnabled()

        node("ciacola-track-colors-add").performClick()
        waitForIdle()
        assertEquals("accent, secondary, positive", controller.colors())

        node("ciacola-track-colors-2-up").performClick()
        waitForIdle()
        assertEquals("accent, positive, secondary", controller.colors())

        node("ciacola-track-colors-0-remove").performClick()
        waitForIdle()
        assertEquals("positive, secondary", controller.colors())

        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertEquals("accent, positive, secondary", controller.colors())

        // A custom hex replaces the entry; Enter commits it.
        runOnIdle {
            controller.applyDocumentMutation("Set custom", useActiveGesture = false) { d ->
                DocumentTimelineAxisEdits.updateBuild(d, "s001", "s1:prose", 0) {
                    BuildEffectEdits.withArg(it, "colors", JsonPrimitive("accent, #112233"))
                }
            }
        }
        waitForIdle()
        val hex = node("ciacola-track-colors-1-hex")
        hex.performClick()
        hex.performTextReplacement("#ff9f0a")
        hex.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("accent, #FF9F0A", controller.colors())

        // Text that is not a colour is flagged and never written.
        hex.performClick()
        hex.performTextReplacement("orange-ish!")
        hex.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("accent, #FF9F0A", controller.colors())
    }

    @Test
    fun `the default list and Reset leave no argument behind`() = runComposeUiTest {
        val controller = show(aurora(mapOf("colors" to JsonPrimitive("secondary, accent"))))
        node("ciacola-track-colors-reset").performClick()
        waitForIdle()
        assertNull(controller.colors())
        onNodeWithTag("ciacola-track-colors-reset", useUnmergedTree = true).assertDoesNotExist()
        // Swapping back to the default order also removes the argument.
        val spec = ColorListEdits.specFor(controller.build())!!
        val swapped = ColorListEdits.withEntries(aurora(), spec, dev.sebastiano.ciacola.document.ColorListArg.parse("secondary, accent"))
        assertEquals("secondary, accent", BuildEffectEdits.argsOf(swapped)["colors"]?.jsonPrimitive?.content)
        val back = ColorListEdits.withEntries(swapped, spec, dev.sebastiano.ciacola.document.ColorListArg.parse("accent,secondary"))
        assertTrue("colors" !in BuildEffectEdits.argsOf(back))
    }

    @Test
    fun `fade in and out and seamless are typed arguments, and a legacy fade feeds both`() = runComposeUiTest {
        val controller = show(aurora(mapOf("fade" to JsonPrimitive(0.3))).copy(repeat = BuildRepeat.Loop))
        node("ciacola-scrub-input-effect-arg-fadeIn").assertIsDisplayed()
        node("ciacola-scrub-input-effect-arg-fadeOut").assertIsDisplayed()
        onNodeWithTag("ciacola-scrub-input-effect-arg-fade", useUnmergedTree = true).assertDoesNotExist()

        val fadeIn = node("ciacola-scrub-input-effect-arg-fadeIn")
        fadeIn.performClick()
        fadeIn.performTextReplacement("0.05")
        fadeIn.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        val args = BuildEffectEdits.argsOf(controller.build())
        assertEquals(0.05, args["fadeIn"]!!.jsonPrimitive.content.toDouble(), 1e-6)
        assertEquals(0.3, args["fadeOut"]!!.jsonPrimitive.content.toDouble(), 1e-6, "the other side keeps the legacy share")
        assertTrue("fade" !in args, "the legacy share is expanded on edit")
    }
}

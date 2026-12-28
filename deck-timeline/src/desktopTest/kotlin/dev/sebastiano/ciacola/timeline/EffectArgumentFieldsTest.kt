package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive

/** A build effect's numeric arguments are typed fields with a unit, scrubbed by dragging their label. */
@OptIn(ExperimentalTestApi::class)
class EffectArgumentFieldsTest {

    private fun deckWith(build: Build): DeckDocument {
        val doc = TimelineFixtures.deck()
        return doc.copy(
            slides = doc.slides.map { slide ->
                slide.copy(nodes = slide.nodes.map { if (it.id == "s1:prose") it.copy(builds = listOf(build)) else it })
            },
        )
    }

    private fun DocumentTimelineController.args() =
        store.document.slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds.single().let(BuildEffectEdits::argsOf)

    private fun ComposeUiTest.show(build: Build = Build.Enter(beat = 1, effect = "fadeMove", durationMs = 300)): DocumentTimelineController {
        val controller = TimelineFixtures.controller(deckWith(build))
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" }
        controller.selectTrack(track.trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 700.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.distanceInput() =
        onNodeWithTag("ciacola-scrub-input-effect-arg-distance", useUnmergedTree = true).also { it.performScrollTo() }

    @Test
    fun `Distance is a typed field with its unit, and typing sets the argument in one undo step`() = runComposeUiTest {
        val controller = show()
        val input = distanceInput()
        input.assertIsDisplayed().assertTextEquals("96")
        val inArgs = hasAnyAncestor(hasTestTag("ciacola-track-effect-args"))
        onNode(hasText("px") and inArgs, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-effect-arg-distance-slider", useUnmergedTree = true).assertDoesNotExist()

        input.performClick()
        input.performTextReplacement("120")
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(120.0, controller.args()["distance"]?.jsonPrimitive?.doubleOrNull)
        // The value differs from the default, so the modified dot shows.
        onNodeWithTag("ciacola-effect-arg-distance-modified-dot", useUnmergedTree = true).assertIsDisplayed()

        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertTrue("distance" !in controller.args(), "one undo step removes the typed value")
    }

    @Test
    fun `a typed value outside the range is flagged, never clamped into the document`() = runComposeUiTest {
        val controller = show()
        val input = distanceInput()
        input.performClick()
        input.performTextReplacement("5000")
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertTrue("distance" !in controller.args(), "an out-of-range entry changes nothing")
        assertTrue(SemanticsProperties.Error in input.fetchSemanticsNode().config, "the field shows the error")
    }

    @Test
    fun `a full-range integer argument takes nine and ten digit values and both extremes`() = runComposeUiTest {
        val controller = show(Build.Enter(beat = 1, effect = "keyboard", durationMs = 300))
        val input = onNodeWithTag("ciacola-scrub-input-effect-arg-seed", useUnmergedTree = true).also { it.performScrollTo() }
        for (typed in listOf("123456789", Int.MAX_VALUE.toString(), Int.MIN_VALUE.toString())) {
            input.performClick()
            input.performTextReplacement(typed)
            input.assertTextEquals(typed)
            input.performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            assertEquals(typed.toInt(), controller.args()["seed"]?.jsonPrimitive?.content?.toInt(), "Seed takes $typed")
        }
    }

    @Test
    fun `a field with a narrow range keeps the default digit limit`() = runComposeUiTest {
        val controller = show()
        val input = distanceInput()
        input.performClick()
        input.performTextReplacement("12345678")
        // Eight digits are more than Distance (0..1920 px) ever needs, so the edit does not go in.
        input.assertTextEquals("96")
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertTrue("distance" !in controller.args())
    }

    @Test
    fun `Up steps Distance by a round share of its range`() = runComposeUiTest {
        val controller = show()
        val input = distanceInput()
        input.performClick()
        input.performKeyInput { pressKey(Key.DirectionUp) }
        waitForIdle()
        // 0..1920 px steps by 20.
        assertEquals(116.0, controller.args()["distance"]?.jsonPrimitive?.doubleOrNull)
    }

    @Test
    fun `dragging the Distance label scrubs it in one undo step`() = runComposeUiTest {
        val controller = show()
        distanceInput()
        val undoDepth = controller.store.undoHistoryLabels().size
        onNodeWithTag("ciacola-scrub-label-effect-arg-distance", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            repeat(4) {
                moveBy(Offset(15f, 0f))
                advanceEventTime(30)
            }
            release()
        }
        waitForIdle()
        val distance = controller.args()["distance"]?.jsonPrimitive?.doubleOrNull ?: 96.0
        assertTrue(distance > 96.0, "the drag raised the distance, was $distance")
        assertEquals(undoDepth + 1, controller.store.undoHistoryLabels().size, "the whole drag is one undo step")
    }

    @Test
    fun `dragging inside the Distance field selects text and leaves the value alone`() = runComposeUiTest {
        val controller = show()
        val undoDepth = controller.store.undoHistoryLabels().size
        distanceInput().performMouseInput {
            moveTo(centerRight - Offset(4f, 0f))
            press()
            advanceEventTime(50)
            repeat(4) {
                moveBy(Offset(-15f, 0f))
                advanceEventTime(30)
            }
            release()
        }
        waitForIdle()
        assertTrue("distance" !in controller.args(), "a drag inside the field never scrubs it")
        assertEquals(undoDepth, controller.store.undoHistoryLabels().size, "and adds no undo step")
    }

    @Test
    fun `every numeric argument of an effect is a field, not a slider`() = runComposeUiTest {
        val build = Build.Enter(beat = 1, effect = "zoom", durationMs = 300)
        val decl = BuildEffectEdits.editableArgs(assertNotNullDecl("zoom"), build)
        show(build)
        val numeric = decl.filter { it is ParamSpec.FloatParam || it is ParamSpec.IntParam }
        assertTrue(numeric.size >= 5, "zoom declares several numeric arguments")
        for (spec in numeric) {
            onNodeWithTag("ciacola-scrub-input-effect-arg-${spec.name}", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            onNodeWithTag("ciacola-effect-arg-${spec.name}-slider", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    private fun ComposeUiTest.assertScaleFields(start: String?, end: String?) {
        for ((name, value) in listOf("fromScale" to start, "toScale" to end)) {
            val field = onNodeWithTag("ciacola-scrub-input-effect-arg-$name", useUnmergedTree = true)
            if (value == null) field.assertDoesNotExist() else field.performScrollTo().assertTextEquals(value)
        }
    }

    @Test
    fun `a zoom enter shows the scale it starts from`() = runComposeUiTest {
        show(Build.Enter(beat = 1, effect = "zoom", durationMs = 300))
        assertScaleFields(start = "0.01", end = null)
    }

    @Test
    fun `a zoom exit shows the scale it ends at`() = runComposeUiTest {
        show(Build.Exit(beat = 1, effect = "zoom", durationMs = 300))
        assertScaleFields(start = null, end = "0.01")
    }

    @Test
    fun `a zoom that already sets the scale at rest still shows it`() = runComposeUiTest {
        show(Build.Enter(beat = 1, effect = "zoom", durationMs = 300, args = mapOf("toScale" to JsonPrimitive(1.5))))
        assertScaleFields(start = "0.01", end = "1.5")
    }

    @Test
    fun `an enter hides the arguments that only an emphasis plays`() = runComposeUiTest {
        show(Build.Enter(beat = 1, effect = "focusPull", durationMs = 300))
        onNodeWithTag("ciacola-scrub-input-effect-arg-radius", useUnmergedTree = true).assertExists()
        for (name in listOf("restOpacity", "focusFrom", "focusTo", "focusWidth")) {
            onNodeWithTag("ciacola-scrub-input-effect-arg-$name", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun `an emphasis shows the arguments that only it plays`() = runComposeUiTest {
        show(Build.Emphasis(beat = 1, effect = "focusPull", durationMs = 300))
        onNodeWithTag("ciacola-scrub-input-effect-arg-focusWidth", useUnmergedTree = true).assertExists()
    }

    private fun ComposeUiTest.assertUnsetColor(name: String, color: String) {
        onNodeWithTag("ciacola-track-tint-$name-swatch", useUnmergedTree = true).performScrollTo()
            .assert(hasContentDescription(": $color", substring = true))
    }

    @Test
    fun `an unset color shows the color that plays`() = runComposeUiTest {
        show(Build.Emphasis(beat = 1, effect = "depthStack", durationMs = 300))
        assertUnsetColor("nearColor", "accent")
        assertUnsetColor("farColor", "#1A1426")
    }

    @Test
    fun `the light color of a sheen can be set`() = runComposeUiTest {
        val controller = show(Build.Emphasis(beat = 1, effect = "sheen", durationMs = 300))
        assertUnsetColor("highlightColor", "#FFFFFF")
        val field = onNodeWithTag("ciacola-track-tint-highlightColor-field", useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement("#ff0000")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(JsonPrimitive("#FF0000"), controller.args()["highlightColor"])
    }

    @Test
    fun `undo names an argument as its row does`() = runComposeUiTest {
        val controller = show(Build.Emphasis(beat = 1, effect = "wave", durationMs = 300)) // Its "amplitude" shows as Lift, in em.
        val input = onNodeWithTag("ciacola-scrub-input-effect-arg-amplitude", useUnmergedTree = true).also { it.performScrollTo() }
        input.performTextReplacement("0.5")
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("Set lift", controller.store.undoLabel)

        onNodeWithTag("ciacola-effect-arg-amplitude-modified-dot", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("Reset lift", controller.store.undoLabel)
    }

    @Test
    fun `resetting from the modified dot clears the argument`() = runComposeUiTest {
        val controller = show()
        runOnIdle {
            controller.applyDocumentMutation("Set distance", useActiveGesture = false) { doc ->
                DocumentTimelineAxisEdits.setEffectArg(doc, "s001", "s1:prose", 0, "distance", JsonPrimitive(300.0))
            }
        }
        waitForIdle()
        distanceInput().assertTextEquals("300")
        onNodeWithTag("ciacola-effect-arg-distance-modified-dot", useUnmergedTree = true).performClick()
        waitForIdle()
        assertTrue("distance" !in controller.args())
        distanceInput().assertTextEquals("96")
    }

    private fun assertNotNullDecl(id: String) =
        requireNotNull(dev.sebastiano.ciacola.document.BuildEffectRegistry.Standard.find(id)) { "$id is declared" }
}

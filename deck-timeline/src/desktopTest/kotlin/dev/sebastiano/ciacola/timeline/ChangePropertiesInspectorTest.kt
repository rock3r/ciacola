package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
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
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The Animate inspector's Changes section edits what a Change build moves, one undo step per edit (#486). */
@OptIn(ExperimentalTestApi::class)
class ChangePropertiesInspectorTest {

    private fun deckWith(build: Build): DeckDocument {
        val doc = TimelineFixtures.deck()
        return doc.copy(
            slides = doc.slides.map { slide ->
                slide.copy(nodes = slide.nodes.map { if (it.id == "s1:prose") it.copy(builds = listOf(build)) else it })
            },
        )
    }

    private fun DocumentTimelineController.build(): Build =
        store.document.slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds.single()

    private fun DocumentTimelineController.set(): JsonObject = (build() as Build.Change).set

    /** The build's bar on the timeline, as the timeline draws it from the document. */
    private fun DocumentTimelineController.bar(): TimelineBlockBar {
        val ref = snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" }
        return snapshot.snapshot.tracks.flatMap { it.blocks }.single { it.trackId == ref.trackId }
    }

    private fun ComposeUiTest.show(set: JsonObject): DocumentTimelineController {
        val controller = TimelineFixtures.controller(deckWith(Build.Change(beat = 1, set = set, durationMs = 400)))
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" }
        controller.selectTrack(track.trackId)
        setKeymapContent {
            // Studio's timeline follows the store this way, so an undo re-plans the bars too.
            LaunchedEffect(controller) { controller.keepSnapshotInSync() }
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.node(tag: String) = onNodeWithTag(tag, useUnmergedTree = true).also { it.performScrollTo() }

    private fun ComposeUiTest.type(tag: String, text: String) {
        val field = node("ciacola-scrub-input-$tag")
        field.performClick()
        field.performTextReplacement(text)
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
    }

    @Test
    fun `each changed property has a row, and other changes show by name`() = runComposeUiTest {
        show(
            buildJsonObject {
                put("opacity", 0.5)
                put("scale", buildJsonObject { put("x", 1.2); put("y", 0.8) })
                put("text", buildJsonObject { put("value", "Another line") })
            },
        )
        node("ciacola-animate-section-track-changes").assertIsDisplayed()
        node("ciacola-change-prop-opacity").assertIsDisplayed()
        node("ciacola-scrub-field-change-scale-0").assertIsDisplayed()
        node("ciacola-scrub-field-change-scale-1").assertIsDisplayed()
        node("ciacola-change-other-text").assertIsDisplayed()
    }

    @Test
    fun `typing, removing and adding a property each edit the build in one undo step`() = runComposeUiTest {
        val controller = show(buildJsonObject { put("opacity", 0.5) })

        type("change-opacity-0", "20")
        assertEquals(JsonPrimitive(0.2), controller.set()["opacity"])

        node("ciacola-change-add").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-change-add-rotation", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(JsonPrimitive(0.0), controller.set()["rotation"], "A new property starts where the element is")

        type("change-rotation-0", "-30")
        assertEquals(JsonPrimitive(-30.0), controller.set()["rotation"])

        node("ciacola-change-prop-opacity-remove").performClick()
        waitForIdle()
        assertEquals(setOf("rotation"), controller.set().keys)

        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertEquals(setOf("opacity", "rotation"), controller.set().keys, "Undo restores the removed property")
        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertEquals(JsonPrimitive(0.0), controller.set()["rotation"], "Undo restores the typed value in one step")
    }

    @Test
    fun `picking an effect replaces the change and keeps its step and timing, in one undo step`() = runComposeUiTest {
        val controller = show(buildJsonObject { put("opacity", 0.5) })
        node("ciacola-track-effect").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-group-exit", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-exit-dissolve", useUnmergedTree = true).performClick()
        waitForIdle()

        val exit = assertIs<Build.Exit>(controller.build())
        assertEquals("dissolve", exit.effect)
        assertEquals(1, exit.beat)
        assertEquals(400, exit.durationMs)

        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertEquals(JsonPrimitive(0.5), assertIs<Build.Change>(controller.build()).set["opacity"])
    }

    @Test
    fun `an effect can turn into a Change that keeps its timing and moves nothing yet`() = runComposeUiTest {
        val controller = TimelineFixtures.controller() // s1:prose: Enter · fadeMove, 300 ms on beat 1
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" }
        controller.selectTrack(track.trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        node("ciacola-track-effect").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-to-change", useUnmergedTree = true).performClick()
        waitForIdle()

        val change = assertIs<Build.Change>(controller.build())
        assertEquals(1, change.beat)
        assertEquals(300, change.durationMs)
        assertEquals(buildJsonObject { put("opacity", 1.0) }, change.set)
        node("ciacola-change-prop-opacity").assertIsDisplayed()

        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertIs<Build.Enter>(controller.build())
    }

    @Test
    fun `an empty change says so and still offers Add property`() = runComposeUiTest {
        show(JsonObject(emptyMap()))
        node("ciacola-change-empty").assertIsDisplayed()
        node("ciacola-change-add").assertIsDisplayed()
    }

    @Test
    fun `dragging a value edits the document while the drag is held, and the drag is one undo step`() = runComposeUiTest {
        val controller = show(buildJsonObject { put("scale", 1.2) })
        val label = node("ciacola-scrub-label-change-scale-0")
        label.performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            repeat(4) {
                moveBy(Offset(15f, 0f))
                advanceEventTime(30)
            }
        }
        waitForIdle()
        val during = controller.set()["scale"]
        assertNotEquals(JsonPrimitive(1.2), during, "the stage and the timeline read the edited value before the drag ends")

        label.performMouseInput { release() }
        waitForIdle()
        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertEquals(JsonPrimitive(1.2), controller.set()["scale"], "one undo restores the value before the drag")
    }

    @Test
    fun `the timeline bar follows an effect switch and its undo`() = runComposeUiTest {
        val controller = show(buildJsonObject { put("opacity", 0.5) })
        val before = controller.bar()
        assertEquals("Change", before.label)

        node("ciacola-track-effect").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-group-exit", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-exit-dissolve", useUnmergedTree = true).performClick()
        waitForIdle()

        val after = controller.bar()
        assertEquals("Exit · Dissolve", after.label)
        assertEquals(before.startMs, after.startMs, "the bar keeps its start")
        assertEquals(before.durationMs, after.durationMs, "the bar keeps its length")

        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertEquals("Change", controller.bar().label)
    }
}

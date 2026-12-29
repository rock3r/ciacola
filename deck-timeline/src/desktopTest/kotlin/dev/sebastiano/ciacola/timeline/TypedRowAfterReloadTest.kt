package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A reload of the deck file adds or removes a row before the one that is being typed in. The keyboard stays in
 * the field of the same element or property, so the rest of the number does not go to the row next to it.
 */
@OptIn(ExperimentalTestApi::class)
class TypedRowAfterReloadTest {

    /** Types [first] in [field], reloads the deck as [reloaded], then goes on typing [rest] and presses Enter. */
    private fun ComposeUiTest.typeAcrossReload(
        controller: DocumentTimelineController,
        field: String,
        first: String,
        reloaded: DeckDocument,
        rest: String,
    ) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-scrub-input-$field", useUnmergedTree = true).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag("ciacola-scrub-input-$field", useUnmergedTree = true).performTextInput(first)
        waitForIdle()
        runOnIdle {
            controller.store.applyExternalChange(reloaded)
            controller.refreshSnapshot()
        }
        waitForIdle()
        // Where the keyboard types now, whatever field that is.
        val focused = onNode(isFocused() and hasSetTextAction(), useUnmergedTree = true)
        focused.performTextInput(rest)
        focused.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
    }

    private fun deckWith(nodes: (prose: NodeSpec) -> List<NodeSpec>, stagger: Stagger? = null): DeckDocument {
        val doc = TimelineFixtures.deck()
        return doc.copy(
            slides = doc.slides.map { slide ->
                if (slide.id != "s001") return@map slide
                slide.copy(beats = listOf(BeatSpec(), BeatSpec(stagger = stagger)), nodes = nodes(slide.nodes.first { it.id == "s1:prose" }))
            },
        )
    }

    // ── Starts of the elements of a build step ───────────────────────────────────────────────────

    /** Texts named [ids] that all appear on the second step. `typed` starts at 100 ms, set by hand. */
    private fun starts(vararg ids: String): DeckDocument = deckWith(
        nodes = { prose -> ids.map { prose.copy(id = it, builds = listOf(Build.Enter(beat = 1, effect = "fadeMove", durationMs = 300))) } },
        stagger = Stagger(manual = mapOf("typed" to 100)),
    )

    private fun startsAfter(before: DeckDocument, reloaded: DeckDocument) = runComposeUiTest {
        val controller = TimelineFixtures.controller(before)
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectBeatHeader("s001", 1)
        typeAcrossReload(controller, "node-typed", "2", reloaded, "50")
        assertEquals(mapOf("typed" to 250), controller.store.document.slides.first { it.id == "s001" }.beats[1].stagger?.manual)
    }

    @Test
    fun `a start being typed stays with its element when a reload adds one before it`() =
        startsAfter(starts("typed", "last"), starts("new", "typed", "last"))

    @Test
    fun `a start being typed stays with its element when a reload removes the one before it`() =
        startsAfter(starts("first", "typed", "last"), starts("typed", "last"))

    // ── Properties of a Change animation ─────────────────────────────────────────────────────────

    private fun change(vararg set: Pair<String, Double>): DeckDocument = deckWith({ prose ->
        listOf(prose.copy(builds = listOf(Build.Change(beat = 1, set = JsonObject(set.associate { (name, value) -> name to JsonPrimitive(value) }), durationMs = 400))))
    })

    @Test
    fun `a value being typed stays with its property when a reload adds one before it`() = runComposeUiTest {
        val controller = TimelineFixtures.controller(change("rotation" to 10.0))
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" }
        controller.selectTrack(track.trackId)
        typeAcrossReload(controller, "change-rotation-0", "2", change("opacity" to 0.5, "rotation" to 10.0), "5")
        val build = controller.store.document.slides.first { it.id == "s001" }.nodes.single().builds.single() as Build.Change
        assertEquals(mapOf("opacity" to JsonPrimitive(0.5), "rotation" to JsonPrimitive(25.0)), build.set.toMap())
    }
}

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.MorphDigits
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** The Animate pane's Morph section for a selected text node (#596). */
@OptIn(ExperimentalTestApi::class)
class AnimateMorphSectionTest {

    /**
     * `plain` has no animation. `changing` changes its text on Build 1. `overridden` morphs by
     * character, but its text change on Build 1 overrides that with `text.morph.by: word`.
     * `morphOnly` has a Build Step on Build 1 whose only patch is `text.morph.by: word`.
     */
    private fun deck() = DeckDocument(
        id = "morph-section",
        title = "Morph section",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "plain",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 900.0, h = 100.0),
                        text = TextPayload(RichTextValue.Plain("A line of text")),
                    ),
                    NodeSpec(
                        id = "changing",
                        frame = FrameSpec(x = 0.0, y = 300.0, w = 900.0, h = 100.0),
                        text = TextPayload(RichTextValue.Plain("It is just alpha"), morph = TextMorphSpec(by = MorphBy.Word)),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject { put("text", buildJsonObject { put("value", "It is not alpha") }) },
                                durationMs = 600,
                            ),
                        ),
                    ),
                    NodeSpec(
                        id = "overridden",
                        frame = FrameSpec(x = 0.0, y = 600.0, w = 900.0, h = 100.0),
                        text = TextPayload(RichTextValue.Plain("One two three"), morph = TextMorphSpec(by = MorphBy.Character)),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject {
                                    put(
                                        "text",
                                        buildJsonObject {
                                            put("value", "One two four")
                                            put("morph", buildJsonObject { put("by", "word") })
                                        },
                                    )
                                },
                                durationMs = 600,
                            ),
                        ),
                    ),
                    NodeSpec(
                        id = "morphOnly",
                        frame = FrameSpec(x = 0.0, y = 900.0, w = 900.0, h = 100.0),
                        text = TextPayload(RichTextValue.Plain("Stays the same"), morph = TextMorphSpec(by = MorphBy.Character)),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject {
                                    put("text", buildJsonObject { put("morph", buildJsonObject { put("by", "word") }) })
                                },
                                durationMs = 600,
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    /** The unit the timeline plans the node's text change on Build 1 with. */
    private fun DocumentTimelineController.plannedMorphBy(nodeId: String): MorphBy {
        val node = store.document.slides.single().nodes.single { it.id == nodeId }
        val build = node.builds.single() as Build.Change
        return (build.morph ?: JsonMergePatch.resolveNodeAfterBuild(node, 0).text?.morph ?: TextMorphSpec()).by
    }

    private fun controller() = DocumentTimelineController(store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded))

    private fun ComposeUiTest.showAnimatePane(controller: DocumentTimelineController, nodeId: String) {
        controller.highlightedNodeId = nodeId
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(380.dp, 2400.dp)) { DocumentTimelineRightInspector(controller = controller) }
            }
        }
        waitForIdle()
    }

    private fun DocumentTimelineController.text(nodeId: String) =
        store.document.slides.single().nodes.single { it.id == nodeId }.text

    @Test
    fun `a text node with no animation shows the Morph section`() = runComposeUiTest {
        val controller = controller()
        showAnimatePane(controller, "plain")
        onNodeWithTag("ciacola-animate-node-no-builds", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-animate-section-text-morph", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-animate-text-morph-by-whole", useUnmergedTree = true).assertExists()
        // Whole morphs nothing, so there are no phases to show.
        onNodeWithTag("ciacola-animate-text-morph-caption", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `setting Morph by in the Animate pane updates the deck`() = runComposeUiTest {
        val controller = controller()
        showAnimatePane(controller, "plain")

        onNodeWithTag("ciacola-animate-text-morph-by-word", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(MorphBy.Word, controller.text("plain")?.morph?.by)
        assertEquals("Morph text by word", controller.store.undoLabel)
        // With a morph set and no text change yet, the section says where the phases come from.
        onNodeWithTag("ciacola-animate-text-morph-caption", useUnmergedTree = true).assertExists()

        onNodeWithTag("ciacola-animate-text-morph-by-character", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(MorphBy.Character, controller.text("plain")?.morph?.by)

        onNodeWithTag("ciacola-animate-text-morph-by-whole", useUnmergedTree = true).performClick()
        waitForIdle()
        assertNull(controller.text("plain")?.morph)

        controller.store.undo()
        assertEquals(MorphBy.Character, controller.text("plain")?.morph?.by)
    }

    @Test
    fun `a text with a number can roll its digits`() = runComposeUiTest {
        val withNumber = deck().let { deck ->
            val slide = deck.slides.single()
            val nodes = slide.nodes.map { node ->
                if (node.id == "plain") node.copy(text = node.text?.copy(value = RichTextValue.Plain("99 lines"))) else node
            }
            deck.copy(slides = listOf(slide.copy(nodes = nodes)))
        }
        val controller = DocumentTimelineController(store = DeckDocumentStore(withNumber, initialLoad = DeckLoadState.Loaded))
        showAnimatePane(controller, "plain")

        onNodeWithTag("ciacola-animate-text-morph-digits").performClick()
        waitForIdle()
        assertEquals(MorphDigits.Odometer, controller.text("plain")?.morph?.digits)
        assertEquals("Roll numbers", controller.store.undoLabel)

        onNodeWithTag("ciacola-animate-text-morph-by-character", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(TextMorphSpec(by = MorphBy.Character, digits = MorphDigits.Odometer), controller.text("plain")?.morph)

        onNodeWithTag("ciacola-animate-text-morph-digits").performClick()
        waitForIdle()
        assertEquals(TextMorphSpec(by = MorphBy.Character), controller.text("plain")?.morph)
    }

    @Test
    fun `a text that gets its number on a later Build Step can roll its digits`() = runComposeUiTest {
        fun changeTo(beat: Int, value: String) = Build.Change(
            beat = beat,
            set = buildJsonObject { put("text", buildJsonObject { put("value", value) }) },
            durationMs = 600,
        )
        val counting = deck().let { deck ->
            val slide = deck.slides.single()
            val nodes = slide.nodes.map { node ->
                if (node.id != "plain") return@map node
                node.copy(
                    text = TextPayload(RichTextValue.Plain("No lines yet")),
                    builds = listOf(changeTo(1, "10 lines"), changeTo(2, "20 lines")),
                )
            }
            deck.copy(slides = listOf(slide.copy(beats = List(3) { BeatSpec() }, nodes = nodes)))
        }
        val controller = DocumentTimelineController(store = DeckDocumentStore(counting, initialLoad = DeckLoadState.Loaded))
        showAnimatePane(controller, "plain")

        // The section can sit below the test window for a node with animations, so run the click action.
        onNodeWithTag("ciacola-animate-text-morph-digits").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        val node = controller.store.document.slides.single().nodes.single { it.id == "plain" }
        assertEquals(MorphDigits.Odometer, JsonMergePatch.resolveNodeAfterBuild(node, 1).text?.morph?.digits, "10 rolls to 20")
    }

    @Test
    fun `a text without a number has no digits option`() = runComposeUiTest {
        showAnimatePane(controller(), "plain")
        onNodeWithTag("ciacola-animate-text-morph-digits").assertDoesNotExist()
    }

    @Test
    fun `the morph phases of a text change live in the Morph section`() = runComposeUiTest {
        val controller = controller()
        val change = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == "changing" && it.isTextMorph }
        controller.selectTrack(change.trackId)
        showAnimatePane(controller, "changing")

        val inMorphSection = hasAnyAncestor(hasTestTag("ciacola-animate-section-text-morph"))
        onAllNodesWithTag("ciacola-text-morph-phase-exit-lane", useUnmergedTree = true).fetchSemanticsNodes().let {
            assertEquals(1, it.size, "One set of morph phases")
        }
        onNode(hasTestTag("ciacola-text-morph-phase-exit-lane") and inMorphSection, useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-animate-section-text-morph-phases", useUnmergedTree = true).assertDoesNotExist()
        // The text fragments stay with the selected animation.
        onNodeWithTag("ciacola-animate-section-text-fragments", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `selecting only the node shows its text change's phases in the Morph section`() = runComposeUiTest {
        val controller = controller()
        showAnimatePane(controller, "changing")
        onNode(
            hasTestTag("ciacola-text-morph-phase-exit-lane") and hasAnyAncestor(hasTestTag("ciacola-animate-section-text-morph")),
            useUnmergedTree = true,
        ).assertExists()
        onNodeWithTag("ciacola-animate-section-text-morph-phases", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `Morph by in the Animate pane replaces a Build Step's morph by override`() = runComposeUiTest {
        val controller = controller()
        assertEquals(MorphBy.Word, controller.plannedMorphBy("overridden"))
        showAnimatePane(controller, "overridden")

        // The control shows the unit that takes effect: the Build Step's Word, not the node's Character.
        val selectedSegment = { tag: String -> hasAnyDescendant(hasTestTag(tag)) and isSelected() }
        onNode(selectedSegment("ciacola-animate-text-morph-by-word"), useUnmergedTree = true).assertExists()

        // The section sits below the test window for this node, so run the segment's click action.
        onNode(hasAnyDescendant(hasTestTag("ciacola-animate-text-morph-by-paragraph")) and hasClickAction(), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals(MorphBy.Paragraph, controller.text("overridden")?.morph?.by)
        assertEquals(MorphBy.Paragraph, controller.plannedMorphBy("overridden"), "the text change morphs by the new unit")
        onNode(selectedSegment("ciacola-animate-text-morph-by-paragraph"), useUnmergedTree = true).assertExists()
        // The Build Step still changes the text.
        val set = (controller.store.document.slides.single().nodes.single { it.id == "overridden" }.builds.single() as Build.Change).set
        assertEquals("One two four", set["text"]?.jsonObject?.get("value")?.jsonPrimitive?.content)

        controller.store.undo()
        assertEquals(MorphBy.Word, controller.plannedMorphBy("overridden"))
    }

    @Test
    fun `Whole on a Build Step that only overrides morph by leaves no morph behind`() {
        val controller = controller()
        val before = controller.store.document

        assertTrue(controller.setTextMorphBy("s1", "morphOnly", TextMorphByOption.Whole))

        val node = controller.store.document.slides.single().nodes.single { it.id == "morphOnly" }
        assertNull(node.text?.morph, "the node has no morph")
        val build = node.builds.single() as Build.Change
        assertEquals(1, build.beat, "the Build Step stays")
        assertTrue(build.set.isEmpty(), "its patch no longer changes the morph: ${build.set}")
        assertNull(JsonMergePatch.resolveNodeAfterBuild(node, 0).text?.morph, "the resolved node has no morph")
        for (beat in 0..1) {
            val tracks = SegmentPlanner.planSegment(controller.store.document, "s1", beat = beat).tracks
            assertTrue(tracks.none { it.nodeId == "morphOnly" && it.pieces != null }, "no pieces planned at beat $beat")
        }

        assertEquals("Morph text as a whole", controller.store.undoLabel)
        controller.store.undo()
        assertEquals(before, controller.store.document, "one undo step restores the deck")
    }

    /**
     * One node, `partial`, that morphs by character. Its Build Step on Build 1 patches only
     * `text.morph` with [morphPatch]. A Magic Move goes to a second slide with the same text and no
     * morph, so only a morph left on `partial` could schedule pieces there.
     */
    private fun partialMorphController(morphPatch: JsonObject): DocumentTimelineController {
        val text = RichTextValue.Plain("Stays the same")
        val frame = FrameSpec(x = 0.0, y = 0.0, w = 900.0, h = 100.0)
        val doc = DeckDocument(
            id = "partial-morph",
            title = "Partial morph",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    transition = TransitionSpec(type = TransitionType.MagicMove),
                    nodes = listOf(
                        NodeSpec(
                            id = "partial",
                            frame = frame,
                            text = TextPayload(text, morph = TextMorphSpec(by = MorphBy.Character)),
                            builds = listOf(
                                Build.Change(
                                    beat = 1,
                                    set = buildJsonObject { put("text", buildJsonObject { put("morph", morphPatch) }) },
                                    durationMs = 600,
                                ),
                            ),
                        ),
                    ),
                ),
                SlideSpec(id = "s2", nodes = listOf(NodeSpec(id = "partial", frame = frame, text = TextPayload(text)))),
            ),
        )
        return DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
    }

    private fun assertWholeLeavesNoMorph(morphPatch: JsonObject) {
        val controller = partialMorphController(morphPatch)
        val before = controller.store.document

        assertTrue(controller.setTextMorphBy("s1", "partial", TextMorphByOption.Whole))

        val doc = controller.store.document
        val node = doc.slides.first().nodes.single()
        assertNull(node.text?.morph, "the node has no morph")
        val build = node.builds.single() as Build.Change
        assertEquals(1, build.beat, "the Build Step stays")
        assertTrue(build.set.isEmpty(), "its patch no longer changes the morph: ${build.set}")
        assertNull(JsonMergePatch.resolveNodeAfterBuild(node, 0).text?.morph, "the resolved node has no morph")
        for (beat in 0..1) {
            val tracks = SegmentPlanner.planSegment(doc, "s1", beat = beat).tracks
            assertTrue(tracks.none { it.nodeId == "partial" && it.pieces != null }, "no pieces planned at beat $beat")
        }
        val transition = SegmentPlanner.planTransition(doc, "s1", "s2").tracks
        assertTrue(transition.none { it.nodeId == "partial" && it.pieces != null }, "no pieces in the outgoing Magic Move")

        assertEquals("Morph text as a whole", controller.store.undoLabel)
        controller.store.undo()
        assertEquals(before, controller.store.document, "one undo step restores the deck")
    }

    @Test
    fun `Whole drops a Build Step's morph override that also sets a stagger`() {
        assertWholeLeavesNoMorph(
            buildJsonObject {
                put("by", "word")
                put("stagger", buildJsonObject { put("ms", 40) })
            },
        )
    }

    @Test
    fun `Whole drops a Build Step's morph override that also sets phases`() {
        assertWholeLeavesNoMorph(
            buildJsonObject {
                put("by", "word")
                put("phases", buildJsonObject { put("enter", buildJsonObject { put("durationMs", 300) }) })
            },
        )
    }
}

package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Another "Match by" or "Morph by" cuts a text change into other pieces. A start that the author gave a
 * word by hand must not move the letter that by chance has the same address, as `a` in "a cat".
 */
class MorphUnitHandSetStartsTest {

    private val byWord = TextMorphSpec(pruneStopwords = false, stagger = Stagger(ms = 10, manual = mapOf("a#0" to 700)))
    private val byLetter = TextMorphSpec(by = MorphBy.Character, pruneStopwords = false, stagger = Stagger(ms = 10))

    private fun title(text: String, morph: TextMorphSpec? = null, vararg builds: Build) = NodeSpec(
        id = "title",
        frame = FrameSpec(x = 0.0, y = 0.0, w = 600.0, h = 120.0),
        text = TextPayload(RichTextValue.Plain(text), morph = morph),
        builds = builds.toList(),
    )

    private fun controller(vararg slides: SlideSpec) = DocumentTimelineController(
        store = DeckDocumentStore(
            DeckDocument(
                id = "morph-unit",
                title = "Morph unit",
                defaultTheme = "dark",
                themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
                slides = slides.toList(),
            ),
            initialLoad = DeckLoadState.Loaded,
        ),
    )

    /** "a cat" becomes "a dog" on Build Step 1. */
    private fun textChange(nodeMorph: TextMorphSpec?, buildMorph: TextMorphSpec?) = controller(
        SlideSpec(
            id = "s1",
            beats = listOf(BeatSpec(), BeatSpec()),
            nodes = listOf(
                title(
                    "a cat",
                    nodeMorph,
                    Build.Change(
                        beat = 1,
                        set = buildJsonObject { put("text", buildJsonObject { put("value", "a dog") }) },
                        durationMs = 500,
                        morph = buildMorph,
                    ),
                ),
            ),
        ),
    )

    private fun DocumentTimelineController.savedTitle() = store.document.slides.first().nodes.single()

    private fun DocumentTimelineController.buildMorph() = (savedTitle().builds.single() as Build.Change).morph

    private fun startOfA(document: DeckDocument): Int = SegmentPlanner.planSegment(document, "s1", 1).tracks
        .single { it.nodeId == "title" }.pieces!!.slots.single { it.address == "a#0" }.startMs

    @Test
    fun `Match by drops the starts of the old pieces`() {
        val c = textChange(nodeMorph = null, buildMorph = byWord)
        val node = c.savedTitle()
        assertEquals(700, startOfA(c.store.document), "the word is placed by hand")
        assertEquals(node, BuildChangeEdits.withMorphBy(node, 0, MorphBy.Word), "the unit it has already changes nothing")

        val letters = BuildChangeEdits.withMorphBy(node, 0, MorphBy.Character)

        assertEquals(byLetter, (letters.builds.single() as Build.Change).morph, "the rest of the morph stays")
        val document = DocumentTimelineMutationSupport.updateNodeOnSlide(c.store.document, "s1", "title") { letters }
        assertNotEquals(700, startOfA(document), "the letter a is not the word a")
    }

    @Test
    fun `Morph by drops the starts of the old pieces`() {
        val c = textChange(nodeMorph = byWord, buildMorph = byWord)
        val before = c.store.document

        assertTrue(c.setTextMorphBy("s1", "title", TextMorphByOption.Character))

        assertEquals(byLetter, c.savedTitle().text?.morph)
        assertEquals(byLetter, c.buildMorph())
        assertNotEquals(700, startOfA(c.store.document), "the letter a is not the word a")

        c.store.undo()
        assertEquals(before, c.store.document, "one undo step")
    }

    @Test
    fun `Morph by keeps the starts when the pieces stay the same`() {
        // Whole morphs a text change by the default unit, which is Word.
        val c = textChange(nodeMorph = byWord, buildMorph = byWord)

        assertTrue(c.setTextMorphBy("s1", "title", TextMorphByOption.Whole))

        assertEquals(byWord, c.buildMorph())
        assertEquals(700, startOfA(c.store.document))
    }

    @Test
    fun `Morph by drops the starts of the old pieces in a Magic Move`() {
        val transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, text = mapOf("title" to byWord))
        val c = controller(
            SlideSpec(id = "s1", nodes = listOf(title("a cat")), transition = transition),
            SlideSpec(id = "s2", nodes = listOf(title("a dog"))),
        )
        fun saved() = c.store.document.slides.first().transition?.text?.get("title")

        assertTrue(c.setTextMorphBy("s2", "title", TextMorphByOption.Word))
        assertEquals(byWord, saved(), "the text already moves by word")

        assertTrue(c.setTextMorphBy("s2", "title", TextMorphByOption.Character))
        assertEquals(byLetter, saved())
    }
}

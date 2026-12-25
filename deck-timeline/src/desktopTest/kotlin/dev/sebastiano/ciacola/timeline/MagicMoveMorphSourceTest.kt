package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.ThemeMotionDefaults
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A Magic Move text bar takes its morph from the leaving element when neither the transition nor the
 * arriving element sets one. The inspector and every edit read the morph that plays: the one of the
 * paired element, as the last step of its slide leaves it. A transition can be the slide's own or the
 * active theme's default.
 */
class MagicMoveMorphSourceTest {

    private fun textNode(id: String, text: String, morph: TextMorphSpec? = null, match: String? = null, builds: List<Build> = emptyList()) =
        NodeSpec(
            id = id,
            match = match,
            frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
            text = TextPayload(RichTextValue.Plain(text), morph = morph),
            builds = builds,
        )

    private fun controller(from: List<NodeSpec>, to: NodeSpec): DocumentTimelineController {
        val deck = DeckDocument(
            id = "mm-morph-source",
            title = "Magic Move morph source",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = from,
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, curve = Curve.Linear),
                ),
                SlideSpec(id = "s2", nodes = listOf(to)),
            ),
        )
        return DocumentTimelineController(store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
    }

    /** The leaving title morphs by word until its second step makes it morph by character. */
    private fun changedByAStep() = controller(
        from = listOf(
            textNode(
                id = "title",
                text = "one two",
                morph = TextMorphSpec(by = MorphBy.Word),
                builds = listOf(
                    Build.Change(
                        beat = 1,
                        set = buildJsonObject {
                            put("text", buildJsonObject { put("morph", buildJsonObject { put("by", "character") }) })
                        },
                    ),
                ),
            ),
        ),
        to = textNode("title", "one three"),
    )

    /** A match key pairs two ids. Another element of the first slide has the arriving element's id. */
    private fun pairedByMatchKey() = controller(
        from = listOf(
            textNode("old-title", "one two", morph = TextMorphSpec(by = MorphBy.Character, stagger = Stagger(ms = 10)), match = "hero"),
            textNode("new-title", "a caption", morph = TextMorphSpec(by = MorphBy.Line)),
        ),
        to = textNode("new-title", "one three", match = "hero"),
    )

    /** No slide has a transition: the active theme, which is not the deck's default one, sets [morph]. */
    private fun setByTheTheme(morph: TextMorphSpec) = DocumentTimelineController(
        store = DeckDocumentStore(
            DeckDocument(
                id = "mm-theme-morph",
                title = "Magic Move morph from the theme",
                defaultTheme = "dark",
                themes = mapOf(
                    "dark" to DeckThemeSpec(preset = "stageDark"),
                    "light" to DeckThemeSpec(
                        preset = "stageLight",
                        motion = ThemeMotionDefaults(
                            transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, text = mapOf("title" to morph)),
                        ),
                    ),
                ),
                slides = listOf(
                    SlideSpec(id = "s1", nodes = listOf(textNode("title", "one two"))),
                    SlideSpec(id = "s2", nodes = listOf(textNode("title", "one three"))),
                ),
            ),
            initialLoad = DeckLoadState.Loaded,
        ),
        themeNameProvider = { "light" },
    )

    private fun DocumentTimelineController.bar(nodeId: String) = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        .single { it.nodeId == nodeId && it.isTextMorph }

    private fun DocumentTimelineController.savedMorph(nodeId: String) =
        store.document.slides.first().transition?.text?.get(nodeId)

    @Test
    fun theBarShowsTheMorphThatAnEarlierStepSet() {
        val c = changedByAStep()
        assertEquals(MorphBy.Character, c.currentTextMorphSpec(c.bar("title"))?.by)
    }

    @Test
    fun aStaggerEditKeepsTheMorphThatAnEarlierStepSet() {
        val c = changedByAStep()
        val pieces = c.fragmentSlotsFor(c.bar("title")).size

        assertTrue(c.updateTextMorphStagger(c.bar("title"), ms = 30))

        assertEquals(MorphBy.Character, c.savedMorph("title")?.by)
        assertEquals(30, c.savedMorph("title")?.stagger?.ms)
        assertEquals(pieces, c.fragmentSlotsFor(c.bar("title")).size, "the text still morphs in the same pieces")
    }

    @Test
    fun theBarOfAMatchKeyPairShowsTheMorphOfItsOwnSource() {
        val c = pairedByMatchKey()
        assertEquals(TextMorphSpec(by = MorphBy.Character, stagger = Stagger(ms = 10)), c.currentTextMorphSpec(c.bar("new-title")))
    }

    @Test
    fun theBarShowsTheMorphAndPieceDelaysOfTheActiveThemesTransition() {
        val byCharacter = TextMorphSpec(by = MorphBy.Character, stagger = Stagger(ms = 10))
        val address = setByTheTheme(byCharacter).let { it.fragmentSlotsFor(it.bar("title")).last().address }
        val delayed = byCharacter.copy(stagger = Stagger(ms = 10, manual = mapOf(address to 120)))

        val c = setByTheTheme(delayed)

        assertEquals(
            delayed to mapOf(address to 120),
            c.currentTextMorphSpec(c.bar("title")) to c.currentFragmentManualDelays(c.bar("title")),
        )
    }

    @Test
    fun aPhaseEditKeepsTheMorphOfAMatchKeyPair() {
        val c = pairedByMatchKey()

        assertTrue(c.updateTextMorphPhaseTiming(c.bar("new-title"), SlotPhase.Move, durationMs = 400))

        val saved = c.savedMorph("new-title")
        assertEquals(MorphBy.Character, saved?.by)
        assertEquals(Stagger(ms = 10), saved?.stagger)
        assertEquals(400, saved?.phases?.move?.durationMs)
    }

    @Test
    fun morphByReachesAMagicMoveWhoseTimingWasEdited() {
        val c = controller(from = listOf(textNode("title", "one two")), to = textNode("title", "one three"))
        assertTrue(c.updateTextMorphPhaseTiming(c.bar("title"), SlotPhase.Move, durationMs = 400))
        assertTrue(c.updateTextMorphStagger(c.bar("title"), ms = 30))
        val words = c.fragmentSlotsFor(c.bar("title")).size
        val before = c.store.document

        assertTrue(c.setTextMorphBy("s2", "title", TextMorphByOption.Character))

        val saved = c.savedMorph("title")
        assertEquals(MorphBy.Character, saved?.by)
        assertEquals(400, saved?.phases?.move?.durationMs, "the timing stays")
        assertEquals(30, saved?.stagger?.ms)
        assertTrue(c.fragmentSlotsFor(c.bar("title")).size > words, "it plays by character")

        c.store.undo()
        assertEquals(before, c.store.document, "one undo step")
    }

    @Test
    fun morphByOfTheLeavingElementReachesAMagicMoveOnlyWhileItSetsTheMorph() {
        val c = pairedByMatchKey()
        assertTrue(c.updateTextMorphPhaseTiming(c.bar("new-title"), SlotPhase.Move, durationMs = 400))

        assertTrue(c.setTextMorphBy("s1", "new-title", TextMorphByOption.Paragraph))
        assertEquals(MorphBy.Character, c.savedMorph("new-title")?.by, "another element with the same id")

        assertTrue(c.setTextMorphBy("s1", "old-title", TextMorphByOption.Word))
        assertEquals(MorphBy.Word, c.savedMorph("new-title")?.by)

        assertTrue(c.setTextMorphBy("s2", "new-title", TextMorphByOption.Character))
        assertTrue(c.setTextMorphBy("s1", "old-title", TextMorphByOption.Paragraph))
        assertEquals(MorphBy.Character, c.savedMorph("new-title")?.by, "the arriving element sets it now")
    }

    @Test
    fun aPieceDelayKeepsTheMorphOfAMatchKeyPair() {
        val c = pairedByMatchKey()
        val address = c.fragmentSlotsFor(c.bar("new-title")).first().address

        assertTrue(c.setFragmentManualDelay(c.bar("new-title"), address, 120))

        val saved = c.savedMorph("new-title")
        assertEquals(MorphBy.Character, saved?.by)
        assertEquals(10, saved?.stagger?.ms)
        assertEquals(mapOf(address to 120), saved?.stagger?.manual)
    }
}

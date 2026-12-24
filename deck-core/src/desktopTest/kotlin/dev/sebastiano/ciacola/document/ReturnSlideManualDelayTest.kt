package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A return slide shows the text of its hub, so an edit of that text on the hub moves the delays next to it. */
class ReturnSlideManualDelayTest {

    private fun morph(vararg manual: Pair<String, Int>) =
        TextMorphSpec(by = MorphBy.Word, pruneStopwords = false, stagger = Stagger(manual = mapOf(*manual)))

    private fun text(value: String, morph: TextMorphSpec? = null, builds: List<Build> = emptyList()) = NodeSpec(
        id = "t",
        frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
        text = TextPayload(RichTextValue.Plain(value), morph = morph),
        builds = builds,
    )

    private fun textPatch(value: String) = buildJsonObject { put("text", buildJsonObject { put("value", value) }) }

    private fun move(morph: TextMorphSpec?) =
        TransitionSpec(type = TransitionType.MagicMove, durationMs = 500, text = listOfNotNull(morph?.let { "t" to it }).toMap())

    private fun hub(node: NodeSpec, transition: TransitionSpec = TransitionSpec(type = TransitionType.Push)) =
        SlideSpec(id = "hub", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node), transition = transition)

    private fun back(transition: TransitionSpec, overrides: Map<String, JsonObject> = emptyMap()) =
        SlideSpec(id = "back", reprise = "hub", overrides = overrides, transition = transition)

    private fun slide(id: String, node: NodeSpec, transition: TransitionSpec? = null) =
        SlideSpec(id = id, nodes = listOf(node), transition = transition)

    /** The deck of [slides] after [inserted] is typed at the start of the hub's text on its first step. */
    private fun afterTyping(inserted: String, vararg slides: SlideSpec): Map<String, SlideSpec> =
        DeckStructureEdits.applyTextRangeEdit(
            DeckDocument(id = "return", slides = slides.toList()), "hub", "t", 0, TextRangeEdit(0, 0, inserted),
        ).first.slides.associateBy { it.id }

    private fun SlideSpec?.moveManual() = this?.transition?.text?.get("t")?.stagger?.manual

    @Test
    fun anEditOfTheHubMovesTheDelaysIntoAndOutOfItsReturnSlide() {
        val hub = hub(text("big title"))
        val before = slide("before", text("other"), move(morph("big#0" to 80, "-other#0" to 40)))
        val edited = afterTyping("big ", hub, before, back(move(morph("-big#0" to 120, "last#0" to 60))), slide("after", text("last")))
        assertEquals(mapOf("big#1" to 80, "-other#0" to 40), edited["before"].moveManual())
        assertEquals(mapOf("-big#1" to 120, "last#0" to 60), edited["back"].moveManual())

        // Without delays of its own the transition uses those of the arriving text.
        val inherited = afterTyping("big ", hub, before, back(move(null)), slide("after", text("last", morph("-big#0" to 120))))
        assertEquals(mapOf("-big#1" to 120), inherited["after"]!!.nodes.single().text?.morph?.stagger?.manual)
    }

    @Test
    fun aMoveFromTheHubToItsReturnSlideFollowsTheEditOnBothSides() {
        // The leaving `>` is `->#0` until an arriving `->` takes that key.
        val edited = afterTyping("-> > y ", hub(text("> y"), move(morph("y#0" to 80, "->#0" to 120))), back(move(null)), slide("after", text("last")))
        assertEquals(mapOf("y#1" to 80, "->#01" to 120), edited["hub"].moveManual())
    }

    @Test
    fun anEditThatTheReturnSlideDoesNotShowKeepsItsDelays() {
        val out = move(morph("-big#0" to 120))
        fun manualOfBack(hubNode: NodeSpec, overrides: Map<String, JsonObject> = emptyMap()) =
            afterTyping("big ", hub(hubNode), back(out, overrides), slide("after", text("last")))["back"].moveManual()

        val laterText = Build.Change(beat = 1, set = textPatch("big finish"), durationMs = 500)
        assertEquals(mapOf("-big#0" to 120), manualOfBack(text("big title", builds = listOf(laterText))), "the last step has its own text")
        assertEquals(mapOf("-big#0" to 120), manualOfBack(text("big title"), mapOf("t" to textPatch("big return"))), "the return slide has its own text")
    }
}

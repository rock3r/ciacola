package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The checks of a build's pieces read the text or the chart that is on the slide when the build starts. */
class BuildPieceValidationTest {

    private fun deck(node: NodeSpec) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "pieces",
        slides = listOf(SlideSpec(id = "s", beats = List(4) { BeatSpec() }, nodes = listOf(node))),
    )

    private fun text(vararg builds: Build) = deck(
        NodeSpec(
            id = "t",
            frame = FrameSpec(0.0, 0.0, 800.0, 400.0),
            text = TextPayload(value = RichTextValue.Plain("Hello there")),
            builds = builds.toList(),
        ),
    )

    private fun chart(type: ChartType, vararg builds: Build) = deck(
        NodeSpec(
            id = "c",
            frame = FrameSpec(0.0, 0.0, 800.0, 450.0),
            chart = ChartPayload(
                type = type,
                categories = listOf("A", "B"),
                series = listOf(ChartSeries("x", listOf(1.0, 2.0)), ChartSeries("y", listOf(3.0, 4.0))),
            ),
            builds = builds.toList(),
        ),
    )

    private fun changeText(beat: Int, value: String) =
        Build.Change(beat = beat, set = buildJsonObject { putJsonObject("text") { put("value", value) } })

    private fun changeType(beat: Int, type: String) =
        Build.Change(beat = beat, set = buildJsonObject { putJsonObject("chart") { put("type", type) } })

    private fun manual(vararg keys: String) = Stagger(ms = 50, manual = keys.associateWith { 400 })

    private fun exitWords(beat: Int, vararg keys: String) =
        Build.Exit(beat = beat, effect = "dissolve", by = DeliveryBy.Word, stagger = manual(*keys), durationMs = 300)

    private fun exitSeries(beat: Int) = Build.Exit(beat = beat, effect = "dissolve", by = DeliveryBy.Series, durationMs = 300)

    /** The keys that the check reports. */
    private fun DeckDocument.dangling(): List<String> = DeckDocumentCodec.validate(this)
        .filter { it.code == "MANUAL_DELAY_DANGLING_FRAGMENT" }
        .map { it.message.substringAfter("'").substringBefore("'") }

    private fun DeckDocument.pieces(beat: Int): List<String>? =
        SegmentPlanner.planSegment(this, "s", beat).tracks.single().pieces?.slots?.map { it.address }

    private fun DeckDocument.hasUnsupportedUnit() = DeckDocumentCodec.validate(this).any { it.code == "BUILD_BY_UNSUPPORTED" }

    @Test
    fun `a manual delay of a piece in the changed text is not dangling`() {
        val change = changeText(1, "Hello brave world")
        val exit = text(change, exitWords(2, "world#0"))
        assertEquals(listOf("Hello#0", "brave#0", "world#0"), exit.pieces(2)?.sorted())
        assertEquals(emptyList(), exit.dangling())
        val emphasis = Build.Emphasis(beat = 2, effect = "jiggle", by = DeliveryBy.Word, stagger = manual("world#0"), durationMs = 300)
        assertEquals(emptyList(), text(change, emphasis).dangling())
    }

    @Test
    fun `a manual delay of a piece that only the first text has is dangling`() {
        assertEquals(listOf("there#0"), text(changeText(1, "Hello brave world"), exitWords(2, "there#0")).dangling())
    }

    @Test
    fun `a manual delay of a piece that no text has is dangling`() {
        assertEquals(listOf("gone#0"), text(exitWords(1, "Hello#0", "gone#0")).dangling())
        assertEquals(listOf("gone#0"), text(changeText(1, "Hello brave world"), exitWords(2, "world#0", "gone#0")).dangling())
    }

    @Test
    fun `changes after the build do not count, also on the same step`() {
        val change = changeText(1, "Hello brave world")
        assertEquals(emptyList(), text(exitWords(1, "there#0"), change).dangling())
        assertEquals(listOf("world#0"), text(exitWords(1, "world#0"), change).dangling())
        assertEquals(emptyList(), text(change, exitWords(1, "world#0")).dangling())
        val enter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Word, stagger = manual("there#0"), durationMs = 300)
        assertEquals(emptyList(), text(enter, changeText(2, "Hello brave world")).dangling())
    }

    @Test
    fun `a pie that becomes bars before the build splits by series`() {
        val deck = chart(ChartType.Pie, changeType(1, "bar"), exitSeries(2))
        assertTrue(deck.pieces(2).orEmpty().containsAll(listOf("s0", "s1")), "${deck.pieces(2)}")
        assertEquals(false, deck.hasUnsupportedUnit())
    }

    @Test
    fun `bars that become a pie before the build do not split by series`() {
        val deck = chart(ChartType.Bar, changeType(1, "pie"), exitSeries(2))
        assertEquals(null, deck.pieces(2))
        assertEquals(true, deck.hasUnsupportedUnit())
        assertEquals(false, chart(ChartType.Bar, exitSeries(1), changeType(2, "pie")).hasUnsupportedUnit())
    }

    @Test
    fun `a pie does not split by series`() {
        assertEquals(true, chart(ChartType.Pie, exitSeries(1)).hasUnsupportedUnit())
    }

    @Test
    fun `a change that does not decode has only its own error`() {
        val badText = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("text") { put("value", 5) } })
        val textCodes = DeckDocumentCodec.validate(text(badText, exitWords(2, "Hello#0"))).map { it.code }
        assertTrue("SET_INVALID_PATCH" in textCodes, "$textCodes")
        assertTrue("MANUAL_DELAY_DANGLING_FRAGMENT" !in textCodes, "$textCodes")
        val badType = chart(ChartType.Bar, changeType(1, "invalid"), exitSeries(2))
        val chartCodes = DeckDocumentCodec.validate(badType).map { it.code }
        assertTrue("SET_INVALID_PATCH" in chartCodes, "$chartCodes")
        assertTrue("BUILD_BY_UNSUPPORTED" !in chartCodes, "$chartCodes")
    }
}

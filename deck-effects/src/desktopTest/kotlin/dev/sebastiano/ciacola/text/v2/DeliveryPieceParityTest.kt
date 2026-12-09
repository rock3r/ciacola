package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Slot
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextTokenizer
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The timeline rows of a text build (the planner's slots) and the pieces the renderer animates come
 * from one segmenter: there are as many pieces as rows, and each row drives exactly the glyphs of
 * its own piece. Punctuation stays with the word it touches, as in Keynote.
 */
class DeliveryPieceParityTest {

    private val density = Density(2f)
    private val measurer = MagicTextV2TestSupport.createMeasurer(density)
    private val resolver = MagicTextV2TestSupport.createBundledFontResolver()
    private val config = MagicTextV2Config(fontResolver = resolver)
    private val renderer = MagicTextV2Renderer()

    private val style = resolver.resolveTextStyle("Inter", TextStyle(color = Color.White, fontSize = 36.sp, lineHeight = 46.sp))

    private data class Planned(val rows: List<Slot>, val schedule: PieceScheduleV2)

    /** The timeline rows of a staggered Enter build of [text] delivered [by]. */
    private fun plan(text: String, by: DeliveryBy): Planned {
        val doc = DeckDocument(
            id = "delivery-piece-parity",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "txt",
                            text = TextPayload(value = RichTextValue.Plain(text)),
                            builds = listOf(
                                Build.Enter(beat = 0, effect = BuildEffects.DISSOLVE, by = by, stagger = Stagger(ms = 50), durationMs = 200, curve = Curve.Linear),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val track = assertNotNull(SegmentPlanner.planSegment(doc, slideId = "s1", beat = 0).tracks.firstOrNull { it.nodeId == "txt" })
        val pieces = assertNotNull(track.pieces, "'$text' by $by is delivered in pieces")
        val rows = pieces.slots.filter { it.address != Slot.SIZE_ADDRESS }
        return Planned(rows, MagicTextV2Renderer.convertPieceSchedule(pieces, minTotalDurationMs = track.durationMs))
    }

    private fun granularity(by: DeliveryBy) = when (by) {
        DeliveryBy.Character -> PartitionGranularity.Character
        DeliveryBy.Word -> PartitionGranularity.Word
        else -> PartitionGranularity.Line
    }

    /**
     * Checks that [text] delivered [by] gives one rendered piece per timeline row, that each row's
     * glyph range is the range of the piece it drives, and that the piece plays on that row's own
     * timing. Returns the rows' texts.
     */
    private fun assertParity(text: AnnotatedString, by: DeliveryBy): List<String> {
        val planned = plan(text.text, by)
        val tokens = TextTokenizer.tokenizeForDelivery(text.text, by)
        assertEquals(planned.rows.map { it.address }, tokens.map { it.address }, "'${text.text}': rows follow the shared segmenter")

        val build = TextContentV2.Build(
            content = StyledTextV2(text, style, maxWidthPx = 1400),
            granularity = granularity(by),
            effect = EffectCallV2(BuildEffects.DISSOLVE, EffectBuildKind.Enter, EffectArgs.Empty, CurveV2.Linear),
            schedule = planned.schedule,
            elapsedMs = 0f,
            characterDeliveryNode = by == DeliveryBy.Character,
        )
        val plan = renderer.planBuild(build, measurer, density, config = config)
        assertTrue(plan.partition.admitted, "'${text.text}' by $by is drawn in pieces: ${plan.partition.refusalReason}")
        val pieces = plan.pieceTimings.sortedBy { it.piece.start }
        assertEquals(planned.rows.size, pieces.size, "'${text.text}' by $by: one rendered piece per timeline row")

        for ((token, timing) in tokens.zip(pieces)) {
            assertEquals(token.start, timing.piece.start, "'${token.text}' starts where its row starts")
            assertEquals(token.endExclusive, timing.piece.end, "'${token.text}' ends where its row ends")
            val slot = assertNotNull(planned.schedule.slotFor(token.address))
            assertEquals(slot.startMs, timing.startMs, "'${token.text}' plays on its own row's start")
            assertEquals(slot.endMs, timing.endMs, "'${token.text}' plays on its own row's end")
        }
        return tokens.map { it.text }
    }

    private fun words(text: String) = assertParity(AnnotatedString(text), DeliveryBy.Word)

    @Test
    fun anEllipsisBeforeAWordIsOneWord() {
        assertEquals(listOf("…we"), words("…we"))
        assertEquals(listOf("…we", "go"), words("…we go"))
    }

    @Test
    fun trailingPunctuationStaysWithItsWord() {
        assertEquals(listOf("word,", "next."), words("word, next."))
    }

    @Test
    fun bracketsStayWithTheWordTheyEnclose() {
        assertEquals(listOf("(a)", "b"), words("(a) b"))
    }

    @Test
    fun anEmDashBetweenSpacesIsItsOwnWordAndJoinsWordsWithoutSpaces() {
        assertEquals(listOf("one", "—", "two"), words("one — two"))
        assertEquals(listOf("one—two", "three"), words("one—two three"))
    }

    @Test
    fun rightToLeftTextMixedWithLatinSplitsAtSpaces() {
        assertEquals(listOf("שלום", "abc"), words("שלום abc"))
        assertEquals(listOf("abc", "(שלום),", "def"), words("abc (שלום), def"))
    }

    @Test
    fun charactersAreGraphemeClustersWithoutSpaces() {
        assertEquals(listOf("…", "w", "e"), assertParity(AnnotatedString("…we"), DeliveryBy.Character))
        assertEquals(listOf("(", "a", ")", "b"), assertParity(AnnotatedString("(a) b"), DeliveryBy.Character))
        assertEquals(listOf("c", "a", "f", "é", "—", "o", "k"), assertParity(AnnotatedString("café — ok"), DeliveryBy.Character))
    }

    @Test
    fun paragraphsAreHardLines() {
        assertEquals(listOf("…we go,", "(a) b"), assertParity(AnnotatedString("…we go,\n(a) b"), DeliveryBy.Paragraph))
        assertEquals(listOf("one — two", "שלום abc"), assertParity(AnnotatedString("one — two\n\nשלום abc"), DeliveryBy.Paragraph))
    }

    @Test
    fun wordsJoinedByAnUnderlinedSpaceAreOnePieceOnTheirRowsUnion() {
        // Split at an underlined space, the underline would show a seam: the two words stay one
        // piece, which plays from the first of their rows to the last. Plain spaces still split.
        val text = buildAnnotatedString {
            withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { append("…we go") }
            append(" on")
        }
        val planned = plan(text.text, DeliveryBy.Word)
        assertEquals(listOf("…we#0", "go#0", "on#0"), planned.rows.map { it.address })
        val build = TextContentV2.Build(
            content = StyledTextV2(text, style, maxWidthPx = 1400),
            granularity = PartitionGranularity.Word,
            effect = EffectCallV2(BuildEffects.DISSOLVE, EffectBuildKind.Enter, EffectArgs.Empty, CurveV2.Linear),
            schedule = planned.schedule,
            elapsedMs = 0f,
        )
        val plan = renderer.planBuild(build, measurer, density, config = config)
        val pieces = plan.pieceTimings.sortedBy { it.piece.start }
        assertEquals(listOf("…we go", "on"), pieces.map { text.text.substring(it.piece.start, it.piece.end) })
        val slot = { address: String -> assertNotNull(planned.schedule.slotFor(address)) }
        assertEquals(slot("…we#0").startMs, pieces[0].startMs)
        assertEquals(slot("go#0").endMs, pieces[0].endMs)
        assertEquals(slot("on#0").startMs, pieces[1].startMs)
    }

    @Test
    fun aPaintedSpaceInAMixedGapIsNeverDropped() {
        // "a", a space with a background, a plain space, "b". The painted space must stay drawn in
        // a piece, and no piece may cut through a delivery word. A piece "a " fails the offscreen
        // check, so the renderer falls back to one piece for the line.
        val text = buildAnnotatedString {
            append("a")
            withStyle(SpanStyle(background = Color.Yellow)) { append(" ") }
            append(" b")
        }
        val planned = plan(text.text, DeliveryBy.Word)
        assertEquals(listOf("a#0", "b#0"), planned.rows.map { it.address })
        val build = TextContentV2.Build(
            content = StyledTextV2(text, style, maxWidthPx = 1400),
            granularity = PartitionGranularity.Word,
            effect = EffectCallV2(BuildEffects.DISSOLVE, EffectBuildKind.Enter, EffectArgs.Empty, CurveV2.Linear),
            schedule = planned.schedule,
            elapsedMs = 0f,
        )
        val plan = renderer.planBuild(build, measurer, density, config = config)
        assertTrue(plan.partition.admitted, "drawn in pieces: ${plan.partition.refusalReason}")
        val pieces = plan.pieceTimings.sortedBy { it.piece.start }
        assertTrue(pieces.any { it.piece.start <= 1 && it.piece.end >= 2 }, "the painted space is drawn in a piece")
        for (word in TextTokenizer.deliveryWordRanges(text.text)) {
            assertTrue(
                pieces.any { it.piece.start <= word.start && it.piece.end >= word.end },
                "no piece cuts through the word at ${word.start}",
            )
        }
    }
}

package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.text.magic.MagicTextDiff
import dev.sebastiano.ciacola.core.fonts.EffectiveFontFeatureConfig
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.text.v2.MagicTextV2Renderer.Companion.drawBuildFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * `by: character` delivers shaped glyph clusters (#306): ligatures, emoji ZWJ sequences and
 * combining marks each move as one piece, and plain prose still moves one character at a time.
 */
class ShapedClusterDeliveryTest {

    private val density = Density(2f)
    private val measurer = MagicTextV2TestSupport.createMeasurer(density)
    private val resolver = MagicTextV2TestSupport.createBundledFontResolver()
    private val config = MagicTextV2Config(fontResolver = resolver)
    private val renderer = MagicTextV2Renderer()

    private fun style(family: String) =
        resolver.resolveTextStyle(family, TextStyle(color = Color.White, fontSize = 36.sp, lineHeight = 46.sp))

    private fun characterPieces(text: AnnotatedString, family: String): List<String> {
        val partition = renderer.admitPartition(
            styled = StyledTextV2(text, style(family), maxWidthPx = 1400),
            requestedGranularity = PartitionGranularity.Character,
            characterDeliveryNode = true,
            measurer = measurer,
            density = density,
            config = config,
        )
        assertTrue(partition.admitted, "partition of '${text.text}' must be admitted: ${partition.refusalReason}")
        assertEquals(EffectiveFontFeatureConfig.ShaperDefaults, partition.effectiveFeatureConfig, "ligatures stay on")
        return partition.pieces.map { partition.wholeText.text.substring(it.start, it.end) }
    }

    // ---------------------------------------------------------------------------------------
    // Cluster boundaries
    // ---------------------------------------------------------------------------------------

    @Test
    fun codingLigaturesInJetBrainsMonoAreOnePieceEach() {
        assertEquals(
            listOf("r", "u", "n", "--", "f", "l", "a", "g", "s", "->", "//", "x"),
            characterPieces(AnnotatedString("run --flags -> // x"), "JetBrainsMono"),
        )
        assertEquals(
            listOf("a", "===", "b", "!=", "c", "<=", "d", "::", "e"),
            characterPieces(AnnotatedString("a === b != c <= d :: e"), "JetBrainsMono"),
        )
    }

    @Test
    fun emojiZwjSequencesStayWholeAndNeighboursSplit() {
        val chef = "👨‍🍳"
        val pieces = characterPieces(AnnotatedString("Hi $chef chef"), "HankenGrotesk")
        assertEquals(listOf("H", "i", chef, "c", "h", "e", "f"), pieces)
    }

    @Test
    fun combiningMarksStayWithTheirBase() {
        val pieces = characterPieces(AnnotatedString("café näive"), "Inter")
        assertEquals(listOf("c", "a", "f", "é", "n", "ä", "i", "v", "e"), pieces)
    }

    @Test
    fun segmenterUsesTheShaperNotATable() {
        // A fake shaper that ligates "qz" into one glyph and gives every other character its own glyph.
        val fakeShaper: (String) -> ShortArray = { s ->
            val out = ArrayList<Short>()
            var i = 0
            while (i < s.length) {
                if (s.startsWith("qz", i)) {
                    out += 999
                    i += 2
                } else {
                    out += s[i].code.toShort()
                    i++
                }
            }
            out.toShortArray()
        }
        assertEquals(
            listOf(TextRange(0, 1), TextRange(1, 3), TextRange(3, 4)),
            ShapedClusterSegmenter.clustersOfRun("aqzb", fakeShaper),
        )
        // A contextual substitution that keeps one glyph per character still joins the pair.
        val contextual: (String) -> ShortArray = { s ->
            ShortArray(s.length) { i ->
                val c = s[i]
                val joined = (c == '-' && s.getOrNull(i + 1) == '>') || (c == '>' && s.getOrNull(i - 1) == '-')
                if (joined) (1000 + c.code).toShort() else c.code.toShort()
            }
        }
        assertEquals(
            listOf(TextRange(0, 1), TextRange(1, 3), TextRange(3, 4)),
            ShapedClusterSegmenter.clustersOfRun("a->b", contextual),
        )
        // Graphemes are never split, whatever the shaper says.
        assertEquals(
            listOf(TextRange(0, 2), TextRange(2, 3)),
            ShapedClusterSegmenter.clustersOfRun("éx") { s -> ShortArray(s.length) { s[it].code.toShort() } },
        )
    }

    // ---------------------------------------------------------------------------------------
    // Delivery step counts
    // ---------------------------------------------------------------------------------------

    private fun plannedSchedule(text: String, effectId: String): Pair<PieceScheduleV2, Int> {
        val doc = DeckDocument(
            id = "shaped-cluster-delivery",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "txt",
                            text = TextPayload(value = RichTextValue.Plain(text)),
                            builds = listOf(
                                Build.Enter(
                                    beat = 0,
                                    id = "enter",
                                    effect = effectId,
                                    by = DeliveryBy.Character,
                                    stagger = Stagger(ms = 40),
                                    durationMs = 200,
                                    curve = Curve.Linear,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val track = assertNotNull(SegmentPlanner.planSegment(doc, slideId = "s1", beat = 0).tracks.firstOrNull { it.nodeId == "txt" })
        val pieces = assertNotNull(track.pieces)
        return MagicTextV2Renderer.convertPieceSchedule(pieces, minTotalDurationMs = track.durationMs) to track.durationMs
    }

    @Test
    fun ligatureBuildDeliversOneStepPerShapedCluster() {
        val text = "run --flags"
        val styled = StyledTextV2(AnnotatedString(text), style("JetBrainsMono"), maxWidthPx = 1400)
        for (effectId in listOf(BuildEffects.DISSOLVE, BuildEffects.KEYBOARD)) {
            val (schedule, trackMs) = plannedSchedule(text, effectId)
            val build = TextContentV2.Build(
                content = styled,
                granularity = PartitionGranularity.Character,
                effect = EffectCallV2(effectId, EffectBuildKind.Enter, EffectArgs.Empty, CurveV2.Linear),
                schedule = schedule,
                elapsedMs = 0f,
                characterDeliveryNode = true,
            )
            val plan = renderer.planBuild(build, measurer, density, config = config)
            val units = plan.pieceTimings.map { text.substring(it.piece.start, it.piece.end) }
            assertEquals(listOf("r", "u", "n", "--", "f", "l", "a", "g", "s"), units, "$effectId steps")
            val starts = plan.pieceTimings.map { it.startMs }
            assertEquals(starts.sorted(), starts, "$effectId steps run left to right")
            assertEquals(starts.size, starts.toSet().size, "$effectId: each shaped cluster is its own step")

            // The ligature piece spans both of its characters' planner slots.
            val dash = plan.pieceTimings[3]
            val first = assertNotNull(schedule.slotFor("-#0"))
            val second = assertNotNull(schedule.slotFor("-#1"))
            assertEquals(first.startMs, dash.startMs)
            assertEquals(maxOf(first.endMs, second.endMs), dash.endMs)

            // At the end of the build the text is pixel-identical to the resting ligature layout.
            val w = 700
            val h = 140
            val rest = MagicTextV2TestSupport.renderCanvasToRgba(w, h, density) { drawText(plan.partition.wholeLayout) }
            val end = MagicTextV2TestSupport.renderCanvasToRgba(w, h, density) {
                drawBuildFrame(plan, build.copy(elapsedMs = trackMs.toFloat()), config)
            }
            assertTrue(MagicTextV2TestSupport.compareRgba(rest, end, tolerance = 2).maxDelta <= 2, "$effectId end frame equals rest")
        }
    }

    // ---------------------------------------------------------------------------------------
    // Plain prose regression
    // ---------------------------------------------------------------------------------------

    @Test
    fun plainProseStillDeliversOneGraphemeAtATimeAndLooksTheSame() {
        val prose = "Compose Magic makes slides move"
        for (family in listOf("HankenGrotesk", "Inter", "JetBrainsMono")) {
            val text = AnnotatedString(prose)
            val pieces = characterPieces(text, family)
            val graphemes = prose.split(' ').flatMap { word -> MagicTextDiff.splitGraphemeClusters(word).map { word.substring(it.start, it.end) } }
            assertEquals(graphemes, pieces, "$family prose pieces")

            // Ligatures on or off makes no visual difference to prose without ligatures.
            val styled = StyledTextV2(text, style(family), maxWidthPx = 1400)
            val on = TwoConditionPartitioner.measureWholeParagraph(styled.withEffectiveFeatureConfig(EffectiveFontFeatureConfig.ShaperDefaults), measurer)
            val off = TwoConditionPartitioner.measureWholeParagraph(styled.withEffectiveFeatureConfig(EffectiveFontFeatureConfig.CharacterForcedOff), measurer)
            val onPx = MagicTextV2TestSupport.renderCanvasToRgba(1400, 140, density) { drawText(on) }
            val offPx = MagicTextV2TestSupport.renderCanvasToRgba(1400, 140, density) { drawText(off) }
            assertEquals(0, MagicTextV2TestSupport.compareRgba(onPx, offPx, tolerance = 0).maxDelta, "$family prose rest unchanged")
        }
    }
}

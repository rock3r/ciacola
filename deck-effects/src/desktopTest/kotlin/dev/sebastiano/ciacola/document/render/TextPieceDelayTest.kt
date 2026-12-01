package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CURRENT_DECK_FORMAT_VERSION
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.text.v2.PieceSlotV2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** No piece of a delayed piece-by-piece build shows before the build's delay ends (#307). */
class TextPieceDelayTest {

    private val stage = Size(800f, 240f)

    /** Leading spaces too: delivery skips whitespace, so the first piece is the first visible character. */
    private val doc = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "piece-delay",
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "n",
                        frame = FrameSpec(0.0, 0.0, 700.0, 80.0),
                        text = TextPayload(value = RichTextValue.Plain("  --flag")),
                        // As in the talk deck that hit it: instant characters (no duration) typed with a stagger.
                        builds = listOf(Build.Enter(beat = 1, effect = "appear", by = DeliveryBy.Character, delayMs = 400, stagger = Stagger(ms = 24))),
                    ),
                ),
            ),
        ),
    )

    private fun buildAt(t: Float): DocumentTextRenderState.Build {
        val slide = doc.slides.single()
        val plan = SegmentPlanner.planSegment(doc, "s0", beat = 1)
        val frame = DocumentMotionEvaluator.evaluateNode(
            rawNode = slide.nodes.single(),
            slide = slide,
            clock = DeckClock(DocSegment.Beat("s0", 0), t, plan.segmentMs.toFloat()),
            segmentPlan = plan,
            stageSize = stage,
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = doc.themes["t"], baseTheme = resolveDeckTheme(doc, "t")),
            reducedMotion = false,
        )
        return assertIs<DocumentTextRenderState.Build>(frame.textState)
    }

    @Test
    fun `during the delay the build has not started, so not even its first piece shows`() {
        val during = buildAt(200f)
        assertTrue(during.elapsedMs < 0f, "200 ms into a 400 ms delay is before the build, was ${during.elapsedMs}")
        // An instant piece at the very start of the build (appear) is hidden until the build starts...
        val firstPiece = PieceSlotV2(address = "0", startMs = 0, endMs = 0)
        assertEquals(0f, firstPiece.rawProgressAt(during.elapsedMs))
        // ...and shows the moment it does.
        val started = buildAt(during.trackStartMs.toFloat())
        assertEquals(0f, started.elapsedMs)
        assertEquals(1f, firstPiece.rawProgressAt(started.elapsedMs))
    }
}

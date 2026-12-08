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
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A text node whose enter and chained exit both deliver piece by piece on step 0 shares one text
 * state. The exit, before it starts, must not replace the enter that is still revealing the text.
 */
class StepZeroTextDeliveryRenderTest {

    private val stage = Size(1920f, 1080f)

    private fun doc(vararg builds: Build) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "step-zero-text",
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "n",
                        frame = FrameSpec(100.0, 100.0, 800.0, 200.0),
                        text = TextPayload(RichTextValue.Plain("One two three four")),
                        builds = builds.toList(),
                    ),
                ),
            ),
        ),
    )

    private fun frame(d: DeckDocument, clock: DeckClock): EvaluatedNodeFrame {
        val slide = d.slides.single()
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = slide.nodes.single(),
            slide = slide,
            clock = clock,
            segmentPlan = SegmentPlanner.planSegment(d, "s0", beat = 0),
            stageSize = stage,
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = d.themes["t"], baseTheme = resolveDeckTheme(d, "t")),
            reducedMotion = false,
        )
    }

    private fun entrance(t: Float) = DeckClock(DocSegment.Entrance("s0"), t = t, effMs = 2000f)

    private fun assertMidReveal(d: DeckDocument, t: Float) {
        val state = assertIs<DocumentTextRenderState.Build>(frame(d, entrance(t)).textState, "piece-level state at $t ms")
        assertEquals(EffectBuildKind.Enter, state.kind, "the enter drives the text at $t ms, not the waiting exit")
        assertTrue(state.elapsedMs > 0f && state.elapsedMs < state.totalDurationMs, "mid-reveal at $t ms: ${state.elapsedMs} of ${state.totalDurationMs}")
    }

    private fun assertExitPlays(d: DeckDocument, t: Float) {
        val state = assertIs<DocumentTextRenderState.Build>(frame(d, entrance(t)).textState, "piece-level state at $t ms")
        assertEquals(EffectBuildKind.Exit, state.kind, "the exit drives the text once it starts")
    }

    private fun assertHiddenAtRest(d: DeckDocument) {
        val rest = frame(d, DeckClock(DocSegment.Rest("s0", 0), t = 0f, effMs = 0f))
        assertTrue(rest.isEffectivelyHidden || rest.layerState.alpha == 0f, "fully hidden at rest on step 0")
    }

    @Test
    fun `a word enter chained to a character exit reveals the text before the exit takes over`() {
        val d = doc(
            Build.Enter(beat = 0, effect = "dissolve", by = DeliveryBy.Word, durationMs = 800, id = "in"),
            Build.Exit(beat = 0, effect = "dissolve", by = DeliveryBy.Character, durationMs = 800, after = "n#in"),
            Build.Enter(beat = 1, effect = "dissolve", durationMs = 400),
        )
        assertMidReveal(d, 300f)
        assertExitPlays(d, 1200f)
        assertHiddenAtRest(d)
    }

    @Test
    fun `a keyboard enter chained to a keyboard exit types the text before the exit takes over`() {
        val d = doc(
            Build.Enter(beat = 0, effect = "keyboard", durationMs = 800, id = "in"),
            Build.Exit(beat = 0, effect = "keyboard", durationMs = 800, after = "n#in"),
            Build.Enter(beat = 1, effect = "dissolve", durationMs = 400),
        )
        assertMidReveal(d, 300f)
        assertExitPlays(d, 1200f)
        assertHiddenAtRest(d)
    }
}

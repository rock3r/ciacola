package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** How far a text that is on one slide only moves when a Magic Move plays a motion preset on it. */
class MagicMoveUnmatchedTextEmTest {

    private fun text(id: String) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = 100.0, w = 480.0),
        text = TextPayload(RichTextValue.Plain("Some text"), size = 40.0),
    )

    /** The vertical moves of the leaving and of the arriving text, when layout makes both [height] high. */
    private fun moves(height: Float): Pair<Float, Float> {
        val transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, unmatchedExit = "rise", unmatchedEnter = "rise")
        val doc = DeckDocument(
            id = "unmatched-text",
            slides = listOf(
                SlideSpec(id = "a", transition = transition, nodes = listOf(text("old"))),
                SlideSpec(id = "b", nodes = listOf(text("new"))),
            ),
        )
        val effects = MagicMoveUnmatchedEffects.evaluate(
            transition = transition,
            plan = SegmentPlanner.planTransition(doc, "a", "b"),
            tMs = 500f,
            nodesById = doc.slides.flatMap { it.nodes }.associateBy { it.id }::get,
            stageSize = Size(1920f, 1080f),
            density = 1f,
            reducedMotion = false,
            colorResolver = DocumentColorResolver(themeSpec = null, baseTheme = resolveDeckTheme(doc, null)),
            measuredSizeOf = { _, _ -> Size(480f, height) },
        )
        return effects.exits.getValue("old").translationY to effects.enters.getValue("new").translationY
    }

    @Test
    fun `a text with four lines moves as far as a text with one line`() {
        // One line of 40 px text is 48 high.
        val (oneLineOut, oneLineIn) = moves(48f)
        assertTrue(abs(oneLineOut) > 0.1f && abs(oneLineIn) > 0.1f, "both must be moving, got $oneLineOut and $oneLineIn")
        val (fourLinesOut, fourLinesIn) = moves(192f)
        assertEquals(oneLineOut, fourLinesOut, 0.01f, "the leaving text")
        assertEquals(oneLineIn, fourLinesIn, 0.01f, "the arriving text")
    }
}

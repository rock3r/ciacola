package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** An effect turned into a Change must leave the Change time to move, but must keep a duration that the author chose. */
class InstantEffectToChangeTest {

    private fun turned(build: Build): NodeSpec {
        val node = NodeSpec(
            id = "line",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 600.0, h = 100.0),
            text = TextPayload(value = RichTextValue.Plain("One two three")),
            builds = listOf(build),
        )
        return BuildChangeEdits.withBuildAsChange(node, 0)
    }

    private fun durationOf(build: Build): Int? = assertIs<Build.Change>(turned(build).builds.single()).durationMs

    @Test
    fun `Appear turned into a Change gets the duration of a new Change`() {
        val appear = Build.Exit(beat = 1, effect = "appear", durationMs = 0)
        assertEquals(500, durationOf(appear))
        assertEquals(500, durationOf(Build.Enter(beat = 1, effect = "appear", durationMs = 0)))

        val slide = SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(turned(appear)))
        val plan = SegmentPlanner.planSegment(DeckDocument(id = "d", slides = listOf(slide)), "s", beat = 1)
        assertEquals(500, plan.tracks.single().durationMs, "the Change takes time when it plays")
    }

    @Test
    fun `Keyboard turned into a Change does not last one keystroke`() {
        assertEquals(500, durationOf(Build.Enter(beat = 1, effect = "keyboard", durationMs = 50)))
    }

    @Test
    fun `a duration that the author chose stays`() {
        assertEquals(300, durationOf(Build.Enter(beat = 1, effect = "appear", durationMs = 300)))
        assertEquals(1200, durationOf(Build.Enter(beat = 1, effect = "keyboard", durationMs = 1200)))
        assertEquals(700, durationOf(Build.Exit(beat = 1, effect = "dissolve", durationMs = 700)))
        assertEquals(0, durationOf(Build.Exit(beat = 1, effect = "dissolve", durationMs = 0)), "typed by the author")
    }

    @Test
    fun `a spring still sets how long the Change takes`() {
        assertNull(durationOf(Build.Enter(beat = 1, effect = "appear", durationMs = 0, curve = Curve.Spring(0.8, 420.0))))
    }
}

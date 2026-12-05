package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A `change` build that sets or clears `repeat` takes effect at the beat it settles on: copies come
 * from the node resolved at the settled beat, never from the raw node. Stepping back restores the
 * earlier state. During the transition between two beats, in either direction, the copies show the
 * earlier beat.
 *
 * The node is a white square in the left half of the stage; its one copy lands [STEP] to the right,
 * alone in the right half, so ink in the right half means the copy is drawn.
 */
class RepeatChangeBuildTest {

    private fun doc(node: NodeSpec) = DeckDocument(
        id = "repeat-change",
        stage = compactStage(STAGE_W, STAGE_H),
        slides = listOf(
            SlideSpec(id = "a", background = Fill.Solid("#000000"), beats = List(2) { BeatSpec() }, nodes = listOf(node)),
        ),
    )

    private fun square(repeat: RepeatSpec?, set: JsonObject) = NodeSpec(
        id = "square",
        frame = FrameSpec(20.0, 40.0, 100.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Path("M0 0 L100 0 L100 100 L0 100 Z"), fill = Fill.Solid("#FFFFFF")),
        repeat = repeat,
        builds = listOf(Build.Change(beat = 1, set = set, durationMs = 400)),
    )

    private fun copyInk(frame: RenderedFrame): Int {
        var count = 0
        for (y in 0 until STAGE_H) for (x in STAGE_W / 2 until STAGE_W) if (frame.pixelRgba(x, y)[0] > 128) count++
        return count
    }

    private fun originalInk(frame: RenderedFrame): Int {
        var count = 0
        for (y in 40 until 140) for (x in 20 until 120) if (frame.pixelRgba(x, y)[0] > 128) count++
        return count
    }

    private data class Walk(
        val before: RenderedFrame,
        val mid: RenderedFrame,
        val after: RenderedFrame,
        val midBack: RenderedFrame,
        val back: RenderedFrame,
    )

    /** Beat 0 settled, halfway to beat 1, beat 1 settled, halfway back, and beat 0 settled again. */
    private fun walk(node: NodeSpec): Walk = DocumentStageHarness(doc(node)).use { h ->
        val before = h.settle(4)
        val mid = h.advanceAndCaptureAt(AdvanceDirection.Forward, 0.5f).first
        val after = h.settle(8)
        val midBack = h.advanceAndCaptureAt(AdvanceDirection.Backward, 0.5f).first
        Walk(before, mid, after, midBack, h.settle(8))
    }

    @Test
    fun `a change that adds repeat shows copies once it settles, and stepping back hides them`() {
        val set = buildJsonObject {
            putJsonObject("repeat") {
                put("count", 1)
                putJsonObject("step") {
                    put("x", STEP)
                    put("y", 0.0)
                }
            }
        }
        val w = walk(square(repeat = null, set = set))
        for ((frame, what) in listOf(w.before to "beat 0", w.after to "beat 1", w.back to "back on beat 0")) {
            assertTrue(originalInk(frame) > 9_000, "$what: the original draws")
        }
        assertEquals(0, copyInk(w.before), "beat 0: no copies before the change")
        assertEquals(0, copyInk(w.mid), "halfway to beat 1: the copies show beat 0, the earlier beat")
        assertTrue(copyInk(w.after) > 9_000, "beat 1: the change added a copy")
        assertEquals(0, copyInk(w.midBack), "halfway back: the copies show beat 0, the earlier beat")
        assertEquals(0, copyInk(w.back), "back on beat 0: the copy is gone again")
    }

    @Test
    fun `a change that sets repeat to null hides the copies, and stepping back restores them`() {
        val set = buildJsonObject { put("repeat", JsonNull) }
        val w = walk(square(repeat = RepeatSpec(count = 1, step = Vec2(STEP, 0.0)), set = set))
        assertTrue(copyInk(w.before) > 9_000, "beat 0: the node's own repeat draws a copy")
        assertTrue(copyInk(w.mid) > 9_000, "halfway to beat 1: the copies show beat 0, the earlier beat")
        assertEquals(0, copyInk(w.after), "beat 1: a null repeat draws no copies, not the raw node's")
        assertTrue(originalInk(w.after) > 9_000, "beat 1: the original still draws")
        assertTrue(copyInk(w.midBack) > 9_000, "halfway back: the copies show beat 0, the earlier beat")
        assertTrue(copyInk(w.back) > 9_000, "back on beat 0: the copy is restored")
    }

    private companion object {
        const val STAGE_W = 950
        const val STAGE_H = 240
        const val STEP = 480.0
    }
}

package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.FrameSpec
import kotlin.test.Test
import kotlin.test.assertEquals

/** A text frame never shrinks below the text it holds at its current width (#191). */
class TextFrameResizeTest {

    /** A paragraph that wraps: 80 units per line, one line per 400 units of width. */
    private val textHeightAt: (Double) -> Double = { width -> 80.0 * kotlin.math.ceil(1600.0 / width) }

    private val start = FrameSpec(x = 128.0, y = 240.0, w = 1600.0, h = 120.0)

    @Test
    fun `dragging the bottom edge up stops at the text height`() {
        val next = computeResizedFrame(StageResizeHandle.S, start, 0.0, -100.0, minHeightForWidth = textHeightAt)
        assertEquals(80.0, next.h, "one line at full width")
        assertEquals(240.0, next.y)
    }

    @Test
    fun `a corner drag that narrows the text keeps the bottom and fits the wrapped lines`() {
        // NW 400 right and 100 down: 1200 wide wraps to two lines (160).
        val next = computeResizedFrame(StageResizeHandle.NW, start, 400.0, 100.0, minHeightForWidth = textHeightAt)
        assertEquals(1200.0, next.w)
        assertEquals(160.0, next.h)
        assertEquals(240.0 + 120.0 - 160.0, next.y, "the bottom edge stays put")
    }

    @Test
    fun `narrowing from the side grows the frame downward to fit the wrapped lines`() {
        // W 800 right: 800 wide wraps to two lines, taller than the 120 frame.
        val next = computeResizedFrame(StageResizeHandle.W, start, 800.0, 0.0, minHeightForWidth = textHeightAt)
        assertEquals(800.0, next.w)
        assertEquals(160.0, next.h)
        assertEquals(240.0, next.y, "the top edge stays put")
    }

    @Test
    fun `a frame taller than its text can still shrink down to the text`() {
        val tall = start.copy(h = 400.0)
        val next = computeResizedFrame(StageResizeHandle.S, tall, 0.0, -250.0, minHeightForWidth = textHeightAt)
        assertEquals(150.0, next.h, "above the 80 text height the drag is free")
    }
}

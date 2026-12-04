package dev.sebastiano.ciacola.replications.smooth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The physics-mode selection rect cuts the p's descender first, then the f, at fixed track fractions. */
class SmoothRectMaskOverhangTest {

    private val pCut = 51f
    private val fCut = 729f
    private val perimeter = 1286f

    @Test
    fun `the stroke crosses each cut line exactly at its cut fraction`() {
        assertEquals(0f, overhangStrokeLength(0f, pCut, fCut, perimeter))
        assertEquals(pCut, overhangStrokeLength(OVERHANG_P_CUT_FRACTION, pCut, fCut, perimeter), 0.001f)
        assertEquals(fCut, overhangStrokeLength(OVERHANG_F_CUT_FRACTION, pCut, fCut, perimeter), 0.001f)
        assertEquals(perimeter, overhangStrokeLength(1f, pCut, fCut, perimeter), 0.001f)
        assertTrue(OVERHANG_P_CUT_FRACTION < OVERHANG_F_CUT_FRACTION, "the p is cut before the f")
    }

    @Test
    fun `the stroke only ever grows, so the rect never retracts`() {
        var last = -1f
        for (i in 0..1000) {
            val length = overhangStrokeLength(i / 1000f, pCut, fCut, perimeter)
            assertTrue(length >= last, "stroke shrank at ${i / 1000f}: $length < $last")
            last = length
        }
    }
}

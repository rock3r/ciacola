package dev.sebastiano.ciacola.sim

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SvgPolylineTest {
    @Test
    fun straightSegmentsKeepTheirPoints() {
        val line = assertNotNull(SvgPolyline.flatten("M0 0 L10 0 H10 V20 l-10 0 Z"))
        assertContentEquals(floatArrayOf(0f, 0f, 10f, 0f, 10f, 0f, 10f, 20f, 0f, 20f, 0f, 0f), line.points)
        assertContentEquals(intArrayOf(0), line.contourStarts)
    }

    @Test
    fun curvesAreFlattenedAndEndOnTheirEndPoint() {
        val curve = assertNotNull(SvgPolyline.flatten("M0 0 C0 10 10 10 10 0 Q15 -10 20 0"))
        val n = curve.points.size / 2
        assertTrue(n > 20, "expected flattened curve points, got $n")
        assertEquals(20f, curve.points[curve.points.size - 2], 1e-4f)
        assertEquals(0f, curve.points.last(), 1e-4f)
    }

    @Test
    fun everyMoveStartsANewContour() {
        val two = assertNotNull(SvgPolyline.flatten("M0 0 L10 0 M0 10 L10 10"))
        assertContentEquals(intArrayOf(0, 2), two.contourStarts)
    }

    @Test
    fun emptyOrGarbagePathsHaveNoShape() {
        assertNull(SvgPolyline.flatten(""))
        assertNull(SvgPolyline.flatten("hello"))
    }

    @Test
    fun arcFlagsNeedNoSeparators() {
        val line = assertNotNull(SvgPolyline.flatten("M0 0a10 10 0 0120 0 10 10 0 0120 0L40 30"))
        assertContentEquals(floatArrayOf(0f, 0f, 20f, 0f, 40f, 0f, 40f, 30f), line.points)
    }

    @Test
    fun lettersThatAreNoCommandsAreStillSkipped() {
        val line = assertNotNull(SvgPolyline.flatten("M0 0 L10px 0px L10 20"))
        assertContentEquals(floatArrayOf(0f, 0f, 10f, 0f, 10f, 20f), line.points)
    }
}

package dev.sebastiano.ciacola.document.render

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Setting or clearing an optional loupe field animates from the value it renders with. */
class LoupeInterpolationTest {
    @Test
    fun `an omitted side stands in its default`() {
        assertNull(lerpWithDefault(null, null, 260.0, 0.5))
        assertEquals(260.0, lerpWithDefault(null, 500.0, 260.0, 0.0))
        assertEquals(380.0, lerpWithDefault(null, 500.0, 260.0, 0.5))
        assertEquals(500.0, lerpWithDefault(null, 500.0, 260.0, 1.0))
        assertEquals(380.0, lerpWithDefault(500.0, null, 260.0, 0.5))
        assertEquals(260.0, lerpWithDefault(500.0, null, 260.0, 1.0))
    }

    @Test
    fun `adding or removing the source blends the resolved values`() {
        assertNull(lerpOverride(null, null, 2.0, 4.0, 0.5))
        assertEquals(2.0, lerpOverride(null, null, 2.0, 4.0, 0.0, sourceChanges = true))
        assertEquals(3.0, lerpOverride(null, null, 2.0, 4.0, 0.5, sourceChanges = true))
        assertEquals(4.0, lerpOverride(null, null, 2.0, 4.0, 1.0, sourceChanges = true))
    }
}

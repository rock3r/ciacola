package dev.sebastiano.ciacola.capture

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SeamDifferenceTest {

    private val width = 640
    private val height = 360

    /** A grey picture where [level] gives the brightness of each pixel. */
    private fun picture(level: (x: Int, y: Int) -> Int) = ByteArray(width * height * 4) { i ->
        if (i % 4 == 3) -1 else level(i / 4 % width, i / 4 / width).toByte()
    }

    private fun box(left: Int, edge: Int = 255) = picture { x, y ->
        when {
            y !in 100 until 140 -> 0
            x == left -> edge
            x in left + 1 until left + 40 -> 255
            else -> 0
        }
    }

    private fun difference(beforeEnd: ByteArray, end: ByteArray, start: ByteArray) = seamDifference(beforeEnd, end, start, width, height)

    @Test
    fun `a jump is found with its place`() {
        val found = assertNotNull(difference(box(400), box(400), box(100)))
        // One cell of 4 pixels more on each side, from the blur.
        assertTrue(found.left in 92..100 && found.right in 440..448, "$found")
        assertTrue(found.top in 92..100 && found.bottom in 140..148, "$found")
        assertEquals(1.0, found.strength, 0.01)
        assertTrue(found.changed in 0.01..0.2, "$found")
    }

    @Test
    fun `equal frames and an edge that moves by less than a pixel are quiet`() {
        assertNull(difference(box(400), box(400), box(400)))
        assertNull(difference(box(400), box(400), box(400, edge = 90)))
    }

    @Test
    fun `fine noise is quiet`() {
        fun noise(seed: Int): ByteArray {
            val random = Random(seed)
            return picture { _, _ -> 110 + random.nextInt(36) }
        }
        assertNull(difference(noise(1), noise(2), noise(3)))
    }

    @Test
    fun `a picture that changes as much before the seam is quiet`() {
        assertNull(difference(box(100), box(400), box(100)))
    }
}

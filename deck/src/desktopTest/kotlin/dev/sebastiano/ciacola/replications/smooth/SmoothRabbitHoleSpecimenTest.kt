package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SmoothRabbitHoleSpecimenTest {
    @Test
    fun `camera rests at the top at depth 0 and on the yellow at depth 1, never moving backwards`() {
        assertEquals(0f, rabbitCameraY(0f))
        assertEquals(RABBIT_BOTTOM_Y, rabbitCameraY(1f), 0.5f)
        var previous = 0f
        for (i in 0..1000) {
            val cam = rabbitCameraY(i / 1000f)
            assertTrue(cam >= previous - 0.01f, "camera moved back at ${i / 1000f}")
            assertTrue(cam - previous < 12f, "camera jumped at ${i / 1000f}")
            previous = cam
        }
    }

    @Test
    fun `rabbit only moves down the burrow and leaves the frame before the yellow shows`() {
        val pose = FloatArray(3)
        var previousY = Float.NEGATIVE_INFINITY
        for (i in 180..1000) {
            val depth = i / 1000f
            rabbitPose(depth, pose)
            assertTrue(pose[1] >= previousY - 0.01f, "rabbit climbed back up at $depth")
            assertEquals(rabbitBurrowX(pose[1]), pose[0], 0.01f)
            previousY = pose[1]
            val cam = rabbitCameraY(depth)
            val yellowOnScreen = RABBIT_BOTTOM_Y - 70f - cam < 1080f
            if (yellowOnScreen) assertTrue(pose[1] - cam > 1080f + 100f, "rabbit still visible over the yellow at $depth")
        }
    }

    @Test
    fun `buried glyphs are deterministic and clear of the burrow`() {
        ImageComposeScene(width = 4, height = 4, density = Density(1f)) { }.close()
        val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr, cacheSize = 16)
        val first = placeRabbitFossils(measurer)
        val second = placeRabbitFossils(measurer)
        assertTrue(first.size >= 18, "only ${first.size} glyphs placed")
        assertEquals(first.map { it.x to it.y }, second.map { it.x to it.y })
        assertTrue(rabbitFossilsClearOfBurrow(first))
        for (a in first.indices) {
            for (b in a + 1 until first.size) {
                val dx = first[a].x - first[b].x
                val dy = first[a].y - first[b].y
                assertTrue(dx * dx + dy * dy > (first[a].radius + first[b].radius).let { it * it }, "glyphs $a and $b overlap")
            }
        }
    }
}

package dev.bnorm.storyboard.easel.internal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A slide of a fixed size, scaled to fit the space it gets. */
class FixedSizeTest {

    /** What a window or video of [width] by [height] shows: how many pixels the slide covers, and how many only in part. */
    private fun shown(width: Int, height: Int): String {
        val scene = ImageComposeScene(width, height) { FixedSize(SLIDE) { Box(Modifier.fillMaxSize().background(Color.White)) } }
        val image = scene.render()
        val pixels = image.toComposeImageBitmap().toPixelMap()
        image.close()
        scene.close()
        val alphas = (0 until height).flatMap { y -> (0 until width).map { x -> pixels[x, y].alpha } }
        val columns = (0 until width).count { pixels[it, height / 4].alpha == 1f }
        val rows = (0 until height).count { pixels[width / 4, it].alpha == 1f }
        return "$columns x $rows, ${alphas.count { it > 0f && it < 1f }} in part"
    }

    @Test
    fun `the slide covers whole pixels at every size`() {
        val expected = mapOf(
            IntSize(1280, 720) to "1280 x 720, 0 in part",
            IntSize(1024, 768) to "1024 x 576, 0 in part",
            // The slide would be 1365.33 pixels wide, or 562.5 high.
            IntSize(1366, 768) to "1366 x 768, 0 in part",
            IntSize(1000, 563) to "1000 x 563, 0 in part",
            // A free band stays next to a slide that would be 711.11 pixels wide.
            IntSize(1000, 400) to "712 x 400, 0 in part",
            // The shape of the slide, but half a pixel from its center to a whole one.
            IntSize(720, 405) to "720 x 405, 0 in part",
        )
        assertEquals(expected, expected.mapValues { (size, _) -> shown(size.width, size.height) })
    }

    /** As while a divider is dragged, one pixel at a time. */
    @Test
    fun `the slide grows steadily with its space and stays inside it`() {
        var space by mutableStateOf(IntSize(400, 300))
        var taken = IntSize.Zero
        var first = 0f to 0f
        var last = 0f to 0f
        val scene = ImageComposeScene(1000, 300) {
            Box(
                Modifier.layout { measurable, _ ->
                    val slide = measurable.measure(Constraints(maxWidth = space.width, maxHeight = space.height))
                    taken = IntSize(slide.width, slide.height)
                    layout(space.width, space.height) { slide.place(0, 0) }
                },
            ) {
                FixedSize(SLIDE) {
                    Box(Modifier.fillMaxSize()) {
                        Box(Modifier.onPlaced { c -> first = c.positionInRoot().let { it.x to it.y } })
                        Box(Modifier.align(Alignment.BottomEnd).onPlaced { c -> last = c.positionInRoot().let { it.x to it.y } })
                    }
                }
            }
        }
        var before = 0f to 0f
        for (width in 400..600) {
            space = IntSize(width, 300)
            scene.render().close()
            assertTrue(taken.width <= width && taken.height <= 300, "$taken in $space")
            assertTrue(last.first >= before.first && last.second >= before.second, "from $before to $last at $space")
            assertTrue(abs(first.first) < 1f && abs(first.second) < 1f, "the slide starts at $first in $space")
            val shape = (last.first - first.first) / (last.second - first.second)
            assertEquals(16f / 9f, shape, 0.001f, "the slide is stretched at $space")
            before = last
        }
        scene.close()
    }

    private companion object {
        val SLIDE = IntSize(1920, 1080)
    }
}

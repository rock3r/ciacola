package dev.sebastiano.ciacola.replications.shaders

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The shader boxes spread the rounding of soft colour changes, but never put a pattern on a flat colour. */
class SkslBoxDitherTest {

    private fun render(content: @Composable () -> Unit): PixelMap = OffscreenSceneThread.invokeAndWait {
        val scene = ImageComposeScene(WIDTH, HEIGHT, Density(1f)) { content() }
        try {
            scene.render(0L).use { it.toComposeImageBitmap().toPixelMap() }
        } finally {
            scene.close()
        }
    }

    @Test
    fun aDarkRampHasNoColumnsOfOneColourThatFormABand() {
        // From 16 to 24 of 255 over 400 pixels: without dithering each step is 50 pixels wide.
        val ramp = """
            uniform float2 iResolution;
            uniform float uEnd;
            half4 main(float2 p) {
                return half4(half3(mix(16.0, uEnd, p.x / iResolution.x) / 255.0), 1.0);
            }
        """.trimIndent()
        val pixels = render { SingleFloatSkslBox(ramp, "uEnd", 24f, Modifier.fillMaxSize()) }
        var widest = 0
        var run = 0
        for (x in 0 until WIDTH) {
            run = if ((0 until HEIGHT).map { pixels[x, it] }.distinct().size == 1) run + 1 else 0
            widest = maxOf(widest, run)
        }
        // Where the ramp passes a value that 8 bits can store, a few columns have one colour with dithering too.
        assertTrue(widest <= 8, "the widest band is $widest pixels")
    }

    @Test
    fun aFlatShaderColourHasNoPattern() {
        // 0.1 is 25.5 of 255, right between two values.
        val pixels = render { Float4SkslBox(FLAT, "uColor", 0.1f, 0.1f, 0.1f, 1f, Modifier.fillMaxSize()) }
        val colours = buildSet { for (y in 0 until HEIGHT) for (x in 0 until WIDTH) add(pixels[x, y]) }
        assertEquals(1, colours.size, "colours of a flat shader: $colours")
    }

    private companion object {
        const val WIDTH = 400
        const val HEIGHT = 16
        val FLAT = """
            uniform float2 iResolution;
            uniform float4 uColor;
            half4 main(float2 p) {
                return half4(uColor);
            }
        """.trimIndent()
    }
}

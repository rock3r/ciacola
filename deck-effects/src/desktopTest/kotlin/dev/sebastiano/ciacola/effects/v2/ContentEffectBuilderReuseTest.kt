package dev.sebastiano.ciacola.effects.v2

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.sebastiano.ciacola.effects.compileOrGetSkslEffect
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.RuntimeShaderBuilder

@OptIn(ExperimentalComposeUiApi::class)
class ContentEffectBuilderReuseTest {

    // Offscreen scenes run on the AWT event thread, where Compose runs its layout-rect callbacks.
    @Test
    fun `animated content effect creates one shader builder and never recomposes`(): Unit = OffscreenSceneThread.invokeAndWait {
        val progress = mutableFloatStateOf(0.05f)
        var compositions = 0
        val scene = ImageComposeScene(width = 320, height = 200, density = Density(2f)) {
            SideEffect { compositions++ }
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .offset(40.dp, 20.dp)
                        .size(80.dp, 60.dp)
                        .applyContentEffect(
                            effectId = BuildEffects.SHIMMER,
                            kind = EffectBuildKind.Emphasis,
                            progress = { progress.floatValue },
                        )
                        .background(Color(0xFF3366AA)),
                )
            }
        }
        try {
            scene.render(0L)
            val buildersBefore = contentEffectBuildersCreated.get()
            val compositionsBefore = compositions
            val frames = 120
            for (frame in 1..frames) {
                progress.floatValue = 0.05f + 0.9f * frame / frames
                scene.render(frame * 16_666_667L).close()
            }
            assertEquals(
                0L,
                contentEffectBuildersCreated.get() - buildersBefore,
                "The builder made on the first frame must be reused for all $frames animated frames",
            )
            assertEquals(compositionsBefore, compositions, "Progress is read in the layer phase, so it must not recompose")
        } finally {
            scene.close()
        }
    }

    @Test
    fun `reused builder renders the same pixels as a fresh builder per frame`() {
        val target = 0.45f
        val progress = mutableFloatStateOf(0.1f)
        val reused = renderScene({ Modifier.applyContentEffect(BuildEffects.SHIMMER, EffectBuildKind.Emphasis, { progress.floatValue }) }) { render ->
            // Sweep through other values first, so stale uniforms would show.
            for (p in listOf(0.1f, 0.8f, 0.3f, 0.95f)) {
                progress.floatValue = p
                render()
            }
            progress.floatValue = target
            render()
        }
        val freshPerFrame = renderScene({ Modifier.freshBuilderShimmer(target) }) { render -> render() }
        assertTrue(maxChannelDiff(freshPerFrame, reused) == 0, "Reused builder output must match the old per-frame builder output")
    }

    /** The pre-change implementation: a new builder created and closed on every layer update. */
    private fun Modifier.freshBuilderShimmer(progress: Float): Modifier {
        val effect = compileOrGetSkslEffect(ContentEffectShaders.skslFor(BuildEffects.SHIMMER)!!).getOrThrow()
        return graphicsLayer {
            val builder = RuntimeShaderBuilder(effect)
            try {
                builder.uniform("iResolution", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
                builder.uniform("uProgress", progress)
                val dir = EffectArgs.Empty.direction8("direction", EffectDirection8.TopLeftToBottomRight).unitVector()
                builder.uniform("uDir", dir.x, dir.y)
                builder.uniform("uInk", 0f, 0f, 1f, 1f)
                builder.uniform("uHighlightColor", 1f, 1f, 1f, 1f)
                builder.uniform("uIntensity", 1.15f)
                builder.uniform("uIsEmphasis", 1f)
                renderEffect = ImageFilter.makeRuntimeShader(builder, "content", null).asComposeRenderEffect()
            } finally {
                builder.close()
            }
        }
    }

    // Offscreen scenes run on the AWT event thread, with Compose's layout-rect callbacks.
    private fun renderScene(effect: () -> Modifier, drive: (render: () -> Unit) -> Unit): ByteArray = OffscreenSceneThread.invokeAndWait {
        var time = 0L
        var last: SkiaImage? = null
        val scene = ImageComposeScene(width = 320, height = 200, density = Density(2f)) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .offset(40.dp, 20.dp)
                        .size(80.dp, 60.dp)
                        .then(effect())
                        .background(Color(0xFF3366AA)),
                )
            }
        }
        try {
            drive {
                last?.close()
                last = scene.render(time)
                time += 16_666_667L
            }
            readImageRgba(last!!)
        } finally {
            last?.close()
            scene.close()
        }
    }

    private fun readImageRgba(image: SkiaImage): ByteArray {
        val info = ImageInfo(image.width, image.height, ColorType.RGBA_8888, ColorAlphaType.PREMUL)
        val bmp = Bitmap()
        try {
            bmp.allocPixels(info)
            image.readPixels(bmp, 0, 0)
            return bmp.readPixels(info, image.width * 4, 0, 0) ?: ByteArray(image.width * image.height * 4)
        } finally {
            bmp.close()
        }
    }

    private fun maxChannelDiff(a: ByteArray, b: ByteArray): Int {
        var maxD = 0
        for (i in a.indices) {
            val d = abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
            if (d > maxD) maxD = d
        }
        return maxD
    }
}

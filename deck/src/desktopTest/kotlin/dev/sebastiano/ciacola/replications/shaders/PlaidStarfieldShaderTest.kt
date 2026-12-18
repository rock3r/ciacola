package dev.sebastiano.ciacola.replications.shaders

import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.sebastiano.ciacola.decks.OffscreenGpuContext
import dev.sebastiano.ciacola.decks.buildShadersQuickieSpecimens
import dev.sebastiano.ciacola.document.SkslMetalReservedNames
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.Surface

/**
 * The plaid starfield shader once named a local variable `thread`, a reserved word in the Metal
 * shading language. Skia passes the names of a function that it does not inline to Metal
 * unchanged, so a Metal compile of the shader failed. Skia tried that compile again on every
 * frame, which slowed the slide down, and an offscreen Metal surface drew nothing at all. These
 * tests keep the shaders free of such names, with the word list in [SkslMetalReservedNames], and
 * check that they draw on the GPU the app uses.
 */
class PlaidStarfieldShaderTest {

    private companion object {
        const val WIDTH: Int = 960
        const val HEIGHT: Int = 540

    }

    private val directShaders: Map<String, String> =
        ShadersSpecimensCatalog.allSkslSources.filterValues { "uniform shader" !in it }

    /** Uses the same check as the deck check's warning on user shaders. */
    @Test
    fun noShaderUsesAMetalReservedWordAsAName() {
        for ((id, sksl) in ShadersSpecimensCatalog.allSkslSources) {
            val found = SkslMetalReservedNames.findDeclared(sksl)
            assertTrue(found.isEmpty(), "$id declares Metal reserved words: ${found.map { "${it.word} (line ${it.line})" }}")
        }
    }

    @Test
    fun everyShaderSpecimenDeclaresItsSourceForTheDeckCheck() {
        val declared = buildShadersQuickieSpecimens().all.filter { it.skslSources.isNotEmpty() }
        assertEquals(ShadersSpecimensCatalog.allSkslSources.keys, declared.map { it.id }.toSet())
        for (decl in declared) {
            assertEquals(listOf(ShadersSpecimensCatalog.allSkslSources.getValue(decl.id)), decl.skslSources, decl.id)
        }
    }

    @Test
    fun everyFullFrameShaderDrawsOnTheHostGpu() {
        val gpu = openGpuOrNull() ?: return
        try {
            for ((id, sksl) in directShaders) {
                val pixels = OffscreenSceneThread.invokeAndWait { render(sksl, iTime = 1.7f, gpu) }
                val opaque = (3 until pixels.size step 4).count { pixels[it].toInt() and 0xFF == 0xFF }
                assertTrue(opaque == WIDTH * HEIGHT, "$id drew $opaque of ${WIDTH * HEIGHT} pixels on ${gpu.apiLabel}")
            }
        } finally {
            OffscreenSceneThread.invokeAndWait { gpu.close() }
        }
    }

    @Test
    fun plaidStarfieldOnTheHostGpuMatchesTheRasterRender() {
        val gpu = openGpuOrNull() ?: return
        val sksl = ShadersShowcaseSkslSources.PlaidHyperspaceStarfield
        val times = listOf(0f, 0.9f, 1.7f, 3.14f, 4.4f, 6.1f)
        try {
            val diffs = times.map { iTime ->
                val raster = render(sksl, iTime, gpu = null)
                val onGpu = OffscreenSceneThread.invokeAndWait { render(sksl, iTime, gpu) }
                PixelDiff.of(raster, onGpu)
            }
            println("plaid starfield, raster vs ${gpu.apiLabel} per time: $diffs")
            // Skia's CPU pipeline and the GPU compute sin, fract and smoothstep with different
            // precision. The star hash and the far tunnel rings magnify that, so a few small
            // spots differ (measured on Metal: mean under 1 step of 255, about 2% of pixels more
            // than 8 steps). A missing or wrong draw differs on most pixels.
            for ((iTime, diff) in times.zip(diffs)) {
                assertTrue(diff.meanAbs < 2.0, "t=$iTime: mean channel difference ${diff.meanAbs}")
                assertTrue(diff.fractionOver8 < 0.05, "t=$iTime: ${diff.fractionOver8} of pixels differ by more than 8")
            }
        } finally {
            OffscreenSceneThread.invokeAndWait { gpu.close() }
        }
    }

    private data class PixelDiff(val maxAbs: Int, val meanAbs: Double, val fractionOver8: Double) {
        companion object {
            fun of(a: ByteArray, b: ByteArray): PixelDiff {
                var maxAbs = 0
                var sum = 0L
                var over8 = 0
                for (px in a.indices step 4) {
                    var pxMax = 0
                    for (c in 0 until 3) {
                        val d = abs((a[px + c].toInt() and 0xFF) - (b[px + c].toInt() and 0xFF))
                        sum += d
                        pxMax = max(pxMax, d)
                    }
                    maxAbs = max(maxAbs, pxMax)
                    if (pxMax > 8) over8++
                }
                val pixels = a.size / 4
                return PixelDiff(maxAbs, sum.toDouble() / (pixels * 3), over8.toDouble() / pixels)
            }
        }
    }

    private fun openGpuOrNull(): OffscreenGpuContext? =
        runCatching { OffscreenSceneThread.invokeAndWait { OffscreenGpuContext.forHost() } }.getOrNull()

    /** Draws [sksl] full frame and returns RGBA bytes. A dropped draw leaves transparent pixels. */
    private fun render(sksl: String, iTime: Float, gpu: OffscreenGpuContext?): ByteArray {
        val info = ImageInfo(WIDTH, HEIGHT, ColorType.RGBA_8888, ColorAlphaType.PREMUL)
        val surface = if (gpu == null) {
            Surface.makeRaster(info)
        } else {
            Surface.makeRenderTarget(gpu.directContext, false, info) ?: error("no ${WIDTH}x$HEIGHT GPU target")
        }
        val effect = RuntimeEffect.makeForShader(sksl)
        val builder = RuntimeShaderBuilder(effect)
        try {
            surface.canvas.clear(0)
            builder.uniform("iResolution", WIDTH.toFloat(), HEIGHT.toFloat())
            if ("iTime" in sksl) builder.uniform("iTime", iTime)
            if ("uPlaidMix" in sksl) builder.uniform("uPlaidMix", 0.65f)
            val shader = builder.makeShader()
            val paint = Paint().apply { this.shader = shader }
            surface.canvas.drawRect(Rect.makeWH(WIDTH.toFloat(), HEIGHT.toFloat()), paint)
            gpu?.directContext?.flushAndSubmit(surface, syncCpu = true)
            paint.close()
            shader.close()
            val bitmap = Bitmap().apply { allocPixels(info) }
            check(surface.readPixels(bitmap, 0, 0)) { "readPixels failed" }
            val bytes = bitmap.readPixels(info, info.minRowBytes, 0, 0)
            bitmap.close()
            return bytes ?: error("no pixels")
        } finally {
            builder.close()
            effect.close()
            surface.close()
        }
    }
}

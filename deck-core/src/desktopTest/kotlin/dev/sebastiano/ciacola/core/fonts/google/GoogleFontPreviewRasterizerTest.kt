package dev.sebastiano.ciacola.core.fonts.google

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.platform.Font
import java.io.File
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Typeface

@OptIn(ExperimentalTestApi::class)
class GoogleFontPreviewRasterizerTest {

    @Test
    fun `draws a bundled font into a white 2x alpha-mask PNG`() {
        val png = assertNotNull(GoogleFontPreviewRasterizer.rasterize(bundledFont("Inter-Regular.ttf"), "Inter"))
        val pixels = decodeUnpremul(png)

        val fontPx = GoogleFontPreviewRasterizer.FONT_SIZE_DP * GoogleFontPreviewRasterizer.SCALE
        assertTrue(pixels.height >= fontPx.roundToInt(), "The preview is ${pixels.height} px tall, less than the 2x text size $fontPx.")
        assertTrue(pixels.width in 40..(GoogleFontPreviewRasterizer.MAX_WIDTH_DP * GoogleFontPreviewRasterizer.SCALE).roundToInt())

        var inked = 0
        var partial = 0
        for (y in 0 until pixels.height) {
            for (x in 0 until pixels.width) {
                val argb = pixels.argb(x, y)
                val alpha = argb ushr 24
                if (alpha == 0) continue
                inked++
                if (alpha in 1..254) partial++
                assertEquals(0xFFFFFF, argb and 0xFFFFFF, "Pixel ($x, $y) is not white, so a tint would change its hue.")
            }
        }
        assertTrue(inked > 100, "The preview has only $inked visible pixels.")
        assertTrue(partial > 0, "The edges are not anti-aliased.")
        assertEquals(0, pixels.argb(0, 0) ushr 24, "The background is not transparent.")
    }

    @Test
    fun `closes the temporary Skia typeface`() {
        val seen = mutableListOf<Typeface>()
        assertNotNull(GoogleFontPreviewRasterizer.rasterize(bundledFont("JetBrainsMono-Regular.ttf"), "JetBrains Mono") { seen += it })
        assertNull(GoogleFontPreviewRasterizer.rasterize(bundledFont("Inter-Regular.ttf"), "中文") { seen += it })

        assertEquals(2, seen.size)
        assertTrue(seen.all { it.isClosed }, "A typeface was left open.")
    }

    @Test
    fun `adds nothing to Compose's global typeface cache`() {
        val before = globalTypefaceCacheKeys()
        repeat(5) { index ->
            assertNotNull(GoogleFontPreviewRasterizer.rasterize(bundledFont("Inter-Regular.ttf"), "Inter $index"))
        }
        assertEquals(before, globalTypefaceCacheKeys(), "Drawing previews changed Compose's typeface cache.")

        // The probe sees real entries: loading a font the Compose way changes the same cache.
        runComposeUiTest {
            var resolver: FontFamily.Resolver? = null
            setContent { resolver = LocalFontFamilyResolver.current }
            waitForIdle()
            assertNotNull(resolver).resolve(FontFamily(Font("preview-probe-${System.nanoTime()}", bundledFont("Inter-Bold.ttf"))))
        }
        assertNotEquals(before, globalTypefaceCacheKeys(), "The probe did not see a font loaded through Compose.")
    }

    @Test
    fun `no ink is cut at the top or bottom`() {
        val pixels = decodeUnpremul(assertNotNull(GoogleFontPreviewRasterizer.rasterize(bundledFont("Inter-Regular.ttf"), "Typography \u00C9g")))
        assertEdgesClear(pixels)
    }

    @Test
    fun `a font taller than the height cap is drawn smaller, not cut`() {
        val fontPx = GoogleFontPreviewRasterizer.FONT_SIZE_DP * GoogleFontPreviewRasterizer.SCALE
        // Inter's ascent plus descent is about 1.2 em, so a cap of 0.8 em forces the fit path.
        val capped = decodeUnpremul(
            assertNotNull(GoogleFontPreviewRasterizer.rasterize(bundledFont("Inter-Regular.ttf"), "Typography", maxHeightFactor = 0.8f)),
        )
        val natural = decodeUnpremul(assertNotNull(GoogleFontPreviewRasterizer.rasterize(bundledFont("Inter-Regular.ttf"), "Typography")))

        assertEdgesClear(capped)
        assertTrue(capped.height <= ceil(fontPx * 0.8f).toInt() + 2, "The capped preview is ${capped.height} px tall.")
        assertTrue(capped.height < natural.height)
        assertTrue(capped.width < natural.width, "The line was not drawn at the smaller size (${capped.width} vs ${natural.width} px).")
        // Same text, smaller size: the ink keeps its proportions instead of losing a band.
        val ratio = capped.inkRows().toFloat() / natural.inkRows()
        val widthRatio = capped.width.toFloat() / natural.width
        assertEquals(widthRatio, ratio, 0.12f, "The ink height ratio $ratio does not match the width ratio $widthRatio.")
    }

    private fun assertEdgesClear(pixels: Pixels) {
        assertTrue(pixels.inkRows() > 0)
        for (x in 0 until pixels.width) {
            assertEquals(0, pixels.argb(x, 0) ushr 24, "Ink touches the top row at x = $x.")
            assertEquals(0, pixels.argb(x, pixels.height - 1) ushr 24, "Ink touches the bottom row at x = $x.")
        }
    }

    @Test
    fun `returns null for a font without the needed glyphs`() {
        assertNull(GoogleFontPreviewRasterizer.rasterize(bundledFont("Inter-Regular.ttf"), "中文"))
    }

    @Test
    fun `returns null for bytes that are not a font`() {
        assertNull(GoogleFontPreviewRasterizer.rasterize(ByteArray(64) { it.toByte() }, "Inter"))
        assertNull(GoogleFontPreviewRasterizer.rasterize(ByteArray(0), "Inter"))
        assertNull(GoogleFontPreviewRasterizer.rasterize(bundledFont("Inter-Regular.ttf"), "   "))
    }

    @Test
    fun `cuts a very long name at the maximum width`() {
        val png = assertNotNull(GoogleFontPreviewRasterizer.rasterize(bundledFont("Inter-Regular.ttf"), "Inter ".repeat(40)))
        assertEquals((GoogleFontPreviewRasterizer.MAX_WIDTH_DP * GoogleFontPreviewRasterizer.SCALE).roundToInt(), decodeUnpremul(png).width)
    }

    private class Pixels(val width: Int, val height: Int, private val bytes: ByteArray) {
        /** The unpremultiplied colour at ([x], [y]) as `0xAARRGGBB`. */
        fun argb(x: Int, y: Int): Int {
            val i = (y * width + x) * 4
            val r = bytes[i].toInt() and 0xFF
            val g = bytes[i + 1].toInt() and 0xFF
            val b = bytes[i + 2].toInt() and 0xFF
            val a = bytes[i + 3].toInt() and 0xFF
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        /** How many rows hold at least one visible pixel. */
        fun inkRows(): Int = (0 until height).count { y -> (0 until width).any { x -> argb(x, y) ushr 24 != 0 } }
    }

    private fun decodeUnpremul(png: ByteArray): Pixels = Image.makeFromEncoded(png).use { image ->
        val info = ImageInfo(image.width, image.height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
        Bitmap().use { bitmap ->
            bitmap.allocPixels(info)
            assertTrue(image.readPixels(bitmap, 0, 0))
            Pixels(image.width, image.height, assertNotNull(bitmap.readPixels(info, info.minRowBytes, 0, 0)))
        }
    }
}

/** A font file from the deck's bundled fonts, read in place, so no test needs the network. */
internal fun bundledFont(name: String): ByteArray {
    val dir = listOf(File("deck/src/desktopMain/resources/fonts"), File("../deck/src/desktopMain/resources/fonts"))
        .firstOrNull { it.isDirectory }
        ?: error("Could not locate deck/src/desktopMain/resources/fonts from ${File(".").absolutePath}")
    return File(dir, name).readBytes()
}

/**
 * The keys of Compose's process-wide typeface request cache (`GlobalTypefaceRequestCache` in
 * `FontFamilyResolver.kt`). Compose keeps it internal, so the test reads it by reflection.
 */
internal fun globalTypefaceCacheKeys(): Set<Any> {
    val holder = Class.forName("androidx.compose.ui.text.font.FontFamilyResolverKt")
    val getter = holder.declaredMethods.first { it.name.startsWith("getGlobalTypefaceRequestCache") }
    getter.isAccessible = true
    val cache = getter.invoke(null)
    val field = cache.javaClass.getDeclaredField("resultCache")
    field.isAccessible = true
    val lru = field.get(cache) as androidx.collection.LruCache<*, *>
    return lru.snapshot().keys.filterNotNull().toSet()
}

package dev.sebastiano.ciacola.core.fonts

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FontMetricsExtractorTest {

    private fun bundledFont(name: String): File {
        val dir = listOf(File("deck/src/desktopMain/resources/fonts"), File("../deck/src/desktopMain/resources/fonts"))
            .firstOrNull { it.isDirectory }
            ?: error("Could not locate deck/src/desktopMain/resources/fonts from ${File(".").absolutePath}")
        return File(dir, name)
    }

    private fun metricsOf(name: String): FontMetrics =
        assertNotNull(FontMetricsExtractor.extract(bundledFont(name).readBytes()), "No metrics for $name")

    @Test
    fun `every bundled Latin font yields ratios in plausible ranges`() {
        val dir = bundledFont("Inter-Regular.ttf").parentFile
        val files = dir.listFiles { f -> f.extension == "ttf" && !f.name.startsWith("NotoEmoji") }.orEmpty()
        assertTrue(files.size >= 20)
        for (file in files) {
            val metrics = assertNotNull(FontMetricsExtractor.extract(file.readBytes()), file.name)
            assertTrue(metrics.problems.isEmpty(), "${file.name}: ${metrics.problems}")
            assertEquals(true, metrics.hasLatinCoverage, file.name)
            assertTrue(metrics.xHeightRatio!! in 0.6f..0.85f, "${file.name} xHeightRatio=${metrics.xHeightRatio}")
            assertTrue(metrics.capWidthRatio!! in 0.5f..1.2f, "${file.name} capWidthRatio=${metrics.capWidthRatio}")
            assertTrue(metrics.contrastRatio!! in 0f..1f, "${file.name} contrastRatio=${metrics.contrastRatio}")
            assertTrue(metrics.serifScore!! < 0.3f, "${file.name} is sans but serifScore=${metrics.serifScore}")
            assertNotNull(metrics.familyName, file.name)
        }
    }

    @Test
    fun `JetBrains Mono is monospaced and Inter is not`() {
        val mono = metricsOf("JetBrainsMono-Regular.ttf")
        assertEquals("JetBrains Mono", mono.familyName)
        assertEquals(true, mono.isMono)
        assertEquals(FontSubStyle.Mono, mono.subStyle)

        val inter = metricsOf("Inter-Regular.ttf")
        assertEquals("Inter", inter.familyName)
        assertEquals(false, inter.isMono)
        assertEquals(FontSubStyle.Sans, inter.subStyle)
        assertEquals(400, inter.weightClass)
        assertEquals(false, inter.isItalic)
    }

    @Test
    fun `variable fonts expose their axes and italic faces report italics`() {
        val roboto = metricsOf("Roboto-VariableFont_wdth_wght.ttf")
        assertTrue(roboto.isVariable)
        assertEquals(setOf("wght", "wdth"), roboto.variationAxes.map { it.tag }.toSet())
        assertNotNull(roboto.weightAxis)

        val hankenItalic = metricsOf("HankenGrotesk-Italic-VariableFont_wght.ttf")
        assertEquals("Hanken Grotesk", hankenItalic.familyName)
        assertEquals(true, hankenItalic.isItalic)
        assertEquals(true, metricsOf("JetBrainsMono-BoldItalic.ttf").isItalic)
    }

    @Test
    fun `heavier weights of the same family have more stroke contrast than the thinnest`() {
        val thin = metricsOf("Inter-Thin.ttf").contrastRatio!!
        val black = metricsOf("Inter-Black.ttf").contrastRatio!!
        assertTrue(black > thin, "Inter Black contrast $black should exceed Inter Thin contrast $thin")
    }

    @Test
    fun `emoji and handwriting fonts get specialist sub-styles`() {
        val emoji = metricsOf("NotoEmoji-VariableFont_wght.ttf")
        assertEquals(FontSubStyle.Symbol, emoji.subStyle)
        assertEquals(false, emoji.hasLatinCoverage)
        assertNull(emoji.xHeightRatio)

        assertEquals(FontSubStyle.Script, metricsOf("NanumPenScript-Regular.ttf").subStyle)
    }

    @Test
    fun `serif outlines score higher than sans outlines`() {
        val sans = assertNotNull(FontMetricsExtractor.extract(OutlineFontFixture.build("Fixture Sans", serifs = false, highContrast = false)))
        val serif = assertNotNull(FontMetricsExtractor.extract(OutlineFontFixture.build("Fixture Serif", serifs = true, highContrast = true)))
        val slab = assertNotNull(FontMetricsExtractor.extract(OutlineFontFixture.build("Fixture Slab", serifs = true, highContrast = false)))

        assertEquals(0f, sans.serifScore)
        assertTrue(serif.serifScore!! > 0.8f, "serifScore=${serif.serifScore}")
        assertTrue(serif.serifScore!! > sans.serifScore!!)
        assertEquals(FontSubStyle.Sans, sans.subStyle)
        assertEquals(FontSubStyle.Serif, serif.subStyle)
        assertEquals(FontSubStyle.Slab, slab.subStyle)

        assertEquals(0f, sans.contrastRatio!!, 0.01f)
        assertEquals(0.8f, serif.contrastRatio!!, 0.01f)
    }

    @Test
    fun `old OS 2 tables fall back to measuring x-height and cap height from outlines`() {
        val modern = assertNotNull(FontMetricsExtractor.extract(OutlineFontFixture.build("Fixture", os2Version = 4, xHeight = 520)))
        assertEquals(520f / 700f, modern.xHeightRatio!!, 0.001f)
        assertFalse("xHeight" in modern.measuredFromOutlines)

        val legacy = assertNotNull(FontMetricsExtractor.extract(OutlineFontFixture.build("Fixture", os2Version = 1)))
        assertEquals(500f / 700f, legacy.xHeightRatio!!, 0.001f)
        assertTrue("xHeight" in legacy.measuredFromOutlines)
        assertTrue("capHeight" in legacy.measuredFromOutlines)
    }

    @Test
    fun `measured x-height of a real font agrees with its OS 2 value`() {
        val original = bundledFont("Inter-Regular.ttf").readBytes()
        val declared = assertNotNull(FontMetricsExtractor.extract(original)).xHeightRatio!!
        val os2 = tableBytes(original, "OS/2")
        val legacyOs2 = os2.copyOf(78).also { it[0] = 0; it[1] = 1 }
        val repacked = SyntheticTtfBuilder.repackSfnt(original, replacements = mapOf("OS/2" to legacyOs2))
        val measured = assertNotNull(FontMetricsExtractor.extract(repacked))
        assertTrue("xHeight" in measured.measuredFromOutlines)
        assertEquals(declared, measured.xHeightRatio!!, 0.02f)
    }

    @Test
    fun `fixed pitch declared in post marks a face as monospaced`() {
        val metrics = assertNotNull(FontMetricsExtractor.extract(OutlineFontFixture.build("Fixture Mono", fixedPitch = true)))
        assertEquals(true, metrics.isMono)
        assertEquals(FontSubStyle.Mono, metrics.subStyle)
    }

    @Test
    fun `non-font input returns null`() {
        assertNull(FontMetricsExtractor.extract(ByteArray(0)))
        assertNull(FontMetricsExtractor.extract(ByteArray(11)))
        assertNull(FontMetricsExtractor.extract("not a font at all, just text".toByteArray()))
        assertNull(FontMetricsExtractor.extract(byteArrayOf(0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)))
    }

    @Test
    fun `truncated files never throw and report what is missing`() {
        val bytes = bundledFont("JetBrainsMono-Regular.ttf").readBytes()
        var partial = 0
        for (length in (0 until bytes.size step 4_099) + listOf(13, 100, 500, bytes.size - 8)) {
            val metrics = FontMetricsExtractor.extract(bytes.copyOf(length))
            if (metrics != null) {
                partial++
                assertTrue(metrics.problems.isNotEmpty(), "Truncated to $length bytes but no problem reported")
            }
        }
        assertTrue(partial > 0, "Expected some truncated copies to yield partial metrics")
    }

    @Test
    fun `corrupted bytes never throw`() {
        val sources = listOf("Inter-Regular.ttf", "Roboto-VariableFont_wdth_wght.ttf").map { bundledFont(it).readBytes() }
        val random = Random(36)
        for (source in sources) {
            repeat(150) {
                val corrupted = source.copyOf()
                repeat(1 + random.nextInt(64)) {
                    corrupted[random.nextInt(corrupted.size)] = random.nextInt(256).toByte()
                }
                FontMetricsExtractor.extract(corrupted)
            }
        }
    }

    @Test
    fun `corrupted table directory and glyph data degrade to partial metrics`() {
        val original = bundledFont("Inter-Regular.ttf").readBytes()
        // Garbage glyph outlines: table fields survive, outline measurements disappear.
        val glyf = tableBytes(original, "glyf")
        val noisyGlyf = ByteArray(glyf.size) { 0xFF.toByte() }
        val broken = assertNotNull(FontMetricsExtractor.extract(SyntheticTtfBuilder.repackSfnt(original, mapOf("glyf" to noisyGlyf))))
        assertEquals("Inter", broken.familyName)
        assertNotNull(broken.xHeightRatio)
        assertNull(broken.contrastRatio)
        assertNull(broken.serifScore)

        // A table record that points past the end of the file is skipped.
        val directory = original.copyOf()
        ByteBuffer.wrap(directory).order(ByteOrder.BIG_ENDIAN).putInt(12 + 8, Int.MAX_VALUE)
        val skipped = assertNotNull(FontMetricsExtractor.extract(directory))
        assertTrue(skipped.problems.any { "outside the file" in it }, skipped.problems.toString())
    }

    private fun tableBytes(font: ByteArray, tag: String): ByteArray {
        val buffer = ByteBuffer.wrap(font).order(ByteOrder.BIG_ENDIAN)
        for (i in 0 until (buffer.getShort(4).toInt() and 0xFFFF)) {
            val record = 12 + i * 16
            if (String(font, record, 4, Charsets.ISO_8859_1) == tag) {
                val offset = buffer.getInt(record + 8)
                return font.copyOfRange(offset, offset + buffer.getInt(record + 12))
            }
        }
        error("No '$tag' table")
    }
}

/**
 * Builds small TrueType fonts whose `H`, `n`, `o`, and `x` glyphs are made of rectangles, so tests
 * can control serifs, stroke contrast, and heights exactly.
 */
internal object OutlineFontFixture {
    private data class Rect(val x0: Int, val y0: Int, val x1: Int, val y1: Int, val hole: Boolean = false)

    fun build(
        family: String,
        serifs: Boolean = false,
        highContrast: Boolean = false,
        os2Version: Int = 4,
        xHeight: Int = 500,
        fixedPitch: Boolean = false,
    ): ByteArray {
        val h = buildList {
            add(Rect(50, 0, 150, 700))
            add(Rect(450, 0, 550, 700))
            add(Rect(100, 330, 500, 400)) // Overlaps both stems, like many variable fonts.
            if (serifs) {
                add(Rect(0, 0, 200, 40)); add(Rect(400, 0, 600, 40))
                add(Rect(0, 660, 200, 700)); add(Rect(400, 660, 600, 700))
            }
        }
        val n = buildList {
            add(Rect(50, 0, 130, 500))
            add(Rect(370, 0, 450, 500))
            add(Rect(50, 420, 450, 500))
            if (serifs) {
                add(Rect(0, 0, 180, 30)); add(Rect(320, 0, 500, 30))
            }
        }
        val o = if (highContrast) {
            listOf(Rect(50, 0, 550, 500), Rect(200, 30, 400, 470, hole = true))
        } else {
            listOf(Rect(50, 0, 550, 500), Rect(130, 80, 470, 420, hole = true))
        }
        val glyphs = listOf('H' to h, 'n' to n, 'o' to o, 'x' to listOf(Rect(50, 0, 450, 500)))
        val numGlyphs = glyphs.size + 1

        val glyf = ByteArrayOutputStream()
        val loca = ByteBuffer.allocate((numGlyphs + 1) * 4).order(ByteOrder.BIG_ENDIAN)
        loca.putInt(0) // Glyph 0 (.notdef) is empty.
        for ((_, rects) in glyphs) {
            loca.putInt(glyf.size())
            glyf.write(glyph(rects))
        }
        loca.putInt(glyf.size())

        val head = ByteBuffer.allocate(54).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0x00010000); putInt(0x00010000); putInt(0); putInt(0x5F0F3CF5)
            putShort(0x000B); putShort(1000); putLong(0); putLong(0)
            putShort(0); putShort(0); putShort(600); putShort(700)
            putShort(0); putShort(8); putShort(2); putShort(1); putShort(0)
        }.array()
        val hhea = ByteBuffer.allocate(36).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0x00010000); putShort(800); putShort(-200); putShort(0); putShort(600)
            repeat(11) { putShort(0) }
            putShort(numGlyphs.toShort())
        }.array()
        val maxp = ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0x00005000); putShort(numGlyphs.toShort())
        }.array()
        val hmtx = ByteBuffer.allocate(numGlyphs * 4).order(ByteOrder.BIG_ENDIAN).apply {
            repeat(numGlyphs) { putShort(600); putShort(0) }
        }.array()
        val post = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0x00030000); putInt(0); putShort(-100); putShort(50); putInt(if (fixedPitch) 1 else 0)
        }.array()
        val os2 = ByteBuffer.allocate(if (os2Version >= 2) 96 else 78).order(ByteOrder.BIG_ENDIAN).apply {
            putShort(os2Version.toShort()); putShort(600); putShort(400)
            position(62); putShort(0x40)
            if (os2Version >= 2) {
                position(86); putShort(xHeight.toShort()); putShort(700)
            }
        }.array()
        val cmapMapping = glyphs.mapIndexed { index, (char, _) -> char.code to index + 1 }.toMap()
        val cmap = SyntheticTtfBuilder.buildCustomCmapTable(listOf(Triple(3, 1, SyntheticTtfBuilder.buildCmapFormat4FromMap(cmapMapping))))

        return SyntheticTtfBuilder.assembleSfnt(
            0x00010000,
            mapOf(
                "head" to head, "hhea" to hhea, "maxp" to maxp, "hmtx" to hmtx, "loca" to loca.array(),
                "glyf" to glyf.toByteArray(), "post" to post, "OS/2" to os2, "cmap" to cmap, "name" to name(family),
            ),
        )
    }

    /** A simple glyph with one four-point contour per rectangle; holes wind the other way. */
    private fun glyph(rects: List<Rect>): ByteArray {
        val points = rects.flatMap { r ->
            val outer = listOf(r.x0 to r.y0, r.x0 to r.y1, r.x1 to r.y1, r.x1 to r.y0)
            if (r.hole) outer.reversed() else outer
        }
        val size = 10 + rects.size * 2 + 2 + points.size + points.size * 4
        val buffer = ByteBuffer.allocate((size + 3) / 4 * 4).order(ByteOrder.BIG_ENDIAN)
        buffer.putShort(rects.size.toShort())
        buffer.putShort(rects.minOf { it.x0 }.toShort()); buffer.putShort(rects.minOf { it.y0 }.toShort())
        buffer.putShort(rects.maxOf { it.x1 }.toShort()); buffer.putShort(rects.maxOf { it.y1 }.toShort())
        rects.indices.forEach { buffer.putShort((it * 4 + 3).toShort()) }
        buffer.putShort(0) // No instructions.
        repeat(points.size) { buffer.put(1) } // On-curve, 16-bit deltas.
        var previous = 0
        for ((x, _) in points) { buffer.putShort((x - previous).toShort()); previous = x }
        previous = 0
        for ((_, y) in points) { buffer.putShort((y - previous).toShort()); previous = y }
        return buffer.array()
    }

    private fun name(family: String): ByteArray {
        val strings = listOf(1 to family, 2 to "Regular").map { (id, value) -> id to value.toByteArray(Charsets.UTF_16BE) }
        val buffer = ByteBuffer.allocate(6 + strings.size * 12 + strings.sumOf { it.second.size }).order(ByteOrder.BIG_ENDIAN)
        buffer.putShort(0); buffer.putShort(strings.size.toShort()); buffer.putShort((6 + strings.size * 12).toShort())
        var offset = 0
        for ((id, bytes) in strings) {
            buffer.putShort(3); buffer.putShort(1); buffer.putShort(0x0409); buffer.putShort(id.toShort())
            buffer.putShort(bytes.size.toShort()); buffer.putShort(offset.toShort())
            offset += bytes.size
        }
        strings.forEach { buffer.put(it.second) }
        return buffer.array()
    }
}

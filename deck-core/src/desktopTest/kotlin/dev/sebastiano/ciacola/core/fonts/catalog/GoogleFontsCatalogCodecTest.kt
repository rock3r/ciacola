package dev.sebastiano.ciacola.core.fonts.catalog

import dev.sebastiano.ciacola.core.fonts.FontSubStyle
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GoogleFontsCatalogCodecTest {
    private val source = GoogleFontsCatalogSource("https://github.com/google/fonts", "abc", "https://fonts.google.com/metadata/fonts", "2026-12-15")

    private fun family(name: String, dir: String, rank: Int? = null) = GoogleFontFamily(
        family = name,
        repoDir = dir,
        license = GoogleFontLicense.Ofl,
        categories = listOf(GoogleFontCategory.Serif, GoogleFontCategory.Display),
        subStyle = FontSubStyle.Serif,
        popularityRank = rank,
        weights = listOf(400, 700),
        hasUpright = true,
        hasItalicStyle = false,
        axes = listOf(VariationAxisRange("opsz", 9f, 14f, 144f), VariationAxisRange("slnt", -12.5f, 0f, 0f)),
        xHeightRatio = 0.7f,
        capWidthRatio = null,
        contrastRatio = 0.3333f,
        serifScore = 1f,
        isMono = false,
        hasLatinCoverage = null,
        subsets = listOf("latin-ext", "latin"),
    )

    @Test
    fun `round trip keeps every field`() {
        val original = family("Zeta Serif", "ofl/zetaserif", rank = 42)
        val text = GoogleFontsCatalogCodec.encode(source, listOf(original))
        val result = GoogleFontsCatalogCodec.decode(text)
        assertTrue(result.problems.isEmpty(), result.problems.toString())
        assertEquals(source, result.source)
        val decoded = result.families.single()
        assertEquals(original.copy(contrastRatio = 0.333f, subsets = listOf("latin", "latin-ext")), decoded)
        assertTrue("\topsz:9:14:144,slnt:-12.5:0:0\t" in text, text)
    }

    @Test
    fun `encoding is stable and sorted`() {
        val families = listOf(family("beta", "ofl/beta"), family("Alpha", "ofl/alpha"), family("Beta", "ofl/beta2"))
        val reference = GoogleFontsCatalogCodec.encode(source, families)
        repeat(5) { assertEquals(reference, GoogleFontsCatalogCodec.encode(source, families.shuffled(Random(it)))) }
        val names = reference.lines().filter { it.isNotEmpty() && !it.startsWith("@") }.map { it.substringBefore('\t') }
        assertEquals(listOf("Alpha", "Beta", "beta"), names)
    }

    @Test
    fun `decimals format the same on every platform`() {
        assertEquals("100", GoogleFontsCatalogCodec.decimal(100f, 3))
        assertEquals("0.712", GoogleFontsCatalogCodec.decimal(0.71249f, 3))
        assertEquals("0.713", GoogleFontsCatalogCodec.decimal(0.7126f, 3))
        assertEquals("-12.5", GoogleFontsCatalogCodec.decimal(-12.5f, 3))
        assertEquals("0", GoogleFontsCatalogCodec.decimal(-0.0001f, 3))
        assertEquals("0.05", GoogleFontsCatalogCodec.decimal(0.05f, 3))
    }

    @Test
    fun `malformed lines are skipped and reported`() {
        val good = GoogleFontsCatalogCodec.encode(source, listOf(family("Good", "ofl/good")))
        val text = good +
            "Only A Name\n" +
            "\tofl/noname\tOFL-1.1\n" +
            "Bad License\tofl/bad\tGPL\n" +
            "Bad Axes\tofl/badaxes\tOFL-1.1\tserif\tNotAStyle\tx\t400,abc,5000\tn\twght:1:2,opsz:9:a:10,wdth:200:100:50\t0.7\tNaN\t-1\t\t2\t1\t\n" +
            "\r\n\n#comment\n"
        val result = GoogleFontsCatalogCodec.decode(text)
        assertEquals(listOf("Bad Axes", "Good"), result.families.map { it.family }.sorted())
        assertEquals(3, result.problems.size, result.problems.toString())
        val bad = result.families.first { it.family == "Bad Axes" }
        assertNull(bad.subStyle)
        assertNull(bad.popularityRank)
        assertEquals(listOf(400), bad.weights)
        assertTrue(bad.axes.isEmpty())
        assertNull(bad.capWidthRatio)
        assertNull(bad.contrastRatio)
        assertNull(bad.isMono)
        assertEquals(true, bad.hasLatinCoverage)
    }

    @Test
    fun `columns are found by name and unknown ones are ignored`() {
        val text = """
            @format	1
            @source	repo	rev
            @columns	extra	dir	family	license	axes
            ?	ofl/x	X Sans	OFL-1.1	wght:100:400:900
        """.trimIndent()
        val result = GoogleFontsCatalogCodec.decode(text)
        assertTrue(result.problems.isEmpty(), result.problems.toString())
        val x = result.families.single()
        assertEquals("X Sans", x.family)
        assertEquals("x", x.slug)
        assertEquals(VariationAxisRange("wght", 100f, 400f, 900f), x.axis("wght"))
        assertNull(result.source?.popularitySource)
    }

    @Test
    fun `missing headers and garbage never throw`() {
        assertTrue(GoogleFontsCatalogCodec.decode("").problems.isNotEmpty())
        val noColumns = GoogleFontsCatalogCodec.decode("@source\ta\tb\nBitter\tofl/bitter\tOFL-1.1\n")
        assertTrue(noColumns.families.isEmpty())
        assertEquals(1, noColumns.problems.size)
        assertNotNull(GoogleFontsCatalogCodec.decode("@format\t99\n@source\ta\tb\n").problems.firstOrNull { "format" in it })
        val random = Random(7)
        repeat(200) {
            val bytes = ByteArray(random.nextInt(0, 400)) { (random.nextInt(9, 127)).toByte() }
            GoogleFontsCatalogCodec.decode("@columns\t" + GoogleFontsCatalogCodec.COLUMNS.joinToString("\t") + "\n" + bytes.decodeToString())
        }
    }
}

package dev.sebastiano.ciacola.core.fonts.catalog

import dev.sebastiano.ciacola.core.fonts.FontSubStyle
import dev.sebastiano.ciacola.core.fonts.pairing.FontPairingEngine
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Checks the real bundled catalog and the search API on it. */
class GoogleFontsCatalogResourceTest {
    private val catalog = GoogleFontsCatalogResource.catalog

    private fun resourceText(): String =
        assertNotNull(javaClass.classLoader.getResource(GoogleFontsCatalogResource.RESOURCE_PATH)).readText()

    @Test
    fun `the bundled catalog loads cleanly and is cached`() {
        assertTrue(catalog.problems.isEmpty(), catalog.problems.take(5).toString())
        assertTrue(catalog.size > 1_800, "Only ${catalog.size} families")
        val source = assertNotNull(catalog.source)
        assertTrue(Regex("[0-9a-f]{40}").matches(source.revision), "Unpinned revision ${source.revision}")
        assertSame(catalog, GoogleFontsCatalogResource.catalog)
    }

    @Test
    fun `the bundled file is in canonical form`() {
        val text = resourceText()
        val body = text.lines().filterNot { it.startsWith("#") }.joinToString("\n")
        val encoded = GoogleFontsCatalogCodec.encode(assertNotNull(catalog.source), catalog.families)
        assertEquals(encoded.trimEnd(), body.trimEnd(), "Regenerate the catalog: it is not sorted or not canonical")
    }

    @Test
    fun `the bundled file stays small and loads quickly`() {
        val bytes = resourceText().toByteArray()
        val gzipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.size()
        println("Catalog: ${bytes.size} bytes, $gzipped bytes gzipped, ${catalog.size} families")
        assertTrue(gzipped < 150_000, "The catalog is $gzipped bytes gzipped")

        // Warm up the parser, then time cold loads from the class path (read and parse).
        repeat(3) { GoogleFontsCatalogResource.load() }
        val times = (1..5).map {
            val start = System.nanoTime()
            GoogleFontsCatalogResource.load()
            (System.nanoTime() - start) / 1_000_000.0
        }
        println("Catalog load times (ms): $times")
        // Generous bound, so that a busy machine does not fail the build. Typical times are far lower.
        assertTrue(times.min() < 250.0, "Loading the catalog took ${times.min()} ms")
    }

    @Test
    fun `known families have the right metadata and axes`() {
        val bitter = assertNotNull(catalog.family("Bitter"))
        assertEquals("ofl/bitter", bitter.repoDir)
        assertEquals("bitter", bitter.slug)
        assertEquals(GoogleFontLicense.Ofl, bitter.license)
        assertEquals(GoogleFontCategory.Serif, bitter.primaryCategory)
        val wght = assertNotNull(bitter.axis("wght"))
        assertEquals(100f, wght.minValue)
        assertEquals(900f, wght.maxValue)
        assertTrue(wght.defaultValue in 100f..900f)
        assertTrue(bitter.hasItalic)
        assertNotNull(bitter.popularityRank)
        assertNotNull(bitter.xHeightRatio)
        assertSame(bitter, catalog.familyBySlug("bitter"))

        val flex = assertNotNull(catalog.family("Roboto Flex"))
        assertTrue(flex.axisTags.containsAll(listOf("opsz", "wght", "wdth", "slnt", "GRAD")), flex.axisTags.toString())
        assertTrue(flex.axes.size >= 10, flex.axisTags.toString())
        val opsz = assertNotNull(flex.axis("opsz"))
        assertEquals(8f, opsz.minValue)
        assertEquals(144f, opsz.maxValue)
        assertEquals(14f, opsz.defaultValue)

        val mono = assertNotNull(catalog.family("JetBrains Mono"))
        assertEquals(true, mono.isMono)
        assertEquals(FontSubStyle.Mono, mono.subStyle)
        assertEquals(GoogleFontCategory.Monospace, mono.primaryCategory)

        val roboto = assertNotNull(catalog.family("roboto"))
        assertEquals("ofl/roboto", roboto.repoDir)
        assertTrue(roboto.popularityRank!! <= 10)
        assertEquals(GoogleFontLicense.Apache, assertNotNull(catalog.familyBySlug("aclonica")).license)
        assertEquals(GoogleFontLicense.Ufl, assertNotNull(catalog.family("Ubuntu")).license)
    }

    @Test
    fun `text families have geometric metrics`() {
        // Every Latin family has x-height and cap width. Contrast and serif score come from the
        // outlines of `o`, `H` and `n`, which the extractor cannot always measure in stencil,
        // inline, pixel, and script faces, so the stricter check covers the text categories only.
        val latin = catalog.families.filter { it.hasLatinCoverage == true }
        assertTrue(latin.size > 1_900)
        val proportions = latin.count { it.xHeightRatio != null && it.capWidthRatio != null }
        assertTrue(proportions >= latin.size - 5, "$proportions of ${latin.size} Latin families have proportions")
        val text = latin.filter { f ->
            f.categories.none { it == GoogleFontCategory.Display || it == GoogleFontCategory.Handwriting }
        }
        val complete = text.count { it.xHeightRatio != null && it.capWidthRatio != null && it.contrastRatio != null && it.serifScore != null }
        assertTrue(complete >= text.size * 0.98, "$complete of ${text.size} Latin text families have every metric")
    }

    @Test
    fun `search matches names and ranks exact and prefix matches first`() {
        val results = catalog.search(GoogleFontsQuery(text = "Roboto"))
        assertEquals("Roboto", results.first().family)
        assertTrue(results.take(5).all { it.key.startsWith("roboto") })
        assertTrue(results.any { it.family == "Roboto Mono" })
        assertTrue(catalog.search(GoogleFontsQuery(text = "noto serif jp")).any { it.family == "Noto Serif JP" })
        assertTrue(catalog.search(GoogleFontsQuery(text = "zzzz-no-such-font")).isEmpty())
        assertEquals(3, catalog.search(GoogleFontsQuery(limit = 3)).size)
    }

    @Test
    fun `search filters by category, license, subset and popularity`() {
        val serif = catalog.search(GoogleFontsQuery(categories = setOf(GoogleFontCategory.Serif)))
        assertTrue(serif.size > 200 && serif.all { GoogleFontCategory.Serif in it.categories })
        val ranks = serif.mapNotNull { it.popularityRank }
        assertEquals(ranks.sorted(), ranks, "Results without text are ordered by popularity")

        val apache = catalog.search(GoogleFontsQuery(licenses = setOf(GoogleFontLicense.Apache)))
        assertTrue(apache.isNotEmpty() && apache.all { it.repoDir.startsWith("apache/") })
        val greek = catalog.search(GoogleFontsQuery(subset = "greek", listedOnly = true))
        assertTrue(greek.isNotEmpty() && greek.all { "greek" in it.subsets && it.popularityRank != null })
        val slabs = catalog.search(GoogleFontsQuery(subStyles = setOf(FontSubStyle.Slab)))
        assertTrue(slabs.isNotEmpty() && slabs.all { it.subStyle == FontSubStyle.Slab })
    }

    @Test
    fun `search filters by axes`() {
        val variable = catalog.search(GoogleFontsQuery(variableOnly = true))
        assertTrue(variable.size > 300 && variable.all { it.isVariable })
        val widthAndWeight = catalog.search(GoogleFontsQuery(axisTags = setOf("wght", "wdth")))
        assertTrue(widthAndWeight.isNotEmpty())
        assertTrue(widthAndWeight.all { it.axis("wght") != null && it.axis("wdth") != null })
        assertTrue(widthAndWeight.any { it.family == "Roboto Flex" })
        val expressive = catalog.search(GoogleFontsQuery(minAxisCount = 4))
        assertTrue(expressive.isNotEmpty() && expressive.all { it.axes.size >= 4 })
        assertTrue(expressive.size < variable.size)
    }

    @Test
    fun `search filters by role suitability`() {
        val gates = FontPairingEngine(emptyList())
        val code = catalog.search(GoogleFontsQuery(role = FontRole.Code))
        assertTrue(code.size >= 10, "Only ${code.size} code faces")
        assertTrue(code.all { it.isMono == true })
        assertTrue(code.any { it.family == "JetBrains Mono" })
        val body = catalog.search(GoogleFontsQuery(role = FontRole.Body))
        assertTrue(body.size > 100)
        assertTrue(body.all { gates.legibilityFailures(FontRole.Body, it.toPairingCandidate()).isEmpty() })
        assertTrue(body.none { GoogleFontCategory.Handwriting in it.categories })
    }
}

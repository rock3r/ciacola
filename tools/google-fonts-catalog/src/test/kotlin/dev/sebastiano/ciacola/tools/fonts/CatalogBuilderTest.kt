package dev.sebastiano.ciacola.tools.fonts

import dev.sebastiano.ciacola.core.fonts.FontMetrics
import dev.sebastiano.ciacola.core.fonts.FontSubStyle
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalog
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogSource
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatalogBuilderTest {
    private val source = GoogleFontsCatalogSource(
        repository = "https://github.com/google/fonts",
        revision = "0123456789abcdef0123456789abcdef01234567",
        popularitySource = "https://fonts.google.com/metadata/fonts",
        popularityDate = "2026-12-15",
    )

    private fun fixture(name: String): String = javaClass.getResource("/metadata/$name")!!.readText()

    private fun inputs(): List<FamilyInput> {
        val bitter = FamilyMetadata.parse("ofl/bitter", fixture("bitter.pb"))
        val mono = FamilyMetadata.parse("ofl/jetbrainsmono", fixture("jetbrainsmono.pb"))
        val broken = FamilyMetadata.parse(
            "apache/brokenface",
            """name: "Broken Face" license: "APACHE2" category: "DISPLAY" fonts { style: "normal" weight: 400 filename: "B.ttf" }""",
        )
        return listOf(
            FamilyInput(
                bitter,
                FontMetrics(
                    familyName = "Bitter",
                    xHeightRatio = 0.71249f,
                    capWidthRatio = 0.8f,
                    contrastRatio = 0.25f,
                    serifScore = 0.9f,
                    isMono = false,
                    subStyle = FontSubStyle.Slab,
                    variationAxes = listOf(VariationAxisRange("wght", 100f, 100f, 900f, flags = 0, nameId = 256, name = "Weight")),
                    hasLatinCoverage = true,
                ),
            ),
            FamilyInput(
                mono,
                FontMetrics(
                    familyName = "JetBrains Mono",
                    xHeightRatio = 0.75f,
                    isMono = true,
                    subStyle = FontSubStyle.Mono,
                    variationAxes = listOf(VariationAxisRange("wght", 100f, 400f, 800f)),
                    hasLatinCoverage = true,
                ),
            ),
            // The face could not be read: no metrics.
            FamilyInput(broken, null),
        )
    }

    private val ranks = mapOf("bitter" to 120, "jetbrains mono" to 75)

    @Test
    fun `the output does not depend on input order`() {
        val reference = CatalogBuilder.build(source, inputs(), ranks)
        repeat(10) { round ->
            val shuffled = inputs().shuffled(Random(round))
            assertEquals(reference, CatalogBuilder.build(source, shuffled, ranks.entries.shuffled(Random(round)).associate { it.toPair() }))
        }
    }

    @Test
    fun `the output survives a round trip through the reader`() {
        val text = CatalogBuilder.build(source, inputs(), ranks)
        val catalog = GoogleFontsCatalog.parse(text)
        assertTrue(catalog.problems.isEmpty(), catalog.problems.toString())
        assertEquals(source, catalog.source)
        assertEquals(text, CatalogBuilder.build(source, inputs(), CatalogBuilder.ranksFromCatalog(text)))

        val bitter = assertNotNull(catalog.family("bitter"))
        assertEquals("ofl/bitter", bitter.repoDir)
        assertEquals(120, bitter.popularityRank)
        assertEquals(0.712f, bitter.xHeightRatio)
        assertEquals(listOf(VariationAxisRange("wght", 100f, 100f, 900f)), bitter.axes)
        assertTrue(bitter.hasUpright && bitter.hasItalicStyle)

        val broken = assertNotNull(catalog.family("Broken Face"))
        assertNull(broken.xHeightRatio)
        assertNull(broken.subStyle)
        assertNull(broken.popularityRank)
        assertTrue(broken.axes.isEmpty())
    }

    @Test
    fun `metadata axes stand in when the face cannot be read`() {
        val meta = FamilyMetadata.parse("ofl/bitter", fixture("bitter.pb"))
        val family = CatalogBuilder.family(FamilyInput(meta, null), emptyMap())
        assertEquals(listOf(VariationAxisRange("wght", 100f, 400f, 900f)), family.axes)
    }

    @Test
    fun `reads popularity ranks behind the JSON guard`() {
        val json = """)]}'
            {"familyMetadataList":[{"family":"Roboto","popularity":1},{"family":"Bitter","popularity":120},{"family":"NoRank"}]}"""
        assertEquals(mapOf("roboto" to 1, "bitter" to 120), CatalogBuilder.parsePopularity(json))
    }
}

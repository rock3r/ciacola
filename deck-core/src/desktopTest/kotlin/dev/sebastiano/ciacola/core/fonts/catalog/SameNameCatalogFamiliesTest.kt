package dev.sebastiano.ciacola.core.fonts.catalog

import dev.sebastiano.ciacola.core.fonts.google.catalogFamily
import dev.sebastiano.ciacola.core.fonts.pairing.FontAnchor
import dev.sebastiano.ciacola.core.fonts.pairing.FontPairing
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.core.fonts.sheets.PairFontsApplyPlan
import dev.sebastiano.ciacola.core.fonts.sheets.PairFontsSuggester
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** `Noto Sans NKo` and the unlisted `Noto Sans N Ko` have the same name for the font resolver. */
class SameNameCatalogFamiliesTest {
    private val unlisted = catalogFamily("Noto Sans N Ko", "ofl/notosansnko_todelist").copy(popularityRank = null)
    private val listed = catalogFamily("Noto Sans NKo", "ofl/notosansnko").copy(popularityRank = 1603)
    private val catalog = GoogleFontsCatalog(source = null, families = listOf(unlisted, listed, catalogFamily("Lobster Two", "ofl/lobstertwo")))

    @Test
    fun `another spelling means the family that Google Fonts lists`() {
        assertEquals(listed, catalog.familyLike("NotoSansNKo"))
        assertEquals("Noto Sans NKo", GoogleFontsCatalogResource.catalog.familyLike("NotoSansNKo")?.family)
    }

    @Test
    fun `Pair Fonts measures and downloads the listed family`() {
        assertEquals(FontAnchor.GoogleFont("Noto Sans NKo"), PairFontsSuggester(FontPairing(catalog)).anchorFor("NotoSansNKo"))
        val plan = PairFontsApplyPlan.of(mapOf(FontRole.Body to "NotoSansNKo"), listOf("NotoSansNKo"), catalog, setOf("NotoSansNKo"))
        assertEquals(listOf(listed), plan.download)
    }

    @Test
    fun `an exact name, a single match and an unknown name work as before`() {
        assertEquals(unlisted, catalog.familyLike("Noto Sans N Ko"))
        assertEquals(listed, catalog.familyLike("noto sans nko"))
        assertEquals("Lobster Two", catalog.familyLike("LobsterTwo")?.family)
        assertNull(catalog.familyLike("Lobster"))
    }
}

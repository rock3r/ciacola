package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogResource
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The license and the in-use warning that the Deck fonts details popover shows (#34). */
class DeckFontDetailsTest {

    private val dir: Path = Files.createTempDirectory("ciacola-font-license-")

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    private fun family(slug: String, licenseFile: String?, licenseText: String): List<Path> {
        val folder = Files.createDirectories(dir.resolve("talk.assets/fonts/$slug"))
        if (licenseFile != null) Files.writeString(folder.resolve(licenseFile), licenseText)
        return listOf(folder.resolve("Face.ttf"))
    }

    @Test
    fun licenseFileNextToTheFacesDecides() {
        val ofl = family("bitter", "OFL.txt", "Copyright 2020 The Authors\n\nThis Font Software is licensed under the SIL Open Font License, Version 1.1.")
        val apache = family("roboto-0a1b2c3d", "LICENSE.txt", "\n                                 Apache License\n                           Version 2.0, January 2004")
        val oflAsLicense = family("ofl-license", "LICENSE.txt", "This Font Software is licensed under the SIL Open Font License, Version 1.1.")
        val ufl = family("ubuntu", "UFL.txt", "-------------------------------\nUBUNTU FONT LICENCE Version 1.0")
        val noCatalog = { null }

        assertEquals(DeckFontLicense.Ofl, DeckFontLicense.find("Bitter", ofl, noCatalog))
        assertEquals(DeckFontLicense.Apache, DeckFontLicense.find("Roboto", apache, noCatalog), "LICENSE.txt is read, not guessed")
        assertEquals(DeckFontLicense.Ofl, DeckFontLicense.find("Other", oflAsLicense, noCatalog))
        assertEquals(DeckFontLicense.Ufl, DeckFontLicense.find("Ubuntu", ufl, noCatalog))
    }

    @Test
    fun theOfflineCatalogDecidesWithoutALicenseFile() {
        val none = family("no-license", licenseFile = null, licenseText = "")
        assertEquals(DeckFontLicense.Ofl, DeckFontLicense.find("Inter", none) { GoogleFontsCatalogResource.catalog })
        assertEquals(DeckFontLicense.Apache, DeckFontLicense.find("Aclonica", emptyList()) { GoogleFontsCatalogResource.catalog })
        assertEquals(DeckFontLicense.Ufl, DeckFontLicense.find("Ubuntu", emptyList()) { GoogleFontsCatalogResource.catalog })
        assertNull(DeckFontLicense.find("Not A Google Family", none) { GoogleFontsCatalogResource.catalog })
    }

    @Test
    fun inUseWarningSaysWhereTheFamilyIsUsed() {
        val text = { id: String, font: String -> NodeSpec(id = id, text = TextPayload(value = RichTextValue.Plain("Hi"), font = font)) }
        val document = DeckDocument(
            id = "talk",
            title = "Talk",
            defaultTheme = "dark",
            themes = mapOf(
                "dark" to DeckThemeSpec(
                    preset = "stageDark",
                    typography = mapOf("title" to TextStyleOverride(font = "Fredoka"), "heading" to TextStyleOverride(font = "Fredoka")),
                ),
            ),
            fonts = BundledFontCatalog.Inter + BundledFontCatalog.Fredoka +
                DeckFontDeclaration(family = "Helvetica Neue", system = true, fallback = "Inter"),
            slides = listOf(SlideSpec(id = "s1", nodes = listOf(text("a", "Fredoka"), text("b", "Fredoka"), text("c", "Inter")))),
        )

        assertEquals(
            "Used by the Title and Heading roles and 2 text elements. Pick another font there to remove this one.",
            deckFontUseSummary(document, "Fredoka", inUse = true),
        )
        assertEquals(
            "Used by 1 text element and the fallback of Helvetica Neue. Pick another font there to remove this one.",
            deckFontUseSummary(document, "Inter", inUse = true),
        )
        assertNull(deckFontUseSummary(document, "Fredoka", inUse = false))
    }
}

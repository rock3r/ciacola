package dev.sebastiano.ciacola.tools.fonts

import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontCategory
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontLicense
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MetadataPbTest {
    private fun fixture(name: String): String =
        assertNotNull(javaClass.getResource("/metadata/$name"), "Missing fixture $name").readText()

    @Test
    fun `reads a variable serif family`() {
        val meta = FamilyMetadata.parse("ofl/bitter", fixture("bitter.pb"))
        assertEquals("Bitter", meta.name)
        assertEquals(GoogleFontLicense.Ofl, meta.license)
        assertEquals(listOf(GoogleFontCategory.Serif), meta.categories)
        assertEquals(listOf("Bitter[wght].ttf", "Bitter-Italic[wght].ttf"), meta.fonts.map { it.filename })
        assertEquals(listOf(Triple("wght", 100f, 900f)), meta.axes)
        assertFalse("menu" in meta.subsets, "The internal menu subset is dropped")
        assertTrue("latin" in meta.subsets && "cyrillic" in meta.subsets)
        assertEquals("Bitter[wght].ttf", meta.representative?.filename)
    }

    @Test
    fun `reads a monospaced family and ignores nested source messages`() {
        val meta = FamilyMetadata.parse("ofl/jetbrainsmono", fixture("jetbrainsmono.pb"))
        assertEquals("JetBrains Mono", meta.name)
        assertEquals(listOf(GoogleFontCategory.Monospace), meta.categories)
        assertEquals("JetBrainsMono[wght].ttf", meta.representative?.filename)
        assertTrue(meta.fonts.any { it.isItalic })
    }

    @Test
    fun `picks the upright face closest to weight 400`() {
        val text = """
            name: "Static Family"
            license: "APACHE2"
            category: "SANS_SERIF"
            category: "DISPLAY"
            fonts { name: "Static Family" style: "italic" weight: 400 filename: "Static-Italic.ttf" }
            fonts { name: "Static Family" style: "normal" weight: 700 filename: "Static-Bold.ttf" }
            fonts { name: "Static Family" style: "normal" weight: 300 filename: "Static-Light.ttf" }
            fonts { name: "Static Family" style: "normal" weight: 500 filename: "Static-Medium.ttf" }
        """.trimIndent()
        val meta = FamilyMetadata.parse("apache/staticfamily", text)
        assertEquals(GoogleFontLicense.Apache, meta.license)
        assertEquals(listOf(GoogleFontCategory.SansSerif, GoogleFontCategory.Display), meta.categories)
        // 300 and 500 are equally close to 400; the file name breaks the tie.
        assertEquals("Static-Light.ttf", meta.representative?.filename)
    }

    @Test
    fun `text format details are handled`() {
        val text = """
            # A comment line
            name: "Caf\303\251 " "Sans" # trailing comment
            license: 'UFL'
            date_added: "2020-01-01";
            fonts: < style: "normal", weight: 400, filename: "Cafe\x2dSans.ttf" >
            source: { repository_url: "https://example.com/a\"b" files { source_file: "x" } }
            is_noto: true
            stroke: SANS_SERIF
            axes { tag: "opsz" min_value: -1.5e1 max_value: 7.25 }
        """.trimIndent()
        val meta = FamilyMetadata.parse("ufl/cafesans", text)
        assertEquals("Café Sans", meta.name)
        assertEquals(GoogleFontLicense.Ufl, meta.license)
        assertEquals("Cafe-Sans.ttf", meta.fonts.single().filename)
        assertEquals(listOf(Triple("opsz", -15f, 7.25f)), meta.axes)
        val message = PbTextParser.parse(text)
        assertEquals("https://example.com/a\"b", message.messages("source").single().string("repository_url"))
        assertEquals("true", message.string("is_noto"))
        assertEquals("SANS_SERIF", message.string("stroke"))
    }

    @Test
    fun `falls back to the repository folder for the license`() {
        val meta = FamilyMetadata.parse("ofl/nolicense", "name: \"No License\"")
        assertEquals(GoogleFontLicense.Ofl, meta.license)
        assertEquals(null, meta.representative)
    }

    @Test
    fun `malformed text fails with a position`() {
        for (bad in listOf("name \"x\"", "name: \"unterminated", "fonts { name: \"x\"", "name: \"x\\q\"", "name: ")) {
            val error = assertFailsWith<IllegalArgumentException>(bad) { PbTextParser.parse(bad) }
            assertTrue(error.message!!.contains("line"), "No position in '${error.message}'")
        }
        assertFailsWith<IllegalArgumentException> { FamilyMetadata.parse("ofl/x", "license: \"OFL\"") }
    }
}

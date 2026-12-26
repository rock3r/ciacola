package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import dev.sebastiano.ciacola.document.FontChange.WeightAndAxes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The rules for the weight and the axes when a font changes, and where the axes of a font come from. */
class FontChangeTest {

    private val axes = mapOf("wght" to 650.0, "wdth" to 80.0)

    @Test
    fun `axes that the new font lacks go away, and a wght becomes the weight`() {
        assertEquals(WeightAndAxes(650, emptyMap()), FontChange.carry(null, axes, from = setOf("wght", "wdth"), to = emptySet()))
        assertEquals(WeightAndAxes(650, mapOf("wdth" to 80.0)), FontChange.carry(300, axes, from = null, to = setOf("wdth")))
        assertEquals(WeightAndAxes(1000, emptyMap()), FontChange.carry(null, mapOf("wght" to 1200.0), from = null, to = emptySet()))
    }

    @Test
    fun `axes that the new font has too stay`() {
        assertEquals(WeightAndAxes(null, axes), FontChange.carry(null, axes, from = setOf("wght", "wdth"), to = setOf("wght", "wdth", "opsz")))
    }

    @Test
    fun `nothing changes when the axes of the new font are not known`() {
        assertEquals(WeightAndAxes(300, axes), FontChange.carry(300, axes, from = emptySet(), to = null))
    }

    @Test
    fun `a wght that the old font did not draw never replaces a weight`() {
        assertEquals(WeightAndAxes(300, emptyMap()), FontChange.carry(300, mapOf("wght" to 800.0), from = emptySet(), to = setOf("wght")))
        assertEquals(WeightAndAxes(300, emptyMap()), FontChange.carry(300, mapOf("wght" to 800.0), from = emptySet(), to = emptySet()))
        assertEquals(WeightAndAxes(null, emptyMap()), FontChange.carry(null, mapOf("wght" to 800.0), from = emptySet(), to = emptySet()))
        // Without a weight, nothing is newer than the axis.
        assertEquals(WeightAndAxes(null, mapOf("wght" to 800.0)), FontChange.carry(null, mapOf("wght" to 800.0), from = emptySet(), to = setOf("wght")))
    }

    @Test
    fun `the declarations of the built-in fonts tell their axes`() {
        val expected = mapOf(
            "Inter" to emptySet<String>(),
            "JetBrains Mono" to emptySet<String>(),
            "Roboto" to setOf("wdth", "wght"),
            "Fredoka" to setOf("wdth", "wght"),
            "Google Sans" to setOf("GRAD", "opsz", "wght"),
            "Montserrat" to setOf("wght"),
        )
        for ((family, tags) in expected) {
            for (italic in listOf(false, true)) assertEquals(tags, FontChange.axisTags(family, italic, BundledFontCatalog.AllBundled), family)
        }
    }

    @Test
    fun `a declaration that does not tell gives no axes to trust`() {
        fun tags(face: DeckFontDeclaration) = FontChange.axisTags("My Font", false, listOf(face))
        assertEquals(setOf("opsz", "wght"), tags(DeckFontDeclaration("My Font", src = "fonts/my/MyFont[opsz,wght].ttf", variable = true)))
        assertEquals(setOf("wdth"), tags(DeckFontDeclaration("My Font", src = "fonts/my/MyFont[wdth].ttf", weight = 400)))
        assertEquals(emptySet(), tags(DeckFontDeclaration("MyFont", src = "fonts/MyFont.ttf", weight = 400)))
        assertNull(tags(DeckFontDeclaration("My Font", src = "fonts/MyFont.ttf", variable = true)))
        assertNull(tags(DeckFontDeclaration("My Font", src = "fonts/MyFont.ttf")))
        assertNull(tags(DeckFontDeclaration("My Font", system = true, fallback = "Inter")))
        assertNull(FontChange.axisTags("Other", false, emptyList()))
        assertEquals(emptySet(), FontChange.axisTags(null, false, emptyList()), "the theme's default font takes no axes")
    }

    @Test
    fun `a loaded font is asked before its declaration`() {
        val loaded = FontAxisCatalog { family, _ -> if (family == "My Font") listOf(VariationAxisRange("wght", 100f, 400f, 900f)) else emptyList() }
        val faces = listOf(DeckFontDeclaration("My Font", src = "fonts/MyFont.ttf", weight = 400))
        assertEquals(setOf("wght"), FontChange.axisTags("My Font", false, faces, loaded))
        assertNull(loaded.knownAxesFor("Other", false), "an empty list does not say that the font is static")
    }

    @Test
    fun `the axis of the style becomes the text's own weight and goes with the font of the style`() {
        val role = TextRoleBase(weight = 400, axisWeight = 800.0)
        val text = TextPayload(RichTextValue.Plain("x"))
        val variable = setOf("wght")
        assertEquals(WeightAndAxes(800, emptyMap()), FontChange.carryText(text, "Static", role, from = variable, to = emptySet()))
        assertEquals(WeightAndAxes(null, emptyMap()), FontChange.carryText(text.copy(weight = 800), null, role, from = emptySet(), to = variable))
        // A weight of its own, a font that did not draw the axis, and a font with unknown axes change nothing.
        assertEquals(WeightAndAxes(300, emptyMap()), FontChange.carryText(text.copy(weight = 300), "Static", role, from = variable, to = emptySet()))
        assertEquals(WeightAndAxes(null, emptyMap()), FontChange.carryText(text, "Static", role, from = emptySet(), to = emptySet()))
        assertEquals(WeightAndAxes(null, emptyMap()), FontChange.carryText(text, "Unknown", role, from = variable, to = null))
        // With a named font, the author's own weight stays, also when it is the one of the style.
        assertEquals(WeightAndAxes(800, emptyMap()), FontChange.carryText(text.copy(weight = 800), "Variable", role, from = emptySet(), to = variable))
    }

    @Test
    fun `a default font that the deck does not declare has no axes`() {
        val none = DeckFontAxes(emptyList())
        assertEquals(emptySet(), none.tags("Inter", italic = false))
        assertEquals(emptySet(), none.tags("JetBrains Mono", italic = true))
        assertNull(none.tags("Other", italic = false))
        val own = DeckFontAxes(listOf(DeckFontDeclaration("Inter", src = "fonts/mine/Inter[opsz,wght].ttf", variable = true)))
        assertEquals(setOf("opsz", "wght"), own.tags("Inter", italic = false))
    }
}

package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.FontFamilySource
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckFontReference
import dev.sebastiano.ciacola.document.DeckFontReferences
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.TextStyleOverride
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A comma separates the families of a Font cycle, so a family with a comma in its name is written without it. */
class FontCycleCommaNameTest {

    private fun deck(vararg families: String): DeckDocument {
        val doc = TimelineFixtures.deck()
        val build = Build.Enter(beat = 1, effect = MotionPresetDeclarations.FONT_CYCLE, by = DeliveryBy.Word, durationMs = 1200)
        return doc.copy(
            fonts = families.map { DeckFontDeclaration(family = it, src = "fonts/$it.ttf") },
            slides = doc.slides.map { slide ->
                slide.copy(nodes = slide.nodes.map { if (it.id == "s1:prose") it.copy(builds = listOf(build)) else it })
            },
        )
    }

    private fun DeckDocument.pick(list: List<String>, picked: String, source: FontFamilySource) =
        FontCycleEdits.applyTo(this, "s001", "s1:prose", 0, list, picked, source)

    private fun DeckDocument.cycle() =
        FontCycleEdits.familiesOf(slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds.single())

    /** The deck checks font names exactly when it loads. */
    private fun assertCycleIsDeclared(doc: DeckDocument) {
        val used = DeckFontReferences.of(doc).filter { it.kind == DeckFontReference.Kind.FontCycle }.map { it.family }
        assertTrue(used.isNotEmpty() && DeckFontFamilyChoices.declaredFamilies(doc.fonts).containsAll(used))
    }

    @Test
    fun `an installed family with a comma stays one family`() {
        val doc = deck("Inter").pick(listOf("Inter", "Foo, Bar"), "Foo, Bar", FontFamilySource.Installed)
        assertEquals(listOf("Inter", "Foo Bar"), doc.cycle())
        assertEquals(DeckFontDeclaration(family = "Foo Bar", system = true, fallback = "Inter"), doc.fonts.last())
        assertTrue(DeckFontFamilyChoices.sameFamily("Foo Bar", "Foo, Bar"), "the resolver finds the installed font by this name")
        assertCycleIsDeclared(doc)
    }

    @Test
    fun `a family of the deck with a comma gets the name everywhere`() {
        val before = deck("Inter", "Foo, Bar")
        val theme = before.themes.getValue("dark")
        val used = before.copy(themes = mapOf("dark" to theme.copy(typography = mapOf("title" to TextStyleOverride(font = "Foo, Bar")))))
        val doc = used.pick(listOf("Foo, Bar"), "Foo, Bar", FontFamilySource.Deck)
        assertEquals(listOf("Foo Bar"), doc.cycle())
        assertEquals(listOf("Inter", "Foo Bar"), doc.fonts.map { it.family })
        assertEquals("fonts/Foo, Bar.ttf", doc.fonts.last().src, "the file stays")
        assertEquals("Foo Bar", doc.themes.getValue("dark").typography.getValue("title").font)
        assertCycleIsDeclared(doc)
    }

    @Test
    fun `a name without a comma is written as it is`() {
        val before = deck("Inter", "Foo, Bar")
        val doc = before.pick(listOf("Inter", "Avenir Next"), "Avenir Next", FontFamilySource.Installed)
        assertEquals(listOf("Inter", "Avenir Next"), doc.cycle())
        assertEquals(listOf("Inter", "Foo, Bar", "Avenir Next"), doc.fonts.map { it.family }, "no other family changes")
        assertCycleIsDeclared(doc)
    }
}

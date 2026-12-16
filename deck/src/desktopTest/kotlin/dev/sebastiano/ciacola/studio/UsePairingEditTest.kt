package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogResource
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.core.fonts.sheets.PairFontsApplyPlan
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The edit that Use pairing makes, through the real store and the deck's own validation. */
class UsePairingEditTest {

    private fun use(document: DeckDocument, roles: Map<FontRole, String>, themeName: String): DeckDocumentStore {
        val declared = DeckFontFamilyChoices.declaredFamilies(document.fonts)
        val plan = PairFontsApplyPlan.of(roles, declared, GoogleFontsCatalogResource.catalog)
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        assertTrue(store.edit(USE_PAIRING_LABEL) { usePairingEdit(it, plan.builtIn, plan.roles, themeName) }, "${store.lastRejectedEditErrors}")
        return store
    }

    private fun errors(document: DeckDocument) = DeckDocumentCodec.validate(document).filter { it.severity != IssueSeverity.LintWarning }

    @Test
    fun `a deck with an implicit theme gets the pairing, and one undo takes it back`() {
        val deck = DeckDocument(
            id = "implicit",
            title = "Implicit",
            fonts = listOf(DeckFontDeclaration(family = "Inter", src = "fonts/Inter-Regular.ttf")),
            slides = listOf(SlideSpec(id = "a")),
        )
        assertTrue(deck.themes.isEmpty())
        val theme = DocumentThemeResolver.resolveActiveThemeName(deck)
        val store = use(deck, mapOf(FontRole.Display to "Inter", FontRole.Body to "Inter", FontRole.Code to "JetBrains Mono"), theme)

        val after = store.document
        val typography = after.themes.getValue(theme).typography
        assertEquals("Inter", typography["title"]?.font)
        assertEquals("JetBrains Mono", typography["code"]?.font)
        assertEquals(theme, after.defaultTheme)
        assertEquals(emptyList(), errors(after))
        assertEquals(USE_PAIRING_LABEL, store.undoLabel)

        store.undo()
        assertEquals(deck, store.document)
    }

    @Test
    fun `a family the deck spells differently keeps the deck's spelling`() {
        val deck = DeckDocument(
            id = "spelling",
            title = "Spelling",
            fonts = listOf(
                DeckFontDeclaration(family = "Inter", src = "fonts/Inter-Regular.ttf"),
                DeckFontDeclaration(family = "JetBrainsMono", src = "fonts/JetBrainsMono-Regular.ttf"),
            ),
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf(SlideSpec(id = "a")),
        )
        val store = use(deck, mapOf(FontRole.Display to "Inter", FontRole.Body to "Inter", FontRole.Code to "JetBrains Mono"), "dark")

        val after = store.document
        assertEquals("JetBrainsMono", after.themes.getValue("dark").typography["code"]?.font)
        assertEquals(deck.fonts, after.fonts)
        val issues = DeckDocumentCodec.validate(after)
        assertTrue(issues.none { it.code == "UNKNOWN_FONT" }, issues.toString())
        assertEquals(emptyList(), errors(after))
    }
}

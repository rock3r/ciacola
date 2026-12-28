package dev.sebastiano.ciacola.core.fonts.sheets

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.SyntheticTtfBuilder
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontCategory
import dev.sebastiano.ciacola.core.fonts.pairing.FontPairing
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.core.fonts.pairing.PairingRegister
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tests the state of the Browse Google Fonts and Pair Fonts sheets (#39) on the real offline catalog. */
class FontSheetsStateTest {
    private val pairing = FontPairing()
    private val catalog = pairing.catalog
    private val deckFamilies = mapOf(FontRole.Display to "Inter", FontRole.Body to "Inter", FontRole.Code to "JetBrains Mono")

    @Test
    fun `the category strip and the filter popover narrow the Browse list`() {
        val all = BrowseFonts.search(catalog, BrowseFontsFilter(), declaredFamilies = emptyList())
        assertEquals(BrowseFonts.RESULT_LIMIT, all.size)

        val mono = BrowseFonts.search(catalog, BrowseFontsFilter(category = BrowseFontsCategory.Mono), emptyList())
        assertTrue(mono.isNotEmpty())
        assertTrue(mono.all { GoogleFontCategory.Monospace in it.family.categories }, mono.map { it.family.family }.toString())

        val variable = BrowseFonts.search(catalog, BrowseFontsFilter(category = BrowseFontsCategory.Serif, variableOnly = true), emptyList())
        assertTrue(variable.isNotEmpty())
        assertTrue(variable.all { it.family.isVariable && GoogleFontCategory.Serif in it.family.categories })

        val multiAxis = BrowseFonts.search(catalog, BrowseFontsFilter(multiAxis = true), emptyList())
        assertTrue(multiAxis.isNotEmpty())
        assertTrue(multiAxis.all { it.family.axes.size >= BrowseFontsFilter.MULTI_AXIS_MIN })
        assertEquals(1, BrowseFontsFilter(multiAxis = true).activeFilterCount)
        assertEquals(2, BrowseFontsFilter(variableOnly = true, multiAxis = true).activeFilterCount)
    }

    @Test
    fun `a family the deck declares stays in the list and is marked in deck`() {
        val rows = BrowseFonts.search(catalog, BrowseFontsFilter(text = "Bitter"), declaredFamilies = listOf("bitter"))
        val bitter = assertNotNull(rows.firstOrNull { it.family.family == "Bitter" })
        assertTrue(bitter.inDeck)
        assertTrue(BrowseFonts.search(catalog, BrowseFontsFilter(text = "Bitter"), emptyList()).none { it.inDeck })
    }

    @Test
    fun `the selected pairing fills the open role dropdowns and leaves the locked ones`() {
        val state = PairFontsState.initial(deckFamilies, FontRole.Display).withOptions(PairFontsOptions(showDetails = true)).select(2)
        val kit = mapOf(FontRole.Display to "Fraunces", FontRole.Body to "Epunda Slab", FontRole.Code to "Spline Sans Mono")
        val shown = state.showingKit(kit)
        assertEquals(mapOf(FontRole.Display to "Inter", FontRole.Body to "Epunda Slab", FontRole.Code to "Spline Sans Mono"), shown.families)
        // Only the dropdowns change: the locks, the selection, the options and the history stay.
        assertEquals(state.locked, shown.locked)
        assertEquals(state.locks, shown.locks)
        assertEquals(2, shown.selected)
        assertEquals(state.options, shown.options)
        assertEquals(state.history, shown.history)
        // Locking an open role now keeps the font the dropdown shows.
        assertEquals("Epunda Slab", shown.toggleLock(FontRole.Body).locks[FontRole.Body])
        // Showing the same pairing again changes nothing.
        assertTrue(shown.showingKit(kit) === shown)
    }

    @Test
    fun `Pair locks a monospaced family as Code and keeps the picker role otherwise`() {
        val mono = assertNotNull(catalog.family("JetBrains Mono"))
        val serif = assertNotNull(catalog.family("Bitter"))
        assertEquals(FontRole.Code, BrowseFonts.pairRoleFor(mono, FontRole.Body))
        assertEquals(FontRole.Body, BrowseFonts.pairRoleFor(serif, FontRole.Body))
        assertEquals(FontRole.Display, BrowseFonts.pairRoleFor(serif, null))
        assertEquals(FontRole.Display, BrowseFonts.pairRoleFor(serif, FontRole.Code))
        assertTrue(BrowseFonts.caption(serif).startsWith("Serif"))
    }

    @Test
    fun `at most two roles lock, and a lock change starts a new history`() {
        val start = PairFontsState.initial(deckFamilies)
        assertEquals(setOf(FontRole.Display), start.locked)
        val two = start.toggleLock(FontRole.Body)
        assertEquals(setOf(FontRole.Display, FontRole.Body), two.locked)
        assertFalse(two.canLock(FontRole.Code))
        assertEquals(two, two.toggleLock(FontRole.Code))
        assertEquals(listOf(FontRole.Code), two.openRoles)

        val shuffled = two.copy(history = two.history.copy(rounds = 3), selected = 2)
        val unlocked = shuffled.toggleLock(FontRole.Display)
        assertEquals(setOf(FontRole.Body), unlocked.locked)
        assertTrue(unlocked.history.isEmpty)
        assertEquals(0, unlocked.selected)
    }

    @Test
    fun `picking a family locks its role when it can`() {
        val start = PairFontsState.initial(deckFamilies)
        val picked = start.withFamily(FontRole.Code, "Fira Code")
        assertEquals("Fira Code", picked.families[FontRole.Code])
        assertEquals(setOf(FontRole.Display, FontRole.Code), picked.locked)
        val full = picked.withFamily(FontRole.Body, "Lora")
        assertEquals("Lora", full.families[FontRole.Body])
        assertEquals(setOf(FontRole.Display, FontRole.Code), full.locked)
    }

    @Test
    fun `a font picked for the open role is the one Use pairing applies`() {
        val locked = PairFontsState.initial(deckFamilies).toggleLock(FontRole.Body).select(2)
        val kit = mapOf(FontRole.Display to "Inter", FontRole.Body to "Inter", FontRole.Code to "Spline Sans Mono")
        val picked = locked.showingKit(kit).withFamily(FontRole.Code, "Fira Code")
        // The pick replaces only the pairing's Code font; the selection stays, so the pairing stays too.
        assertEquals(2, picked.selected)
        assertEquals(kit + (FontRole.Code to "Fira Code"), picked.rolesFor(kit))
        assertEquals("Fira Code", picked.showingKit(kit).families[FontRole.Code])

        // Unlocking another role to lock the picked font keeps the pick.
        val relocked = picked.toggleLock(FontRole.Body).showingKit(kit).toggleLock(FontRole.Code)
        assertEquals("Fira Code", relocked.locks[FontRole.Code])

        // A pairing the author selects, or a new Shuffle round, shows its own fonts again.
        val reselected = picked.select(2)
        assertEquals(kit, reselected.rolesFor(kit))
        assertEquals("Spline Sans Mono", reselected.showingKit(kit).families[FontRole.Code])
        val shown = PairFontsSuggester(pairing).suggest(locked).kits
        assertTrue(shown.isNotEmpty())
        assertEquals(kit, picked.shuffled(shown).rolesFor(kit))
    }

    @Test
    fun `the style range restarts the history but the details switch does not`() {
        val state = PairFontsState.initial(deckFamilies).copy(selected = 1)
        val distinct = state.withOptions(state.options.copy(register = PairingRegister.Distinct))
        assertEquals(PairingRegister.Distinct, distinct.options.register)
        assertEquals(0, distinct.selected)
        val details = state.withOptions(state.options.copy(showDetails = true))
        assertEquals(1, details.selected)
    }

    @Test
    fun `locking a role changes the suggestions, and Shuffle never shows a companion twice`() {
        val suggester = PairFontsSuggester(pairing)
        val start = PairFontsState.initial(mapOf(FontRole.Display to "Fraunces", FontRole.Body to "Inter", FontRole.Code to "JetBrains Mono"))
        val first = suggester.suggest(start)
        assertNull(first.message)
        assertEquals(PairFontsState.KIT_COUNT, first.kits.size)
        assertTrue(first.kits.all { it[FontRole.Display].candidate.family == "Fraunces" && it[FontRole.Display].locked })

        val bodyLocked = suggester.suggest(start.toggleLock(FontRole.Body))
        assertTrue(bodyLocked.kits.all { it[FontRole.Body].candidate.family == "Inter" })
        assertTrue(bodyLocked.kits.all { it[FontRole.Body].locked })

        val shown = first.kits.flatMap { kit -> listOf(kit[FontRole.Body].candidate.key, kit[FontRole.Code].candidate.key) }.toSet()
        val next = start.shuffled(first.kits)
        assertEquals(1, next.history.rounds)
        val second = suggester.suggest(next)
        assertEquals(PairFontsState.KIT_COUNT, second.kits.size)
        for (kit in second.kits) {
            assertFalse(kit[FontRole.Body].candidate.key in shown, kit[FontRole.Body].candidate.family)
            assertFalse(kit[FontRole.Code].candidate.key in shown, kit[FontRole.Code].candidate.family)
        }
    }

    @Test
    fun `Shuffle goes on to new companions after it has shown them all and started again`() {
        val suggester = PairFontsSuggester(pairing)
        val families = mapOf(FontRole.Display to "Fraunces", FontRole.Body to "Inter", FontRole.Code to "JetBrains Mono")
        var state = PairFontsState.initial(families).toggleLock(FontRole.Body)
        fun codeFonts() = suggester.suggest(state).kits.map { it[FontRole.Code].candidate.key }

        val first = codeFonts()
        val seen = first.toMutableSet()
        var startedAgain = false
        for (round in 1..100) {
            state = state.shuffled(suggester.suggest(state).kits)
            val shown = codeFonts()
            startedAgain = shown.any { it in seen }
            if (startedAgain) break
            seen += shown
        }
        assertTrue(startedAgain, "Shuffle never ran out of code fonts")
        assertEquals(first, codeFonts())

        state = state.shuffled(suggester.suggest(state).kits)
        val next = codeFonts()
        assertTrue(next.isNotEmpty())
        assertTrue(next.none { it in first }, "Shuffle shows the same code fonts again: $next")
    }

    @Test
    fun `prefer variable fonts puts kits with variable companions first`() {
        val suggester = PairFontsSuggester(pairing)
        val state = PairFontsState.initial(mapOf(FontRole.Display to "Fraunces", FontRole.Body to "Inter", FontRole.Code to "JetBrains Mono"))
        val preferred = suggester.suggest(state.withOptions(state.options.copy(preferVariable = true))).kits
        assertEquals(PairFontsState.KIT_COUNT, preferred.size)
        val statics = preferred.map { kit -> kit.choices.values.count { !it.locked && !it.candidate.isVariable } }
        assertEquals(statics.sorted(), statics)
    }

    @Test
    fun `no lock or an unknown font gives a message, not kits`() {
        val suggester = PairFontsSuggester(pairing)
        val none = suggester.suggest(PairFontsState(deckFamilies, emptySet()))
        assertTrue(none.kits.isEmpty())
        assertNotNull(none.message)
        val unknown = suggester.suggest(PairFontsState.initial(deckFamilies + (FontRole.Display to "No Such Family 123")))
        assertTrue(unknown.kits.isEmpty())
        assertTrue(unknown.message.orEmpty().contains("No Such Family 123"))
    }

    @Test
    fun `a family only the deck embeds is measured from its file`() {
        val file = listOf(File("examples/shared/src/commonMain/composeResources/font/Inter-Bold.ttf"), File("../examples/shared/src/commonMain/composeResources/font/Inter-Bold.ttf"))
            .first { it.exists() }
        val suggester = PairFontsSuggester(pairing) { family -> if (family == "House Sans") file else null }
        val kits = suggester.suggest(PairFontsState.initial(deckFamilies + (FontRole.Display to "House Sans"))).kits
        assertEquals(PairFontsState.KIT_COUNT, kits.size)
        // The file calls itself Inter, but the kits keep the name the deck declares.
        assertTrue(kits.all { suggester.familiesOf(it)[FontRole.Display] == "House Sans" }, kits.map(suggester::familiesOf).toString())
        // No label names the file's own family for the locked role.
        val lines = kits.flatMap { kit -> kit.choices.values.flatMap { it.rationale + it.legibilityWarnings } }
        assertTrue(lines.none { "Inter (display)" in it }, lines.toString())
        // The apply plan keeps the declared name and downloads nothing for it.
        val plan = PairFontsApplyPlan.of(suggester.familiesOf(kits.first()), declaredFamilies = listOf("House Sans", "Inter", "JetBrains Mono"), catalog = catalog)
        assertEquals("House Sans", plan.roles[FontRole.Display])
        assertTrue(plan.download.none { it.family == "Inter" }, plan.download.toString())
    }

    @Test
    fun `an embedded font whose file has no family name can be locked`() {
        val inter = listOf(File("examples/shared/src/commonMain/composeResources/font/Inter-Bold.ttf"), File("../examples/shared/src/commonMain/composeResources/font/Inter-Bold.ttf"))
            .first { it.exists() }
        val file = File.createTempFile("nameless-font", ".ttf")
        try {
            file.writeBytes(SyntheticTtfBuilder.repackSfnt(inter.readBytes(), removals = setOf("name")))
            val suggester = PairFontsSuggester(pairing) { family -> if (family == "House Sans") file else null }
            val suggestions = suggester.suggest(PairFontsState.initial(deckFamilies + (FontRole.Display to "House Sans")))
            assertNull(suggestions.message)
            assertEquals(PairFontsState.KIT_COUNT, suggestions.kits.size)
            assertTrue(suggestions.kits.all { suggester.familiesOf(it)[FontRole.Display] == "House Sans" })
        } finally {
            file.delete()
        }
    }

    @Test
    fun `a built-in font the deck spells without spaces can be locked`() {
        // The font loads from the app, not from a file of the deck, so there is no local file to measure.
        val suggester = PairFontsSuggester(pairing)
        val families = deckFamilies + (FontRole.Code to "JetBrainsMono")
        val suggestions = suggester.suggest(PairFontsState.initial(families, FontRole.Code))
        assertNull(suggestions.message)
        assertEquals(PairFontsState.KIT_COUNT, suggestions.kits.size)
        assertTrue(suggestions.kits.all { suggester.familiesOf(it)[FontRole.Code] == "JetBrainsMono" })
    }

    @Test
    fun `the apply plan downloads only what the deck does not have`() {
        val roles = mapOf(FontRole.Display to "Fraunces", FontRole.Body to "inter", FontRole.Code to "JetBrains Mono")
        val plan = PairFontsApplyPlan.of(roles, declaredFamilies = listOf("JetBrains Mono"), catalog = catalog)
        assertEquals(listOf("Fraunces"), plan.download.map { it.family })
        assertEquals(setOf("Inter"), plan.builtIn.keys)
        assertEquals("Inter", plan.roles[FontRole.Body])
        assertFailsWith<IllegalArgumentException> {
            PairFontsApplyPlan.of(mapOf(FontRole.Display to "No Such Family 123"), emptyList(), catalog)
        }
    }

    @Test
    fun `the preview documents put the candidate fonts in the roles and keep the deck`() {
        val document = SAMPLE_DECK
        val faces = mapOf("Fraunces" to listOf(DeckFontDeclaration(family = "Fraunces", src = "fonts/fraunces/Fraunces.ttf")))
        val roles = mapOf(FontRole.Display to "Fraunces", FontRole.Body to "Inter", FontRole.Code to "Inter")
        assertTrue(FontSheetPreviewDocuments.isReady(document, roles, faces))
        assertFalse(FontSheetPreviewDocuments.isReady(document, roles, emptyMap()))

        val sample = checkNotNull(FontSheetPreviewDocuments.sample(document, roles, faces, themeName = null))
        assertEquals(listOf(FontSheetPreviewDocuments.SAMPLE_SLIDE_ID), sample.slides.map { it.id })
        assertEquals(3, sample.slides.single().nodes.size)
        assertTrue(sample.fonts.any { it.family == "Fraunces" })
        val theme = sample.themes.values.single()
        assertEquals("Fraunces", theme.typography["title"]?.font)
        assertEquals("Inter", theme.typography["body"]?.font)

        assertEquals("Inter", theme.typography["code"]?.font)
    }

    @Test
    fun `the audition shows the current slide only when it has Display, Body and Code text`() {
        val faces = mapOf("Fraunces" to listOf(DeckFontDeclaration(family = "Fraunces", src = "fonts/fraunces/Fraunces.ttf")))
        val roles = mapOf(FontRole.Display to "Fraunces", FontRole.Body to "Inter", FontRole.Code to "Inter")

        // Slide "b" has no text, so the audition falls back to the sample slide.
        val fallback = checkNotNull(FontSheetPreviewDocuments.audition(SAMPLE_DECK, "b", roles, faces, themeName = null))
        assertEquals(listOf(FontSheetPreviewDocuments.SAMPLE_SLIDE_ID), fallback.slides.map { it.id })
        assertEquals(SAMPLE_DECK.fonts.size + 1, fallback.fonts.size)

        fun text(id: String, style: String) = NodeSpec(id = id, text = TextPayload(RichTextValue.Plain(id), style = style))
        val full = SlideSpec(
            id = "full",
            nodes = listOf(
                text("t", "heading"),
                NodeSpec(id = "col", column = ContainerPayload(children = listOf(text("b", "caption")))),
                NodeSpec(id = "c", code = CodePayload("val x = 1")),
            ),
        )
        assertTrue(FontSheetPreviewDocuments.showsAllRoles(full))
        assertFalse(FontSheetPreviewDocuments.showsAllRoles(full.copy(nodes = full.nodes.dropLast(1))))
        val deck = SAMPLE_DECK.copy(slides = SAMPLE_DECK.slides + full)
        val audition = checkNotNull(FontSheetPreviewDocuments.audition(deck, "full", roles, faces, themeName = null))
        assertEquals(listOf("full"), audition.slides.map { it.id })
        assertEquals("Fraunces", audition.themes.values.single().typography["heading"]?.font)
    }

    @Test
    fun `a preview the fonts cannot be set in is null, never the deck's old fonts`() {
        val faces = mapOf("Fraunces" to listOf(DeckFontDeclaration(family = "Fraunces", src = "fonts/fraunces/Fraunces.ttf")))
        val roles = mapOf(FontRole.Display to "Fraunces", FontRole.Body to "Inter", FontRole.Code to "Inter")
        assertNull(FontSheetPreviewDocuments.sample(SAMPLE_DECK, roles, faces, themeName = "no-such-theme"))
        assertNull(FontSheetPreviewDocuments.audition(SAMPLE_DECK.copy(themes = emptyMap(), defaultTheme = null), "a", roles, faces, themeName = null))
    }

    @Test
    fun `the apply plan writes the deck's own spelling of a declared family`() {
        val roles = mapOf(FontRole.Display to "inter", FontRole.Body to "Inter", FontRole.Code to "JetBrains Mono")
        val plan = PairFontsApplyPlan.of(roles, declaredFamilies = listOf("Inter", "JetBrainsMono"), catalog = catalog)
        assertEquals(mapOf(FontRole.Display to "Inter", FontRole.Body to "Inter", FontRole.Code to "JetBrainsMono"), plan.roles)
        assertTrue(plan.download.isEmpty() && plan.builtIn.isEmpty(), plan.toString())
        // A catalog family takes the catalog's spelling, which its downloaded declarations use.
        val fraunces = PairFontsApplyPlan.of(mapOf(FontRole.Display to "fraunces"), declaredFamilies = emptyList(), catalog = catalog)
        assertEquals("Fraunces", fraunces.roles[FontRole.Display])
    }

    private companion object {
        val SAMPLE_DECK = DeckDocument(
            id = "sheets",
            title = "Sheets",
            fonts = listOf(DeckFontDeclaration(family = "Inter", src = "fonts/Inter-Regular.ttf")),
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf(SlideSpec(id = "a"), SlideSpec(id = "b")),
        )
    }
}

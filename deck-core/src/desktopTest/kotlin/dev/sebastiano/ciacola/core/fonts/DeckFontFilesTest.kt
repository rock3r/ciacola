package dev.sebastiano.ciacola.core.fonts

import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogResource
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.core.fonts.sheets.PairFontsApplyPlan
import dev.sebastiano.ciacola.core.fonts.sheets.PairFontsOptions
import dev.sebastiano.ciacola.core.fonts.sheets.PairFontsState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The families that need files, the faces that stay next to new files, and what Use pairing plans for them. */
class DeckFontFilesTest {
    private fun face(file: String, weight: Int? = null, italic: Boolean = false, variable: Boolean = false, family: String = "Bitter") =
        DeckFontDeclaration(family = family, src = "fonts/$file.ttf", weight = weight, italic = italic, variable = variable)

    private val all = 100..900

    private fun files(family: String, vararg faces: DeckFontDeclaration) = DeckFontFiles(
        mapOf(
            family to faces.map { face ->
                DeckFontFiles.LoadingFace(face, if (face.variable) (100..900 step 100).toSet() else setOfNotNull(face.weight))
            },
        ),
    )

    @Test
    fun `a family needs files by the resolver's name rules`() {
        val files = DeckFontFiles(mapOf("FiraCode" to emptyList()))
        assertTrue(files.needsFiles("Fira Code"))
        assertFalse(files.needsFiles("Fira Sans"))
        assertFalse(DeckFontFiles.Complete.needsFiles("Fira Code"))
    }

    @Test
    fun `a face that loads stays when the new files have none for it`() {
        val italic = face("old-italic", weight = 400, italic = true, family = "bitter")
        val regular = face("old-regular", weight = 400, family = "bitter")
        val files = files("bitter", italic, regular)

        val variable = face("Bitter[wght]", variable = true)
        assertEquals(listOf(variable, italic.copy(family = "Bitter")), files.withLoadingFaces("Bitter", listOf(variable), all), "the deck keeps its italic")
        val slanted = face("Bitter-Italic[wght]", italic = true, variable = true)
        assertEquals(listOf(variable, slanted), files.withLoadingFaces("Bitter", listOf(variable, slanted), all))
        assertEquals(listOf(variable), files.withLoadingFaces("Lora", listOf(variable), all), "another family keeps nothing")
    }

    @Test
    fun `static files replace only the weights that they have`() {
        val black = face("old-black", weight = 900)
        val old = face("old-regular", weight = 400)
        val variable = face("old-variable", italic = true, variable = true)
        val files = files("Bitter", black, old, variable)
        val added = listOf(face("Bitter-Regular", weight = 400), face("Bitter-Italic", weight = 400, italic = true))

        assertEquals(added + listOf(black, variable), files.withLoadingFaces("Bitter", added, null))
    }

    @Test
    fun `a new variable font replaces only the weights in its range`() {
        val black = face("old-black", weight = 900)
        val regular = face("old-regular", weight = 400)
        val added = listOf(face("Bitter[wght]", variable = true))

        assertEquals(added + black, files("Bitter", black, regular).withLoadingFaces("Bitter", added, 300..700))
        val wide = face("old-variable", variable = true)
        assertEquals(added + wide, files("Bitter", wide).withLoadingFaces("Bitter", added, 300..700), "it has 100 and 900")
        assertEquals(added, files("Bitter", wide).withLoadingFaces("Bitter", added, all))
        assertEquals(added + regular, files("Bitter", regular).withLoadingFaces("Bitter", added, null), "the range is not known")
        assertEquals(added, files("Bitter", added.single()).withLoadingFaces("Bitter", added, null), "the same file again")
    }

    @Test
    fun `a file with a weight between the ones a variable font draws stays`() {
        val between = face("old-book", weight = 450)
        val end = face("old-end", weight = 350)
        val added = listOf(face("Bitter[wght]", variable = true))

        assertEquals(added + between, files("Bitter", between, end).withLoadingFaces("Bitter", added, 350..900), "the deck draws 350, 400 and 500")
    }

    @Test
    fun `the apply plan gets files for a declared family that needs them`() {
        val roles = mapOf(FontRole.Display to "fraunces", FontRole.Body to "Inter", FontRole.Code to "House Mono")
        val declared = listOf("fraunces", "Inter", "House Mono")
        fun plan(without: Set<String>) = PairFontsApplyPlan.of(roles, declared, GoogleFontsCatalogResource.catalog, without)

        val complete = plan(emptySet())
        assertTrue(complete.download.isEmpty() && complete.builtIn.isEmpty(), complete.toString())

        val repaired = plan(setOf("fraunces", "Inter", "House Mono"))
        assertEquals(listOf("Fraunces"), repaired.download.map { it.family })
        assertEquals(setOf("Inter"), repaired.builtIn.keys)
        // There are no files for a family that only the deck knows, so it stays as it is.
        assertEquals(mapOf(FontRole.Display to "Fraunces", FontRole.Body to "Inter", FontRole.Code to "House Mono"), repaired.roles)
    }

    @Test
    fun `suggestions belong to the locks, the options and the history of their state`() {
        val state = PairFontsState.initial(mapOf(FontRole.Display to "Inter", FontRole.Body to "Inter", FontRole.Code to "JetBrains Mono"))
        val key = state.suggestionsKey
        assertNotEquals(key, state.toggleLock(FontRole.Body).suggestionsKey)
        assertNotEquals(key, state.withFamily(FontRole.Display, "Bitter").suggestionsKey)
        assertNotEquals(key, state.withOptions(PairFontsOptions(preferVariable = true)).suggestionsKey)
        assertNotEquals(key, state.copy(history = state.history.copy(rounds = 1)).suggestionsKey)
        // The bar, the selected pairing and the details do not change what the engine answers.
        assertEquals(key, state.select(2).suggestionsKey)
        assertEquals(key, state.showingKit(mapOf(FontRole.Body to "Lora")).suggestionsKey)
        assertEquals(key, state.withOptions(PairFontsOptions(showDetails = true)).suggestionsKey)
    }
}

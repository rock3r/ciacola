package dev.sebastiano.ciacola.effects.v2

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.render.DocumentColorResolver
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.document.render.toSlideTransitionV2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** A `split` plays the direction that Studio shows for it, whatever its spelling in the document. */
class SplitDirectionTest {

    private val colors = DocumentColorResolver(themeSpec = null, baseTheme = resolveDeckTheme(DeckDocument(id = "split"), null))

    private fun assertPlays(direction: String?, vertical: Boolean, outward: Boolean) {
        val split = assertIs<SlideTransitionV2.Split>(
            TransitionSpec(type = TransitionType.Split, direction = direction).toSlideTransitionV2(colors),
        )
        assertEquals(vertical to outward, split.vertical to split.outward, "vertical and outward of '$direction'")
    }

    @Test
    fun `a split plays the same direction for every spelling of it`() {
        for (name in listOf("horizontalIn", "horizontal-in", "horizontal_in", "Horizontal in")) {
            assertPlays(name, vertical = false, outward = false)
        }
        for (name in listOf("verticalIn", "vertical-in", "Vertical in")) {
            assertPlays(name, vertical = true, outward = false)
        }
        for (name in listOf("horizontalOut", "horizontal-out", "Horizontal out")) {
            assertPlays(name, vertical = false, outward = true)
        }
        // An unknown name plays the default, as the deck check says.
        for (name in listOf(null, "verticalOut", "sideways")) {
            assertPlays(name, vertical = true, outward = true)
        }
    }
}

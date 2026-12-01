package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.theme.relativeLuminance
import kotlin.test.Test
import kotlin.test.assertTrue

/** The selection halo stands out from the slide it sits on, whatever the IDE theme (#206). */
class SelectionHaloTest {

    @Test
    fun `a dark slide gets a light halo and a light slide a dark one`() {
        val darkSlide = Color(0xFF0B0D12)
        val lightSlide = Color(0xFFF4F1EA)
        assertTrue(relativeLuminance(selectionHaloFor(darkSlide).copy(alpha = 1f)) > 0.8f, "light halo on a dark slide")
        assertTrue(relativeLuminance(selectionHaloFor(lightSlide).copy(alpha = 1f)) < 0.1f, "dark halo on a light slide")
    }
}

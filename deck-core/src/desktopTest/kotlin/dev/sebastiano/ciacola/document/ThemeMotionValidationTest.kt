package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals

/** The checks of a theme's default duration and curve (`themes.<name>.motion`). */
class ThemeMotionValidationTest {
    private fun codes(motion: ThemeMotionDefaults): Set<String> = DeckDocumentCodec.validate(
        DeckDocument(
            id = "theme-motion",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", motion = motion)),
            slides = listOf(SlideSpec(id = "s1")),
        ),
    ).filter { it.address.startsWith("<root>/themes/dark/motion") }.mapTo(mutableSetOf()) { it.code }

    @Test
    fun aDefaultDurationGoesWithASpringButBothAreStillChecked() {
        // Animations with another curve and no duration of their own take the theme's duration.
        assertEquals(emptySet(), codes(ThemeMotionDefaults(durationMs = 350, curve = Curve.Spring(damping = 0.8, stiffness = 380.0))))
        assertEquals(
            setOf("NEGATIVE_DURATION_MS", "SPRING_DAMPING_OUT_OF_RANGE", "SPRING_STIFFNESS_OUT_OF_RANGE"),
            codes(ThemeMotionDefaults(durationMs = -1, curve = Curve.Spring(damping = 0.01, stiffness = 5.0))),
        )
    }
}

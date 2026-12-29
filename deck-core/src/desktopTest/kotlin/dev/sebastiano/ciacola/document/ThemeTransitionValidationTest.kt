package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** `themes.<name>.motion.transition` plays on every slide without its own transition, so it gets the same checks. */
class ThemeTransitionValidationTest {

    private fun decode(transition: String): DeckDecodeResult = DeckDocumentCodec.decode(
        """
            {
              "format": $CURRENT_DECK_FORMAT_VERSION,
              "id": "theme-transition",
              "themes": { "t": { "motion": { "transition": $transition } } },
              "defaultTheme": "t",
              "slides": [ { "id": "s0" }, { "id": "s1" } ]
            }
        """.trimIndent(),
    )

    @Test
    fun `a bezier that cannot play is a load error, as on a slide`() {
        val failure = assertIs<DeckDecodeResult.Failure>(decode("""{ "type": "push", "curve": { "bezier": [1.4, 0, 0.2, 1] } }"""))
        assertEquals(listOf("BEZIER_X_OUT_OF_RANGE"), failure.errors.map { it.code }, failure.errors.toString())
    }

    @Test
    fun `an unknown direction is a warning`() {
        val success = assertIs<DeckDecodeResult.Success>(decode("""{ "type": "push", "direction": "top" }"""))
        assertEquals(
            listOf("<root>/themes/t/motion/transition/direction"),
            success.lintIssues.filter { it.code == "TRANSITION_UNKNOWN_DIRECTION" }.map { it.address },
        )
    }

    @Test
    fun `a good transition has no issue`() {
        val success = assertIs<DeckDecodeResult.Success>(decode("""{ "type": "push", "direction": "up", "curve": { "bezier": [0.2, 0, 0, 1] } }"""))
        assertEquals(emptyList(), success.lintIssues.filter { it.address.startsWith("<root>/themes/") })
    }
}

package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** JSON and lint for Magic Move `unmatchedExit` / `unmatchedEnter`. */
class MagicMoveUnmatchedLintTest {

    private fun deck(t: TransitionSpec) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "unmatched",
        slides = listOf(
            SlideSpec(id = "a", beats = listOf(BeatSpec()), transition = t),
            SlideSpec(id = "b", beats = listOf(BeatSpec())),
        ),
    )

    private fun codes(t: TransitionSpec) = DeckDocumentCodec.validate(deck(t)).map { it.code }

    @Test
    fun `unmatched effects round-trip and lint`() {
        val t = TransitionSpec(type = TransitionType.MagicMove, unmatchedExit = "pop", unmatchedEnter = "flip", direction = "up")
        val printed = CanonicalJson.print(deck(t))
        assertEquals(t, assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed)).document.slides.first().transition)
        assertTrue(codes(t).none { it.startsWith("TRANSITION_") }, "${codes(t)}")
        assertTrue("TRANSITION_UNKNOWN_EFFECT" in codes(t.copy(unmatchedExit = "teleport")))
        assertTrue("TRANSITION_UNMATCHED_EFFECT_UNSUPPORTED" in codes(t.copy(unmatchedEnter = "sparkle")))
        assertTrue("TRANSITION_UNMATCHED_EFFECT_IGNORED" in codes(t.copy(fadeUnmatched = false)))
        assertTrue("TRANSITION_UNMATCHED_EFFECT_IGNORED" in codes(t.copy(type = TransitionType.Dissolve)))
    }

    @Test
    fun `emphasis-only effects cannot carry unmatched objects and say so`() {
        val t = TransitionSpec(type = TransitionType.MagicMove)
        val emphasisOnly = listOf("jiggle", "pulse", "spin", "shake", "colorPulse", "wave", "trackingBreathe", "axisWave")
        for (id in emphasisOnly) {
            assertTrue(BuildEffectRegistry.Standard.find(id)?.carriesUnmatchedObjects == false, id)
            for (field in listOf(t.copy(unmatchedExit = id), t.copy(unmatchedEnter = id))) {
                assertTrue("TRANSITION_UNMATCHED_EFFECT_UNSUPPORTED" in codes(field), "$id: ${codes(field)}")
            }
        }
        for (id in listOf("dissolve", "zoom", "moveIn", "pop", "flip", "drum", "rise")) {
            assertTrue(BuildEffectRegistry.Standard.find(id)?.carriesUnmatchedObjects == true, id)
        }
    }
}

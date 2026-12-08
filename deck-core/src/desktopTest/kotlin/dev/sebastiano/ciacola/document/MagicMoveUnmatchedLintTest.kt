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

    private fun nodeDeck(t: TransitionSpec, motion: MagicMoveNodeMotion, onSlide: String) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "unmatched-node",
        slides = listOf("a", "b").map { id ->
            val nodes = if (id == onSlide) {
                listOf(NodeSpec(id = "n", frame = FrameSpec(0.0, 0.0, 100.0, 100.0), shape = ShapePayload(geometry = ShapeGeometry.Rect), magicMove = motion))
            } else {
                emptyList()
            }
            SlideSpec(id = id, beats = listOf(BeatSpec()), transition = if (id == "a") t else null, nodes = nodes)
        },
    )

    @Test
    fun `per-node magicMove motion round-trips and lints`() {
        val mm = TransitionSpec(type = TransitionType.MagicMove)
        val enter = MagicMoveNodeMotion(
            enter = UnmatchedMotion(effect = "fadeMove", direction = "up", args = mapOf("distance" to kotlinx.serialization.json.JsonPrimitive(120))),
        )
        val doc = nodeDeck(mm, enter, onSlide = "b")
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(CanonicalJson.print(doc))).document
        assertEquals(enter, decoded.slides[1].nodes.single().magicMove)
        fun nodeCodes(d: DeckDocument) = DeckDocumentCodec.validate(d).map { it.code }.filter { it.startsWith("NODE_MAGIC_MOVE") }
        assertEquals(emptyList(), nodeCodes(doc))
        assertEquals(listOf("NODE_MAGIC_MOVE_UNKNOWN_EFFECT"), nodeCodes(nodeDeck(mm, MagicMoveNodeMotion(enter = UnmatchedMotion("teleport")), "b")))
        assertEquals(listOf("NODE_MAGIC_MOVE_EFFECT_UNSUPPORTED"), nodeCodes(nodeDeck(mm, MagicMoveNodeMotion(exit = UnmatchedMotion("jiggle")), "a")))
        // `enter` on the first slide (nothing enters it) and `exit` after a dissolve never play.
        assertEquals(listOf("NODE_MAGIC_MOVE_IGNORED"), nodeCodes(nodeDeck(mm, enter, onSlide = "a")))
        val exit = MagicMoveNodeMotion(exit = UnmatchedMotion("moveIn", direction = "left"))
        assertEquals(emptyList(), nodeCodes(nodeDeck(mm, exit, onSlide = "a")))
        assertEquals(listOf("NODE_MAGIC_MOVE_IGNORED"), nodeCodes(nodeDeck(mm.copy(type = TransitionType.Dissolve), exit, onSlide = "a")))
    }
}

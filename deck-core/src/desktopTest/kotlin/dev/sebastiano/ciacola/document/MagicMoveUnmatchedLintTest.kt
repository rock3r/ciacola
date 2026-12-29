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

    private fun effectIssues(motion: String, side: String = "enter"): List<Pair<String, String>> {
        val node = """{ "id": "n", "frame": { "w": 100, "h": 100 }, "shape": { "geometry": "rect" }, "magicMove": { "$side": $motion } }"""
        val (first, second) = if (side == "enter") "" to node else node to ""
        val result = DeckDocumentCodec.decode(
            """
                {
                  "format": $CURRENT_DECK_FORMAT_VERSION,
                  "id": "unmatched-args",
                  "slides": [
                    { "id": "a", "nodes": [ $first ], "transition": { "type": "magicMove" } },
                    { "id": "b", "nodes": [ $second ] }
                  ]
                }
            """.trimIndent(),
        )
        val success = assertIs<DeckDecodeResult.Success>(result, (result as? DeckDecodeResult.Failure)?.errors.toString())
        return success.lintIssues.filter { it.code.startsWith("EFFECT_") }.map { it.address to it.code }
    }

    @Test
    fun `the args and direction of a node's own effect get the checks of a build`() {
        assertEquals(
            listOf("b/n/magicMove/enter/args/distanse" to "EFFECT_ARG_UNDECLAREDKEY"),
            effectIssues("""{ "effect": "fadeMove", "args": { "distanse": 120 } }"""),
        )
        assertEquals(
            listOf("a/n/magicMove/exit/args/distance"),
            effectIssues("""{ "effect": "fadeMove", "args": { "distance": "far" } }""", side = "exit").map { it.first },
        )
        assertEquals(
            listOf("b/n/magicMove/enter" to "EFFECT_UNSUPPORTED_DIRECTION"),
            effectIssues("""{ "effect": "moveIn", "direction": "top" }"""),
        )
        assertEquals(emptyList(), effectIssues("""{ "effect": "fadeMove", "direction": "up", "args": { "distance": 120 } }"""))
    }
}

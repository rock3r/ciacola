package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** `split` directions and the `wipe` `shape` / `count` options: JSON and lint. */
class TransitionOptionsTest {

    private fun deck(t: TransitionSpec) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "transitions",
        slides = listOf(
            SlideSpec(id = "a", beats = listOf(BeatSpec()), transition = t),
            SlideSpec(id = "b", beats = listOf(BeatSpec())),
        ),
    )

    private fun codes(t: TransitionSpec) = DeckDocumentCodec.validate(deck(t)).map { it.code }

    @Test
    fun `new options round-trip canonically`() {
        for (t in listOf(
            TransitionSpec(type = TransitionType.Split, direction = "horizontalIn"),
            TransitionSpec(type = TransitionType.Wipe, shape = WipeShape.Bars, count = 6, direction = "down"),
            TransitionSpec(type = TransitionType.Wipe, shape = WipeShape.Diamond, center = Vec2(0.25, 0.75)),
        )) {
            val printed = CanonicalJson.print(deck(t))
            val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed))
            assertEquals(t, decoded.document.slides.first().transition)
            assertEquals(printed, CanonicalJson.print(decoded.document))
        }
        assertTrue("\"type\": \"split\"" in CanonicalJson.print(deck(TransitionSpec(type = TransitionType.Split))))
    }

    @Test
    fun `lint flags directions, shapes and counts that do not apply`() {
        assertTrue(codes(TransitionSpec(type = TransitionType.Split, direction = "verticalIn")).none { it.startsWith("TRANSITION_") })
        assertTrue("TRANSITION_UNKNOWN_DIRECTION" in codes(TransitionSpec(type = TransitionType.Split, direction = "left")))
        assertTrue("TRANSITION_UNKNOWN_DIRECTION" in codes(TransitionSpec(type = TransitionType.Scale, direction = "left")))
        assertTrue("TRANSITION_UNKNOWN_DIRECTION" in codes(TransitionSpec(type = TransitionType.Flip, direction = "upLeft")))
        assertTrue(codes(TransitionSpec(type = TransitionType.Cube, direction = "down")).none { it.startsWith("TRANSITION_") })
        assertTrue(codes(TransitionSpec(type = TransitionType.Scale, direction = "out", center = Vec2(0.3, 0.3))).none { it.startsWith("TRANSITION_") })
        val scale = TransitionSpec(type = TransitionType.Scale, direction = "out")
        assertEquals(SlideLayerOrder.AOverB, CrossSlideGeometry.transitionLayerOrder(scale))
        assertTrue("TRANSITION_SHAPE_IGNORED" in codes(TransitionSpec(type = TransitionType.Dissolve, shape = WipeShape.Circle)))
        assertTrue("TRANSITION_COUNT_IGNORED" in codes(TransitionSpec(type = TransitionType.Wipe, shape = WipeShape.Circle, count = 4)))
        assertTrue("TRANSITION_COUNT_RANGE" in codes(TransitionSpec(type = TransitionType.Wipe, shape = WipeShape.Bars, count = 1)))
        assertTrue(codes(TransitionSpec(type = TransitionType.Wipe, shape = WipeShape.Bars, count = 12)).none { it.startsWith("TRANSITION_") })
    }

    @Test
    fun `a direction that does not exist is a warning, and every spelling that plays is not`() {
        val moving = listOf(TransitionType.Push, TransitionType.Slide, TransitionType.Reveal, TransitionType.Wipe)
        for (type in moving) {
            for (direction in listOf("top", "bottom", "rtl", "in")) {
                assertTrue("TRANSITION_UNKNOWN_DIRECTION" in codes(TransitionSpec(type = type, direction = direction)), "$type $direction")
            }
            for (direction in listOf("left", "Right", "up", "top-to-bottom", "fromLeft", "upRight")) {
                assertTrue(codes(TransitionSpec(type = type, direction = direction)).none { it.startsWith("TRANSITION_") }, "$type $direction")
            }
        }
        assertTrue("TRANSITION_UNKNOWN_DIRECTION" in codes(TransitionSpec(type = TransitionType.Iris, direction = "left")))
        assertTrue(codes(TransitionSpec(type = TransitionType.Iris, direction = "close")).none { it.startsWith("TRANSITION_") })
    }

    /** A closing iris clips the outgoing slide, so that slide must be on top, however the deck spells it. */
    @Test
    fun `every spelling of a closing iris keeps the outgoing slide on top`() {
        for (direction in listOf("out", "close", "shrink", "toCenter", "to-center", "To Center")) {
            val iris = TransitionSpec(type = TransitionType.Iris, direction = direction)
            assertEquals(SlideLayerOrder.AOverB, CrossSlideGeometry.transitionLayerOrder(iris), direction)
        }
        for (direction in listOf(null, "in", "open", "expand", "fromCenter")) {
            val iris = TransitionSpec(type = TransitionType.Iris, direction = direction)
            assertEquals(SlideLayerOrder.BOverA, CrossSlideGeometry.transitionLayerOrder(iris), direction)
        }
    }
}

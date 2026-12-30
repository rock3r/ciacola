package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Deleting, skipping and moving several slides at once. */
class DeckSlidesEditsTest {
    private fun deck(vararg slides: SlideSpec) = DeckDocument(id = "d", slides = slides.toList())

    private fun plain(vararg ids: String) = deck(*ids.map { SlideSpec(id = it) }.toTypedArray())

    private fun DeckDocument.ids() = slides.map { it.id }

    private fun zoom(target: String) = NodeSpec(id = "z", frame = FrameSpec(0.0, 0.0, 480.0, 270.0), zoom = ZoomPayload(target = target))

    @Test
    fun oneSlideGivesTheSameResultAsTheEditForOne() {
        val doc = deck(SlideSpec(id = "a", nodes = listOf(zoom("b"))), SlideSpec(id = "b"), SlideSpec(id = "c"))
            .copy(loopPeriodsMs = mapOf("b/t/spin" to 900L))
        val (deleted, report) = DeckSlidesEdits.deleteSlides(doc, listOf("b"))
        val (expected, single) = DeckSlideEdits.deleteSlide(doc, "b")
        assertEquals(expected, deleted)
        assertEquals(single.describe(), report.describe())
        assertEquals(DeckSlideEdits.setSkipped(doc, "b", true), DeckSlidesEdits.setSkipped(doc, listOf("b"), true))
        assertEquals(DeckSlideEdits.moveSlideBy(doc, "b", 1), DeckSlidesEdits.moveSlidesBy(doc, listOf("b"), 1))
    }

    @Test
    fun deletedSlidesLeaveNoReferenceBehind() {
        val doc = deck(
            SlideSpec(id = "a", nodes = listOf(zoom("b"))),
            SlideSpec(id = "b", nodes = listOf(zoom("c"))),
            SlideSpec(id = "c"),
            SlideSpec(id = "e"),
        ).copy(loopPeriodsMs = mapOf("b/t/spin" to 900L, "c/t/spin" to 800L, "e/t/spin" to 700L))

        val (after, report) = DeckSlidesEdits.deleteSlides(doc, listOf("c", "b"))

        assertEquals(listOf("a", "e"), after.ids())
        assertEquals("e", after.slides.first().nodes.single().zoom?.target, "never a slide that goes too")
        assertEquals(mapOf("e/t/spin" to 700L), after.loopPeriodsMs)
        assertEquals(listOf("b", "c"), report.slideIds)
        assertEquals(listOf("a/z"), report.retargetedZooms, "only on a slide that stays, and once")
        assertEquals(setOf("b/t/spin", "c/t/spin"), report.removedLoopKeys.toSet())
    }

    @Test
    fun theReportCountsInPlainWords() {
        fun words(count: Int): List<String> {
            val ids = List(count) { "s/$it" }
            return SlideDeleteReport("s", materializedReprises = ids, retargetedZooms = ids, orphanedZooms = ids, removedLoopKeys = ids).describe()
        }
        assertEquals(emptyList(), words(0))
        assertEquals(
            listOf(
                "1 return slide keeps its content as an ordinary slide",
                "1 zoom now shows a later slide",
                "1 zoom has no slide to show",
                "1 loop setting was removed",
            ),
            words(1),
        )
        assertEquals(
            listOf(
                "2 return slides keep their content as ordinary slides",
                "2 zooms now show a later slide",
                "2 zooms have no slide to show",
                "2 loop settings were removed",
            ),
            words(2),
        )
    }

    @Test
    fun theReportSumsUpSeveralMagicMoves() {
        val magic = TransitionSpec(type = TransitionType.MagicMove)
        val doc = deck(
            SlideSpec(id = "a", transition = magic),
            SlideSpec(id = "b", transition = magic),
            SlideSpec(id = "c", transition = magic),
            SlideSpec(id = "e", transition = magic),
            SlideSpec(id = "f"),
        )
        val one = DeckSlidesEdits.deleteSlides(doc, listOf("b", "c")).second
        assertEquals(listOf("a" to "e"), one.relinkedMagicMoves)
        assertEquals(listOf("Magic Move from 'a' now morphs into 'e'"), one.describe())

        val two = DeckSlidesEdits.deleteSlides(doc, listOf("b", "e")).second
        assertEquals(listOf("a" to "c", "c" to "f"), two.relinkedMagicMoves)
        assertEquals(listOf("2 Magic Moves now lead to another slide"), two.describe())
    }

    @Test
    fun oneSlideMustStillPlay() {
        val doc = deck(SlideSpec(id = "a"), SlideSpec(id = "b"), SlideSpec(id = "off", skipped = true))
        assertFalse(DeckSlidesEdits.canDeleteSlides(doc, listOf("a", "b")))
        assertFalse(DeckSlidesEdits.canDeleteSlides(doc, listOf("a", "b", "off")))
        assertTrue(DeckSlidesEdits.canDeleteSlides(doc, listOf("a", "off")))
        assertFalse(DeckSlidesEdits.canDeleteSlides(doc, emptyList()))
        assertFalse(DeckSlidesEdits.canDeleteSlides(doc, listOf("a", "gone")))
        assertFalse(DeckSlidesEdits.canSkipSlides(doc, listOf("a", "b")))
        assertTrue(DeckSlidesEdits.canSkipSlides(doc, listOf("a")))
        assertFailsWith<IllegalArgumentException> { DeckSlidesEdits.deleteSlides(doc, listOf("a", "b")) }
        assertFailsWith<IllegalArgumentException> { DeckSlidesEdits.setSkipped(doc, listOf("a", "b"), true) }
    }

    @Test
    fun skippingSetsAllOfThem() {
        val after = DeckSlidesEdits.setSkipped(plain("a", "b", "c"), listOf("c", "a"), true)
        assertEquals(listOf(true, false, true), after.slides.map { it.skipped })
        assertEquals(plain("a", "b", "c"), DeckSlidesEdits.setSkipped(after, listOf("a", "c"), false))
    }

    @Test
    fun movingByOneKeepsTheSlidesBetweenThem() {
        val doc = plain("a", "b", "c", "e", "f")
        assertEquals(listOf("b", "c", "a", "f", "e"), DeckSlidesEdits.moveSlidesBy(doc, listOf("c", "b", "f"), -1)?.ids())
        assertEquals(listOf("a", "e", "b", "c", "f"), DeckSlidesEdits.moveSlidesBy(doc, listOf("b", "c"), 1)?.ids())
        assertNull(DeckSlidesEdits.moveSlidesBy(doc, listOf("a", "c"), -1), "the first slide cannot go up")
        assertNull(DeckSlidesEdits.moveSlidesBy(doc, listOf("b", "f"), 1), "the last slide cannot go down")
    }

    @Test
    fun aMoveCrossesSkippedSlides() {
        val doc = deck(SlideSpec(id = "a"), SlideSpec(id = "off", skipped = true), SlideSpec(id = "b"), SlideSpec(id = "c"))
        assertEquals(listOf("b", "c", "a", "off"), DeckSlidesEdits.moveSlidesBy(doc, listOf("b", "c"), -1)?.ids())
    }

    @Test
    fun movingNextToASlideBringsThemTogetherInDeckOrder() {
        val doc = plain("a", "b", "c", "e", "f")
        assertEquals(listOf("b", "e", "a", "c", "f"), DeckSlidesEdits.moveSlidesNextTo(doc, listOf("c", "a"), "e", after = true).ids())
        assertEquals(listOf("c", "f", "a", "b", "e"), DeckSlidesEdits.moveSlidesNextTo(doc, listOf("f", "c"), "a", after = false).ids())
        assertEquals(doc, DeckSlidesEdits.moveSlidesNextTo(doc, listOf("a", "b"), "b", after = true))
    }

    /** A hub, the slides `one` and `two` of its section, and the return slide that the last one zooms out to. */
    private val section = deck(
        SlideSpec(id = "hub", nodes = listOf(zoom("one"))),
        SlideSpec(id = "one"),
        SlideSpec(id = "two", transition = TransitionSpec(type = TransitionType.Zoom, direction = "out", via = "z")),
        SlideSpec(id = "back", reprise = "hub"),
        SlideSpec(id = "end"),
    )

    @Test
    fun theZoomOutOfASectionStaysOnItsLastSlide() {
        val zoomOut = section.slides[2].transition
        val skipped = DeckSlidesEdits.setSkipped(section, listOf("two", "end"), true)
        assertEquals(zoomOut, skipped.slides.single { it.id == "one" }.transition)
        assertEquals(section, DeckSlidesEdits.setSkipped(skipped, listOf("two", "end"), false))

        val deleted = DeckSlidesEdits.deleteSlides(section, listOf("two", "end")).first
        assertEquals(zoomOut, deleted.slides.single { it.id == "one" }.transition)
    }

    @Test
    fun aWholeSectionMovesAsItIs() {
        val moved = DeckSlidesEdits.moveSlidesNextTo(section, listOf("hub", "one", "two", "back"), "end", after = true)
        assertEquals(listOf("end", "hub", "one", "two", "back"), moved.ids())
        assertEquals(section.slides.toSet(), moved.slides.toSet())
    }
}

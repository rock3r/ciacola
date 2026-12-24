package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * After a deck check, each edit checks only the slide on stage. A finding that the edit made out of date
 * leaves the list then, also when it is listed on another slide.
 */
class OutdatedIssuesLeaveTheListTest {

    private fun slide(id: String, font: String? = null) = SlideSpec(
        id = id,
        nodes = listOf(
            NodeSpec(
                id = "$id-caption",
                frame = FrameSpec(x = 200.0, y = 200.0, w = 800.0),
                text = TextPayload(value = RichTextValue.Plain("Caption"), style = "caption", font = font),
            ),
        ),
    )

    /** A slide with text that cannot travel to the same text on the next slide, because its container distorts it. */
    private fun distortedSlide(id: String) = SlideSpec(
        id = id,
        nodes = listOf(
            NodeSpec(
                id = "$id-group",
                frame = FrameSpec(200.0, 200.0, 300.0, 160.0),
                scale = ScaleValue.NonUniform(2.0, 1.0),
                stack = ContainerPayload(
                    children = listOf(
                        NodeSpec(
                            id = "shared",
                            frame = FrameSpec(40.0, 40.0, 120.0, 60.0),
                            rotation = 30.0,
                            text = TextPayload(value = RichTextValue.Plain("Turned"), size = 32.0),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun deck(slides: List<SlideSpec>, captionFont: String = "Inter") = DeckDocument(
        id = "outdated-issues",
        defaultTheme = "dark",
        fonts = listOf(DeckFontDeclaration(family = "Inter", system = true)),
        themes = mapOf(
            "dark" to DeckThemeSpec(preset = "stageDark", typography = mapOf("caption" to TextStyleOverride(font = captionFont))),
        ),
        slides = slides,
    )

    /** The issues with [code] after a check of [before], and after [after] replaced it and one slide was checked. */
    private fun issues(code: String, before: DeckDocument, after: DeckDocument, checkedSlide: Int) = runBlocking {
        val controller = DocumentDeckLintController(DeckDocumentStore(before, initialLoad = DeckLoadState.Loaded))
        try {
            controller.startFullDeckAudit(scope = this, themeNames = listOf("dark")).join()
            val first = controller.allIssues.filter { it.code == code }
            controller.store.edit("Edit") { after }
            controller.lintSlideNow(slideIndex = checkedSlide, themeNames = listOf("dark"))
            first to controller.allIssues.filter { it.code == code }
        } finally {
            controller.close()
        }
    }

    @Test
    fun `a fixed theme font leaves the list when another slide than the first is checked`() {
        val slides = listOf(slide("one"), slide("two"))
        val (before, after) = issues("UNKNOWN_FONT", deck(slides, captionFont = "Missing Font"), deck(slides), checkedSlide = 1)
        assertEquals(listOf(0), before.map { it.slideIndex }, "the deck check lists it on the first slide")
        assertEquals(emptyList(), after)
    }

    @Test
    fun `the issues of a deleted slide leave the list`() {
        val one = slide("one")
        val gone = slide("gone", font = "Missing Font")
        val last = slide("last")
        val (before, after) = issues("UNKNOWN_FONT", deck(listOf(one, gone, last)), deck(listOf(one, last)), checkedSlide = 0)
        assertEquals(listOf("gone"), before.map { it.slideId })
        assertEquals(emptyList(), after)
    }

    @Test
    fun `an issue about two slides leaves the list when another slide comes between them`() {
        val from = distortedSlide("from")
        val to = distortedSlide("to")
        val other = slide("other")
        val (before, after) = issues(
            "CROSS_SLIDE_SHEARED_TRANSFORM",
            deck(listOf(from, to, other)),
            deck(listOf(from, other, to)),
            checkedSlide = 2,
        )
        assertTrue(before.any { it.detail.startsWith("from->to/") }, "got: $before")
        assertEquals(emptyList(), after)
    }

    @Test
    fun `the issue of the last slide follows a slide added after it or deleted`() {
        val one = slide("one")
        val leaving = slide("leaving").copy(transition = TransitionSpec(type = TransitionType.Dissolve))
        val new = slide("new")
        val code = "TRANSITION_ON_LAST_SLIDE"

        val (before, after) = issues(code, deck(listOf(one, leaving)), deck(listOf(one, leaving, new)), checkedSlide = 2)
        assertEquals(listOf("leaving"), before.map { it.slideId })
        assertEquals(emptyList(), after, "the slide is no longer the last one")

        val (none, listed) = issues(code, deck(listOf(one, leaving, new)), deck(listOf(one, leaving)), checkedSlide = 0)
        assertEquals(emptyList(), none)
        assertEquals(listOf("leaving"), listed.map { it.slideId }, "the slide is the last one again")
    }

    @Test
    fun `a finding that only a check of its own slide makes stays when another slide is checked`() {
        val connected = SlideSpec(
            id = "connected",
            nodes = listOf(NodeSpec(id = "arrow", connector = ConnectorPayload(from = "a", to = "b", style = "zigzag"))),
        )
        val document = deck(listOf(slide("one"), connected))
        val (before, after) = issues("CONNECTOR_UNKNOWN_NAME", document, document.copy(title = "New title"), checkedSlide = 0)
        assertEquals(listOf("connected"), before.map { it.slideId })
        assertEquals(before, after)
    }
}

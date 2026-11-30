package dev.sebastiano.ciacola.studio

import dev.bnorm.storyboard.easel.overview.OverviewSlideSearchText
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import kotlin.test.Test
import kotlin.test.assertEquals

class OverviewSlideSearchTextTest {
    private fun text(id: String, value: String) = NodeSpec(id = id, text = TextPayload(value = RichTextValue.Plain(value)))

    @Test
    fun searchTextHoldsNestedSlideTextAndEveryBeatsNotes() {
        val slide = SlideSpec(
            id = "s1",
            title = "Title only",
            beats = listOf(BeatSpec(notes = "Open with the promise"), BeatSpec(), BeatSpec(notes = "  "), BeatSpec(notes = "Then the demo")),
            nodes = listOf(
                text("headline", "TAKE ADVANTAGE\nOF COMPOSE!"),
                NodeSpec(
                    id = "group",
                    column = ContainerPayload(
                        children = listOf(
                            NodeSpec(
                                id = "runs",
                                text = TextPayload(value = RichTextValue.Runs(listOf(TextRun("Jewel "), TextRun("everywhere")))),
                            ),
                            NodeSpec(id = "empty", text = TextPayload(value = RichTextValue.Plain(" "))),
                        ),
                    ),
                ),
            ),
        )

        assertEquals(
            listOf(
                OverviewSlideSearchText(
                    body = "TAKE ADVANTAGE\nOF COMPOSE! Jewel everywhere",
                    notes = "Open with the promise Then the demo",
                ),
                OverviewSlideSearchText(body = "", notes = ""),
            ),
            buildOverviewSlideSearchTexts(listOf(slide, SlideSpec(id = "blank"))),
        )
    }
}

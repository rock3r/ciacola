package dev.sebastiano.ciacola.studio

import dev.bnorm.storyboard.easel.overview.OverviewSlideSearchText
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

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

    @Test
    fun searchTextHoldsWhatALaterBuildChangesATextTo() {
        fun changeText(beat: Int, value: String) =
            Build.Change(beat = beat, set = buildJsonObject { putJsonObject("text") { put("value", value) } })
        val restyle = Build.Change(beat = 3, set = buildJsonObject { putJsonObject("text") { put("size", 80.0) } })
        val nested = text("nested", "Before").copy(builds = listOf(changeText(1, "After")))
        val slide = SlideSpec(
            id = "s1",
            beats = List(4) { BeatSpec() },
            nodes = listOf(
                text("headline", "One phone").copy(builds = listOf(changeText(1, "Two tablets"), changeText(2, "Three watches"), restyle)),
                NodeSpec(id = "group", column = ContainerPayload(children = listOf(nested))),
            ),
        )

        assertEquals("One phone Two tablets Three watches Before After", buildOverviewSlideSearchTexts(listOf(slide)).single().body)
    }
}

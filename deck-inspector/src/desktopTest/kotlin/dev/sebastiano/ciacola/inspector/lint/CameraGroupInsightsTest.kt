package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The Insights that measure a slide look at what a moved or scaled group draws on it. */
class CameraGroupInsightsTest {

    private fun text(id: String, frame: FrameSpec, words: Int) = NodeSpec(
        id = id,
        frame = frame,
        text = TextPayload(value = RichTextValue.Plain(List(words) { "word" }.joinToString(" ")), size = 40.0, color = "foreground"),
    )

    private fun group(vararg children: NodeSpec) = NodeSpec(
        id = "group",
        frame = FrameSpec(0.0, 0.0, 1920.0, 1080.0),
        origin = Vec2(0.0, 0.0),
        stack = ContainerPayload(children = children.toList()),
    )

    private fun findings(code: String, slides: List<SlideSpec>): List<DocumentLintIssue> = runBlocking {
        val deck = DeckDocument(
            id = "camera-group",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = slides,
        )
        DocumentDeckLintEngine().use { it.lintFullDeck(deck).issues }.filter { it.code == code }
    }

    @Test
    fun `text that a group moved off the slide does not count as text on it`() {
        fun density(secondPanelX: Double, vararg moves: Build): Int {
            val panels = group(
                text("first", FrameSpec(200.0, 200.0, 700.0, 600.0), words = 40),
                text("second", FrameSpec(secondPanelX, 200.0, 700.0, 600.0), words = 40),
            ).copy(builds = moves.toList())
            return findings(StructuralInsightRules.STAGE_DENSITY, listOf(SlideSpec(id = "s", beats = List(2) { BeatSpec() }, nodes = listOf(panels)))).size
        }
        // On step 2 the group moves one slide to the left, which takes the first panel away and shows the second.
        val move = Build.Change(
            beat = 1,
            set = buildJsonObject {
                putJsonObject("offset") {
                    put("x", -1920.0)
                    put("y", 0.0)
                }
            },
        )
        assertEquals(0, density(2120.0, move), "each step shows 40 words")
        assertEquals(1, density(1000.0), "the slide shows both panels")
    }

    @Test
    fun `left edges are compared where a scaled group draws them`() {
        fun jitter(vararg titles: Pair<Double, Double>): Int = findings(
            StructuralInsightRules.MARGIN_JITTER,
            titles.mapIndexed { i, (x, scale) ->
                val title = text("t$i", FrameSpec(x, 110.0, 520.0, 90.0), words = 1)
                SlideSpec(id = "s$i", nodes = listOf(group(title).copy(scale = ScaleValue.Uniform(scale))))
            },
        ).size
        // All three are drawn at x 144.
        assertEquals(0, jitter(144.0 to 1.0, 150.0 to 0.96, 160.0 to 0.9))
        // Drawn at x 150, 144 and 135.
        assertEquals(1, jitter(150.0 to 1.0, 150.0 to 0.96, 150.0 to 0.9))
    }
}

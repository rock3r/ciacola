package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class FontAxisStepLintTest {

    @Test
    fun `font axes that only a change sets are reported on its build step`() = runBlocking {
        val change = Build.Change(
            beat = 2,
            set = buildJsonObject { putJsonObject("text") { putJsonObject("axes") { put("wdth", 80) } } },
        )
        val text = NodeSpec(id = "words", text = TextPayload(value = RichTextValue.Plain("Words")), builds = listOf(change))
        val deck = DeckDocument(id = "d", slides = listOf(SlideSpec(id = "s", beats = List(3) { BeatSpec() }, nodes = listOf(text))))

        val issue = DocumentDeckLintEngine().use { it.lintSingleSlide(deck, 0, includeStructuralInsights = false) }.issues
            .single { it.code == "FONT_AXES_IGNORED" }
        assertEquals("words" to 2, issue.nodeId to issue.beatIndex)
    }
}

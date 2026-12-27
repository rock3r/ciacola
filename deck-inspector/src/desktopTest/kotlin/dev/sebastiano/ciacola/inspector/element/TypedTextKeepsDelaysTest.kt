package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals

/** Typing in the inspector's Text field keeps the delays set by hand on the pieces that the author did not touch. */
class TypedTextKeepsDelaysTest {
    private fun delaysAfterTyping(text: String, by: DeliveryBy, delays: Map<String, Int>, vararg typed: String): Pair<Map<String, Int>, List<String>> {
        val enter = Build.Enter(beat = 0, effect = "fade", by = by, stagger = Stagger(manual = delays))
        val document = DeckDocument(
            format = 1,
            id = "typed-text-delays",
            title = "Typed text",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(NodeSpec(id = "t", text = TextPayload(value = RichTextValue.Plain(text)), builds = listOf(enter))),
                ),
            ),
        )
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode("t")
        typed.forEach { controller.applyWholeTextReplacement(it, live = true) }
        controller.commitLiveTextEdit()
        val node = store.document.slides.single().nodes.single()
        assertEquals(typed.last(), node.text?.value?.plainText)
        return (node.builds.single() as Build.Enter).stagger?.manual.orEmpty() to controller.remapNotices.map { it.oldAddress }
    }

    @Test
    fun `a word added at the end keeps the delays of repeated letters`() {
        val delays = mapOf("l#0" to 40, "l#2" to 90, "o#1" to 60)
        val (kept, lost) = delaysAfterTyping("Hello world", DeliveryBy.Character, delays, "Hello world ", "Hello world all")
        assertEquals(delays, kept)
        assertEquals(emptyList(), lost)
    }

    @Test
    fun `a repeated word before the edit keeps its delay and one after it gets its new number`() {
        val delays = mapOf("go#0" to 40, "go#1" to 90)
        val (kept, lost) = delaysAfterTyping("go now go", DeliveryBy.Word, delays, "go go now go")
        assertEquals(mapOf("go#0" to 40, "go#2" to 90), kept)
        assertEquals(emptyList(), lost)
    }

    @Test
    fun `an edit at both ends keeps the unique word between and drops the repeated one`() {
        val delays = mapOf("one#0" to 10, "keep#0" to 40, "go#0" to 60)
        val (kept, lost) = delaysAfterTyping("one go keep go two", DeliveryBy.Word, delays, "1 go keep go 2")
        assertEquals(mapOf("keep#0" to 40), kept)
        assertEquals(listOf("one#0", "go#0"), lost)
    }
}

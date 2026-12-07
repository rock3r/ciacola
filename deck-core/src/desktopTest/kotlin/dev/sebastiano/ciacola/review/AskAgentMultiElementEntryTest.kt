package dev.sebastiano.ciacola.review

import kotlin.test.Test
import kotlin.test.assertEquals

/** The "Ask Agent…" row and the caption for a request about several elements. */
class AskAgentMultiElementEntryTest {

    private class Recorder : ReviewAgentRequester {
        val calls = mutableListOf<String>()

        override fun askAbout(nodeId: String?): Boolean {
            calls += "one:$nodeId"
            return true
        }

        override fun askAboutElements(nodeIds: List<String>): Boolean {
            calls += "many:" + nodeIds.joinToString(",")
            return true
        }
    }

    @Test
    fun severalIdsAskAboutAllOfThemAndOneOrNoneStaysSingle() {
        val recorder = Recorder()
        askAgentContextMenuEntry(recorder, listOf("a", "b", "c"))!!.onClick()
        askAgentContextMenuEntry(recorder, listOf("a"))!!.onClick()
        askAgentContextMenuEntry(recorder, emptyList<String>())!!.onClick()
        assertEquals(listOf("many:a,b,c", "one:a", "one:null"), recorder.calls)
    }

    @Test
    fun aRequesterThatKnowsOneTargetAsksAboutThePrimary() {
        val asked = mutableListOf<String?>()
        val oneTarget = ReviewAgentRequester { asked += it; true }
        oneTarget.askAboutElements(listOf("a", "b"))
        assertEquals(listOf<String?>("a"), asked)
    }

    @Test
    fun theCaptionNamesTwoElementsAndCountsTheRest() {
        fun hit(label: String, id: String? = null) = ReviewTargetHit(kind = "Text", label = label, nodeId = id)
        assertEquals("3 elements: Title, Subtitle, +1", multiTargetCaption(listOf(hit("Title"), hit("Subtitle"), hit("Footer"))))
        assertEquals("2 elements: Title, Subtitle", multiTargetCaption(listOf(hit("Title"), hit("Subtitle"))))
        // A blank label falls back to the node id; a long one is cut.
        assertEquals("", multiTargetNames(emptyList()))
        assertEquals("s1:x, A very long element nam…", multiTargetNames(listOf(hit(" ", "s1:x"), hit("A very long element name indeed"))))
    }

    @Test
    fun anElementDeckPathNamesTheSlideAndTheNode() {
        assertEquals("""slides[id="s1"].nodes[id="s1:title"]""", elementDeckPath("s1", "s1:title"))
        assertEquals("""slides[id="?"].nodes[id="n"]""", elementDeckPath(null, "n"))
    }
}

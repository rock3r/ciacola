package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** An automatic connector whose two ends are one element draws a line across it. The check warns once. */
class ConnectorSelfLintTest {

    private fun joinTo(beat: Int, target: String) =
        Build.Change(beat = beat, set = buildJsonObject { put("connector", buildJsonObject { put("to", target) }) })

    private fun box(id: String) =
        NodeSpec(id = id, frame = FrameSpec(0.0, 0.0, 100.0, 100.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private fun link(connector: ConnectorPayload, vararg builds: Build) =
        NodeSpec(id = "link", connector = connector, builds = builds.toList())

    /** What the check says about [link] on a slide with four beats. */
    private fun warnings(link: NodeSpec, edit: (SlideSpec) -> SlideSpec = { it }): List<String> {
        val slide = edit(SlideSpec(id = "s", beats = List(4) { BeatSpec() }, nodes = listOf(box("a"), box("b"), link)))
        val document = DeckDocument(format = CURRENT_DECK_FORMAT_VERSION, id = "d", slides = listOf(SlideSpec(id = "first"), slide))
        return DeckDocumentCodec.validate(document).filter { it.code == "CONNECTOR_JOINS_ITSELF" }.map {
            assertEquals(IssueSeverity.LintWarning, it.severity)
            assertEquals(listOf("s/link", "link"), listOf(it.address, it.nodeId))
            "${it.message} [${it.beat}]"
        }
    }

    private fun joins(id: String, beat: Int) =
        listOf("Connector 'link' joins '$id' to itself on beat $beat, so its line crosses that element. [$beat]")

    private val apart = ConnectorPayload(from = "a", to = "b")
    private val same = ConnectorPayload(from = "a", to = "a")

    @Test
    fun `a connector that joins an element to itself is reported once`() {
        assertEquals(joins("a", 0), warnings(link(same)))
        assertEquals(joins("a", 0), warnings(link(same.copy(fromAnchor = "auto", toAnchor = "Auto"))))
    }

    @Test
    fun `a later step that moves an end to the other one is reported on that step`() {
        assertEquals(joins("a", 2), warnings(link(apart, joinTo(2, "a"))))
        assertEquals(joins("a", 1), warnings(link(apart, joinTo(1, "a"), joinTo(2, "b"), joinTo(3, "a"))))
    }

    @Test
    fun `only the steps that show the connector count`() {
        val enters = Build.Enter(beat = 2, effect = "dissolve")
        assertEquals(joins("a", 2), warnings(link(same, enters)))
        assertEquals(emptyList(), warnings(link(same, enters, joinTo(1, "b"))))
        assertEquals(emptyList(), warnings(link(same)) { it.copy(skipped = true) })
    }

    @Test
    fun `other connectors give no warning`() {
        assertEquals(emptyList(), warnings(link(apart)))
        assertEquals(emptyList(), warnings(link(apart, joinTo(2, "a").copy(set = buildJsonObject { put("opacity", 0.5) }))))
        // With a chosen side, the line can be a loop on purpose.
        assertEquals(emptyList(), warnings(link(same.copy(fromAnchor = "right", toAnchor = "top", style = "curvedArrow"))))
        // A missing element has its own error.
        assertEquals(emptyList(), warnings(link(ConnectorPayload(from = "ghost", to = "ghost"))))
    }
}

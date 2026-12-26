package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A connector keeps its line after the element at one end has left. The check warns once for each end. */
class ConnectorEndLeftLintTest {

    private fun enter(beat: Int) = Build.Enter(beat = beat, effect = "dissolve", durationMs = 300)
    private fun exit(beat: Int) = Build.Exit(beat = beat, effect = "dissolve", durationMs = 300)
    private fun joinTo(beat: Int, target: String) =
        Build.Change(beat = beat, set = buildJsonObject { put("connector", buildJsonObject { put("to", target) }) })

    private fun box(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 100.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun link(vararg builds: Build) =
        NodeSpec(id = "link", connector = ConnectorPayload(from = "a", to = "b"), builds = builds.toList())

    private fun group(
        child: NodeSpec,
        vararg builds: Build,
        id: String = "group",
        kind: NodeKind = NodeKind.Stack,
        sibling: NodeSpec? = null,
    ): NodeSpec {
        val payload = ContainerPayload(children = listOfNotNull(child, sibling))
        return NodeSpec(
            id = id,
            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
            stack = payload.takeIf { kind == NodeKind.Stack },
            row = payload.takeIf { kind == NodeKind.Row },
            column = payload.takeIf { kind == NodeKind.Column },
            builds = builds.toList(),
        )
    }

    /** All that is reported on a slide with four beats. */
    private fun issues(vararg nodes: NodeSpec, edit: (SlideSpec) -> SlideSpec = { it }): List<DocumentIssue> {
        val slide = SlideSpec(id = "s", beats = List(4) { BeatSpec() }, nodes = nodes.toList())
        return DeckDocumentCodec.validate(
            DeckDocument(format = CURRENT_DECK_FORMAT_VERSION, id = "d", slides = listOf(SlideSpec(id = "first"), edit(slide))),
        )
    }

    /** What the check says there: the connector, the end, the element and the beat. */
    private fun warnings(vararg nodes: NodeSpec, edit: (SlideSpec) -> SlideSpec = { it }): List<String> =
        issues(*nodes, edit = edit).filter { it.code == "CONNECTOR_END_LEFT" }.map {
            assertEquals(IssueSeverity.LintWarning, it.severity)
            assertEquals(listOf("s/link", "link"), listOf(it.address, it.nodeId))
            "${it.message} [${it.beat}]"
        }

    private fun startsAt(id: String, beat: Int) = "Connector 'link' starts at '$id', which is no longer on the slide on beat $beat. [$beat]"
    private fun endsAt(id: String, beat: Int) = "Connector 'link' ends at '$id', which is no longer on the slide on beat $beat. [$beat]"

    @Test
    fun `each end whose element left is reported once on the first beat without it`() {
        assertEquals(listOf(endsAt("b", 1)), warnings(box("a"), box("b", exit(1)), link()))
        assertEquals(listOf(startsAt("a", 2)), warnings(box("a", exit(2)), box("b"), link()))
        assertEquals(listOf(startsAt("a", 3), endsAt("b", 1)), warnings(box("a", exit(3)), box("b", exit(1)), link()))
        assertEquals(listOf(endsAt("b", 0)), warnings(box("a"), box("b", exit(0)), link()), "it leaves as the slide starts")
    }

    @Test
    fun `an end that a later step joins to a missing element is reported on that step`() {
        val dangling = issues(box("a"), box("b"), link(joinTo(1, "ghost"), joinTo(2, "b"))).filter { it.code.startsWith("DANGLING_") }
        assertEquals(listOf(Triple("DANGLING_CONNECTOR_TO", "s/link", 1)), dangling.map { Triple(it.code, it.address, it.beat) })
        assertTrue("'ghost'" in dangling.single().message, dangling.single().message)
    }

    @Test
    fun `an element leaves with any container around it`() {
        for (kind in listOf(NodeKind.Stack, NodeKind.Row, NodeKind.Column)) {
            assertEquals(listOf(endsAt("b", 2)), warnings(box("a"), group(box("b"), exit(2), kind = kind), link()), "$kind")
        }
        assertEquals(listOf(endsAt("b", 2)), warnings(box("a"), group(group(box("b"), id = "inner"), exit(2)), link()))
    }

    @Test
    fun `an element that comes back is reported while it is away`() {
        assertEquals(listOf(endsAt("b", 1)), warnings(box("a"), box("b", exit(1), enter(3)), link()))
        assertEquals(listOf(endsAt("b", 3)), warnings(box("a"), box("b", exit(1), enter(2), exit(3)), link(enter(2))))
        assertEquals(emptyList(), warnings(box("a"), box("b", exit(1), enter(2)), link(enter(2))), "the line comes with it")
    }

    @Test
    fun `the first beat that counts is one that shows the connector`() {
        assertEquals(listOf(endsAt("b", 3)), warnings(box("a"), box("b", exit(1)), link(enter(3))))
        assertEquals(listOf(endsAt("b", 2)), warnings(box("a"), box("b", exit(1)), group(link(), enter(2))))
    }

    @Test
    fun `a build that joins the connector to another element counts`() {
        assertEquals(listOf(endsAt("c", 2)), warnings(box("a"), box("b"), box("c", exit(1)), link(joinTo(2, "c"))))
        assertEquals(emptyList(), warnings(box("a"), box("b", exit(1)), box("c"), link(joinTo(1, "c"))), "it lets go in time")
    }

    @Test
    fun `an element that has yet to enter is not reported`() {
        assertEquals(emptyList(), warnings(box("a"), box("b", enter(2)), link()))
        assertEquals(emptyList(), warnings(box("a"), group(box("b"), enter(2)), link()))
        // The group was there before, but without the element.
        assertEquals(emptyList(), warnings(box("a"), group(box("b", enter(3)), exit(1), enter(3)), link()))
    }

    @Test
    fun `a connector that does not show is not reported`() {
        val left = box("b", exit(2))
        assertEquals(emptyList(), warnings(box("a"), left, link(exit(2))), "it leaves together with the element")
        assertEquals(emptyList(), warnings(box("a"), left, link(exit(1))), "it left before")
        assertEquals(emptyList(), warnings(box("a"), left, group(link(), exit(2))), "its container left")
        val faded = Build.Change(beat = 2, set = buildJsonObject { put("opacity", 0.0) })
        assertEquals(emptyList(), warnings(box("a"), left, link(faded)), "it is transparent")
        assertEquals(emptyList(), warnings(box("a"), left, group(link(), faded)), "its container is transparent")
        val loupe = NodeSpec(id = "loupe", loupe = LoupePayload(target = "c", children = listOf(box("c"), link())), builds = listOf(faded))
        assertEquals(emptyList(), warnings(box("a"), left, loupe), "the loupe around it is transparent")
    }

    @Test
    fun `a loupe that leaves does not take the element in it away`() {
        val loupe = NodeSpec(id = "loupe", loupe = LoupePayload(target = "a", children = listOf(box("b"))), builds = listOf(exit(1)))
        assertEquals(emptyList(), warnings(box("a"), loupe, link()))
    }

    @Test
    fun `a change that does not decode is reported as such and gives no warning`() {
        val broken = Build.Change(beat = 1, set = buildJsonObject { put("opacity", "half") })
        val left = box("b", exit(1))
        fun codes(vararg nodes: NodeSpec) = runCatching { issues(*nodes).map { it.code } }.getOrElse { listOf("throws ${it::class.simpleName}") }
        assertEquals(
            mapOf(
                "on the connector" to listOf("SET_INVALID_PATCH"),
                "on its container" to listOf("SET_INVALID_PATCH"),
                "on another element in its container" to listOf("SET_INVALID_PATCH"),
            ),
            mapOf(
                "on the connector" to codes(box("a"), left, link(broken)),
                "on its container" to codes(box("a"), left, group(link(), broken)),
                "on another element in its container" to codes(box("a"), left, group(link(), sibling = box("c", broken))),
            ),
        )
    }

    @Test
    fun `a slide that does not play its builds is not reported`() {
        val nodes = arrayOf(box("a"), box("b", exit(1)), link())
        assertEquals(emptyList(), warnings(*nodes) { it.copy(skipped = true) })
        assertEquals(emptyList(), warnings(*nodes) { it.copy(reprise = "first") })
    }
}

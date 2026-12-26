package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals

/** A lens stays at the place of its target while the target is off the slide. The check warns once for each loupe. */
class LoupeTargetPresenceLintTest {

    private fun enter(beat: Int) = Build.Enter(beat = beat, effect = "dissolve", durationMs = 300)
    private fun exit(beat: Int) = Build.Exit(beat = beat, effect = "dissolve", durationMs = 300)
    private fun set(beat: Int, key: String, value: String) =
        Build.Change(beat = beat, set = buildJsonObject { put("loupe", buildJsonObject { put(key, value) }) })
    private fun opacity(beat: Int, value: Double) = Build.Change(beat = beat, set = buildJsonObject { put("opacity", value) })

    private fun box(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 100.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun group(child: NodeSpec, vararg builds: Build, id: String = "group", kind: NodeKind = NodeKind.Stack): NodeSpec {
        val payload = ContainerPayload(children = listOf(child))
        return NodeSpec(
            id = id,
            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
            stack = payload.takeIf { kind == NodeKind.Stack },
            row = payload.takeIf { kind == NodeKind.Row },
            column = payload.takeIf { kind == NodeKind.Column },
            builds = builds.toList(),
        )
    }

    private fun lens(
        vararg children: NodeSpec,
        builds: List<Build> = emptyList(),
        mode: String = "callout",
        anchor: Vec2? = null,
        id: String = "lens",
        target: String = "a",
    ) = NodeSpec(
        id = id,
        loupe = LoupePayload(target = target, mode = mode, anchor = anchor, children = children.toList()),
        builds = builds,
    )

    /** All that is reported on a slide with four beats. */
    private fun issues(node: NodeSpec, edit: (SlideSpec) -> SlideSpec = { it }): List<DocumentIssue> {
        val slide = SlideSpec(id = "s", beats = List(4) { BeatSpec() }, nodes = listOf(node))
        return DeckDocumentCodec.validate(
            DeckDocument(format = CURRENT_DECK_FORMAT_VERSION, id = "d", slides = listOf(SlideSpec(id = "first"), edit(slide))),
        )
    }

    private fun warnings(node: NodeSpec, edit: (SlideSpec) -> SlideSpec = { it }): List<String> =
        issues(node, edit).filter { it.code == "LOUPE_TARGET_NOT_ON_SLIDE" }.map {
            assertEquals(IssueSeverity.LintWarning, it.severity)
            assertEquals("s/${it.nodeId}", it.address)
            "${it.message} [${it.beat}]"
        }

    private fun absent(beat: Int, target: String = "a", lens: String = "lens") =
        "Loupe '$lens' magnifies '$target', which is not on the slide on beat $beat. [$beat]"

    @Test
    fun `a target that leaves before the lens is reported once on the first beat without it`() {
        for (mode in listOf("callout", "glass")) {
            assertEquals(listOf(absent(2)), warnings(lens(box("a", exit(2)), mode = mode)), mode)
            assertEquals(listOf(absent(1)), warnings(lens(box("a", exit(1)), builds = listOf(exit(3)), mode = mode)), mode)
        }
    }

    @Test
    fun `a target that enters after the lens is reported`() {
        assertEquals(listOf(absent(0)), warnings(lens(box("a", enter(2)))))
        assertEquals(listOf(absent(1)), warnings(lens(box("a", enter(2)), builds = listOf(enter(1)))))
    }

    @Test
    fun `a lens that comes and goes with its target is not reported`() {
        assertEquals(emptyList(), warnings(lens(box("a", enter(1)), builds = listOf(enter(1)))))
        assertEquals(emptyList(), warnings(lens(box("a", exit(2)), builds = listOf(exit(2)))))
        assertEquals(emptyList(), warnings(lens(box("a", enter(1), exit(3)), builds = listOf(enter(2), exit(3)))))
        assertEquals(emptyList(), warnings(lens(box("a"))))
    }

    @Test
    fun `a beat that does not show the lens does not count`() {
        assertEquals(listOf(absent(3)), warnings(lens(box("a", exit(1)), builds = listOf(enter(3)))))
        assertEquals(emptyList(), warnings(lens(box("a", exit(2)), builds = listOf(exit(1)))))
        assertEquals(emptyList(), warnings(lens(box("a", exit(2)), builds = listOf(opacity(2, 0.0)))), "it is transparent")
        assertEquals(emptyList(), warnings(group(lens(box("a", exit(2))), exit(2))), "its container left")
    }

    @Test
    fun `a target leaves with any container around it`() {
        for (kind in listOf(NodeKind.Stack, NodeKind.Row, NodeKind.Column)) {
            assertEquals(listOf(absent(2)), warnings(lens(group(box("a"), exit(2), kind = kind))), "$kind")
        }
        assertEquals(listOf(absent(2)), warnings(lens(group(group(box("a"), id = "inner"), exit(2)))))
    }

    @Test
    fun `another element in the loupe that leaves is not reported`() {
        assertEquals(emptyList(), warnings(lens(box("a"), box("b", exit(1)))))
    }

    @Test
    fun `a glass lens that an anchor places is not reported`() {
        val anchor = Vec2(10.0, 20.0)
        assertEquals(emptyList(), warnings(lens(box("a", exit(1)), mode = "glass", anchor = anchor)))
        assertEquals(listOf(absent(1)), warnings(lens(box("a", exit(1)), anchor = anchor)), "a callout ignores the anchor")
    }

    @Test
    fun `the target that a change sets counts`() {
        val toB = listOf<Build>(set(2, "target", "b"))
        assertEquals(listOf(absent(2, target = "b")), warnings(lens(box("a"), box("b", exit(1)), builds = toB)))
        assertEquals(emptyList(), warnings(lens(box("a", exit(2)), box("b"), builds = toB)), "it lets go in time")
    }

    @Test
    fun `the builds of a loupe do not take away what it holds`() {
        val inner = lens(box("a"), builds = listOf(exit(1)), id = "inner")
        assertEquals(emptyList(), warnings(lens(inner, id = "outer")), "the target is in another loupe")
        assertEquals(emptyList(), warnings(lens(inner, id = "outer", target = "inner")), "the target is another loupe")
        val both = lens(lens(box("a", exit(1)), id = "inner"), id = "outer")
        assertEquals(listOf(absent(1, lens = "outer"), absent(1, lens = "inner")), warnings(both))
    }

    @Test
    fun `a lens in a transparent loupe does not count`() {
        val inner = lens(box("a", exit(1)), id = "inner")
        fun outer(vararg builds: Build) = lens(box("b"), inner, id = "outer", target = "b", builds = builds.toList())
        assertEquals(listOf(absent(1, lens = "inner")), warnings(outer()))
        assertEquals(emptyList(), warnings(outer(opacity(1, 0.0))))
        assertEquals(listOf(absent(2, lens = "inner")), warnings(outer(opacity(1, 0.0), opacity(2, 1.0))), "the first beat that shows it")
        assertEquals(listOf(absent(1, lens = "inner")), warnings(outer(exit(1))), "without its lens, the outer loupe still shows what it holds")
    }

    @Test
    fun `a slide that does not play its builds is not reported`() {
        assertEquals(emptyList(), warnings(lens(box("a", exit(1)))) { it.copy(skipped = true) })
        assertEquals(emptyList(), warnings(lens(box("a", exit(1)))) { it.copy(reprise = "first") })
    }

    @Test
    fun `a change that does not decode is reported as such and gives no warning`() {
        val broken = Build.Change(beat = 1, set = buildJsonObject { put("opacity", "half") })
        assertEquals(listOf("SET_INVALID_PATCH"), issues(lens(box("a", exit(1)), builds = listOf(broken))).map { it.code })
    }
}

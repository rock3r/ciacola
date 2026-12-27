package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.document.warpSchedule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme

/**
 * With several timeline rows selected, a drag or resize of one bar applies the same delta to every
 * selected bar: the start moves only where it is a free offset (not on a click), the duration
 * changes on every bar, the delta is clamped for the whole group, and the gesture is one undo step.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineGroupBarEditTest {

    /**
     * Step 1 plays a (on click, 200 ms delay), b (with previous, 500 ms), c (after b, 300 ms),
     * d (with previous, 120 ms) and e (with previous, no delay).
     */
    private fun deck() = DeckDocument(
        id = "group-edit",
        title = "Group edit",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = List(2) { BeatSpec() },
                nodes = listOf(
                    node("a", Build.Enter(beat = 1, effect = "dissolve", durationMs = 400, delayMs = 200)),
                    node("b", Build.Enter(beat = 1, effect = "dissolve", durationMs = 400, delayMs = 500, id = "in")),
                    node("c", Build.Enter(beat = 1, effect = "dissolve", durationMs = 600, delayMs = 300, after = "b#in")),
                    node("d", Build.Enter(beat = 1, effect = "dissolve", durationMs = 300, delayMs = 120)),
                    node("e", Build.Enter(beat = 1, effect = "dissolve", durationMs = 250)),
                ),
            ),
        ),
    )

    private fun node(id: String, build: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 100.0),
        text = TextPayload(RichTextValue.Plain(id)),
        builds = listOf(build),
    )

    private fun controller() = DocumentTimelineController(store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded))

    private fun DocumentTimelineController.row(nodeId: String): String =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == nodeId }.trackId

    private fun DocumentTimelineController.bar(nodeId: String): TimelineBlockBar =
        snapshot.snapshot.tracks.flatMap { it.blocks }.single { it.trackId == row(nodeId) }

    private fun DocumentTimelineController.build(nodeId: String): Build =
        store.document.slides.single().nodes.single { it.id == nodeId }.builds.single()

    private fun DocumentTimelineController.select(vararg nodeIds: String) {
        val ordered = nodeIds.map { row(it) }
        selectRow(ordered.first())
        ordered.drop(1).forEach { toggleTrackInSelection(it, ordered) }
        assertEquals(ordered.toSet(), selectedTrackIds.toSet())
    }

    private fun DocumentTimelineController.group(edge: TimelineBarEdge, grabbed: String): TimelineGroupBarEdit =
        assertNotNull(groupBarEditFor(row(grabbed), edge))

    private fun DocumentTimelineController.starts(vararg nodeIds: String) = nodeIds.associateWith { bar(it).startMs }

    private fun DocumentTimelineController.ends(vararg nodeIds: String) =
        nodeIds.associateWith { bar(it).let { b -> b.startMs + b.durationMs } }

    @Test
    fun `a group move shifts with- and after-previous bars and leaves a click-started bar where it is`() {
        val c = controller()
        c.select("a", "b", "c")
        val before = c.starts("a", "b", "c", "d")

        assertTrue(c.group(TimelineBarEdge.Move, grabbed = "b").apply(c, 250))

        assertEquals(before.getValue("a"), c.bar("a").startMs, "on click: the start is the click's")
        assertEquals(before.getValue("b") + 250, c.bar("b").startMs)
        assertEquals(before.getValue("c") + 250, c.bar("c").startMs, "after b: moves with b, not twice")
        assertEquals(before.getValue("d"), c.bar("d").startMs, "not selected")
        assertEquals(200, c.build("a").delayMs)
        assertEquals(300, c.build("c").delayMs, "c follows b, so its own delay is unchanged")
    }

    @Test
    fun `a chained bar whose lead is not selected takes the delta on its own delay`() {
        val c = controller()
        c.select("a", "c")
        val before = c.starts("b", "c")

        c.group(TimelineBarEdge.Move, grabbed = "c").apply(c, 150)

        assertEquals(before.getValue("b"), c.bar("b").startMs)
        assertEquals(before.getValue("c") + 150, c.bar("c").startMs)
        assertEquals(450, c.build("c").delayMs)
    }

    @Test
    fun `a chained bar follows only its own lead, not another bar that ends at the same time`() {
        // p (on click) and q (with previous) both end at 400 ms; r starts 100 ms after p.
        val doc = deck().let { base ->
            base.copy(
                slides = listOf(
                    base.slides.single().copy(
                        nodes = listOf(
                            node("p", Build.Enter(beat = 1, effect = "dissolve", durationMs = 400)),
                            node("q", Build.Enter(beat = 1, effect = "dissolve", durationMs = 400)),
                            node("r", Build.Enter(beat = 1, effect = "dissolve", durationMs = 300, delayMs = 100, after = "p")),
                        ),
                    ),
                ),
            )
        }
        val c = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        assertEquals(c.bar("p").let { it.startMs + it.durationMs }, c.bar("q").let { it.startMs + it.durationMs })
        c.select("q", "r")
        val before = c.starts("p", "q", "r")

        assertTrue(c.group(TimelineBarEdge.Move, grabbed = "q").apply(c, 200))

        assertEquals(before.getValue("q") + 200, c.bar("q").startMs)
        assertEquals(before.getValue("r") + 200, c.bar("r").startMs, "r's lead p did not move, so r takes the delta itself")
        assertEquals(before.getValue("p"), c.bar("p").startMs)
        assertEquals(300, (c.build("r") as Build.Enter).delayMs)
    }

    @Test
    fun `a chained bar keeps the group delta when its lead moves only part of it`() {
        // p plays 0-500, then its second build u waits for p and for a (200-600), so u plays 600-900.
        // r starts 300 ms after p's last build (u): 1200-1400.
        val p = NodeSpec(
            id = "p",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 100.0),
            text = TextPayload(RichTextValue.Plain("p")),
            builds = listOf(
                Build.Enter(beat = 1, effect = "dissolve", durationMs = 500),
                Build.Emphasis(beat = 1, effect = "pulse", durationMs = 300, after = "a"),
            ),
        )
        val doc = deck().let { base ->
            base.copy(
                slides = listOf(
                    base.slides.single().copy(
                        nodes = listOf(
                            p,
                            node("a", Build.Enter(beat = 1, effect = "dissolve", durationMs = 400, delayMs = 200)),
                            node("r", Build.Enter(beat = 1, effect = "dissolve", durationMs = 200, delayMs = 300, after = "p")),
                        ),
                    ),
                ),
            )
        }
        val c = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        fun row(nodeId: String, buildIndex: Int = 0) = c.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == nodeId && it.buildIndex == buildIndex }.trackId
        fun start(nodeId: String, buildIndex: Int = 0) =
            c.snapshot.snapshot.tracks.flatMap { it.blocks }.single { it.trackId == row(nodeId, buildIndex) }.startMs
        val before = mapOf("a" to start("a"), "u" to start("p", 1), "r" to start("r"))
        assertEquals(600, before.getValue("u") - start("p"), "u waits for a, which ends after p")

        val ordered = listOf(row("a"), row("r"))
        c.selectRow(ordered.first())
        c.toggleTrackInSelection(ordered.last(), ordered)
        val group = assertNotNull(c.groupBarEditFor(row("a"), TimelineBarEdge.Move))

        // a moves 200 ms earlier; u now waits for p, so it moves only 100 ms; r still moves 200 ms.
        assertTrue(group.apply(c, -200))

        assertEquals(before.getValue("a") - 200, start("a"))
        assertEquals(before.getValue("u") - 100, start("p", 1))
        assertEquals(before.getValue("r") - 200, start("r"), "r takes the whole delta though its lead moved only part of it")
        assertEquals(200, (c.build("r") as Build.Enter).delayMs)
    }

    @Test
    fun `a text morph takes no part in a group resize and keeps its own lone resize`() {
        val morph = NodeSpec(
            id = "t",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
            text = TextPayload(RichTextValue.Plain("one two three")),
            builds = listOf(
                Build.Change(
                    beat = 1,
                    set = buildJsonObject { put("text", buildJsonObject { put("value", "one four three") }) },
                    durationMs = 500,
                ),
            ),
        )
        val doc = deck().let { base ->
            base.copy(slides = listOf(base.slides.single().copy(nodes = listOf(morph) + base.slides.single().nodes)))
        }
        val c = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        assertTrue(
            c.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .single { it.nodeId == "t" }.isTextMorph,
        )
        c.select("t", "d")
        val morphBefore = c.build("t")

        val group = c.group(TimelineBarEdge.End, grabbed = "d")
        assertEquals(listOf(c.row("d")), group.members.map { it.trackId })
        assertTrue(group.apply(c, 100))
        assertEquals(400, (c.build("d") as Build.Enter).durationMs)
        assertEquals(morphBefore, c.build("t"))

        // Grabbing the morph itself falls back to the lone resize of that bar.
        assertNull(c.groupBarEditFor(c.row("t"), TimelineBarEdge.End))
    }

    @Test
    fun `spring-timed and duration-spaced chart bars move with the group but take no part in its resize`() {
        val spring = node("s", Build.Enter(beat = 1, effect = "dissolve", durationMs = 400, curve = Curve.Spring(damping = 0.8, stiffness = 300.0)))
        val chart = NodeSpec(
            id = "k",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 450.0),
            chart = ChartPayload(categories = listOf("A", "B", "C"), series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0)))),
            builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 400, by = DeliveryBy.Set)),
        )
        val doc = deck().let { base ->
            base.copy(slides = listOf(base.slides.single().copy(nodes = listOf(spring, chart) + base.slides.single().nodes)))
        }
        val c = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        c.select("s", "k", "d")
        val springBefore = c.build("s")
        val chartBefore = c.build("k")

        val resize = c.group(TimelineBarEdge.End, grabbed = "d")
        assertEquals(listOf(c.row("d")), resize.members.map { it.trackId })
        assertTrue(resize.apply(c, 100))
        assertEquals(400, (c.build("d") as Build.Enter).durationMs)
        assertEquals(springBefore, c.build("s"))
        assertEquals(chartBefore, c.build("k"))
        assertNull(c.groupBarEditFor(c.row("s"), TimelineBarEdge.End))
        assertNull(c.groupBarEditFor(c.row("k"), TimelineBarEdge.End))

        // A move still takes all three.
        assertEquals(3, c.group(TimelineBarEdge.Move, grabbed = "s").members.size)
    }

    @Test
    fun `a chart with a fixed stagger resizes with the group and a spring specimen does not`() {
        val chart = NodeSpec(
            id = "f",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 450.0),
            chart = ChartPayload(categories = listOf("A", "B", "C"), series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0)))),
            // The fixed stagger equals the duration, so the pieces start at rank times the duration by chance.
            builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 400, by = DeliveryBy.Set, stagger = Stagger(ms = 400))),
        )
        val specimen = NodeSpec(id = "sp", frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 300.0), specimen = SpecimenPayload(ref = "spring.spec"))
        val doc = deck().let { base ->
            base.copy(slides = listOf(base.slides.single().copy(nodes = listOf(chart, specimen) + base.slides.single().nodes)))
        }
        val specimens = deckSpecimens {
            specimen("spring.spec", "Spring specimen") {
                track(name = "sweep", beat = 1, durationMs = 500, curve = Curve.Spring(damping = 0.8, stiffness = 300.0))
                content {}
            }
        }
        val c = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded), specimens = specimens)
        val specimenRow = c.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SpecimenTrackBar>()
            .single { it.nodeId == "sp" }.trackId
        val ordered = listOf(c.row("f"), c.row("d"), specimenRow)
        c.selectRow(ordered.first())
        ordered.drop(1).forEach { c.toggleTrackInSelection(it, ordered) }

        val resize = c.group(TimelineBarEdge.End, grabbed = "d")
        assertEquals(listOf(c.row("f"), c.row("d")), resize.members.map { it.trackId })
        assertTrue(resize.apply(c, 100))
        assertEquals(400, (c.build("d") as Build.Enter).durationMs)
        assertEquals(500, (c.build("f") as Build.Enter).durationMs)
        assertNull(c.groupBarEditFor(specimenRow, TimelineBarEdge.End))
    }

    @Test
    fun `whole-text keyboard typing shrinks with the group by the same delta`() {
        val typing = NodeSpec(
            id = "kb",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
            text = TextPayload(RichTextValue.Plain("typing every letter")),
            builds = listOf(Build.Enter(beat = 1, effect = "keyboard", durationMs = 500)),
        )
        val doc = deck().let { base ->
            base.copy(slides = listOf(base.slides.single().copy(nodes = listOf(typing) + base.slides.single().nodes)))
        }
        val c = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        c.select("kb", "d")
        val spans = listOf("kb", "d").associateWith { c.bar(it).durationMs }

        val resize = c.group(TimelineBarEdge.End, grabbed = "d")
        assertEquals(2, resize.members.size)
        // The keystrokes shrink with the duration, so the group can take more than 50 ms off.
        assertTrue(resize.apply(c, -250))
        assertEquals(250, (c.build("kb") as Build.Enter).durationMs)
        assertEquals(50, (c.build("d") as Build.Enter).durationMs)
        assertEquals(spans.mapValues { it.value - 250 }, listOf("kb", "d").associateWith { c.bar(it).durationMs })
    }

    @Test
    fun `a hand-set letter limits how far typing shrinks with the group`() {
        // Typing that ends with its hand-set letter, then one with a letter in the middle.
        for ((letterMs, limitMs) in listOf(800 to 0, 300 to -150)) {
            val typing = NodeSpec(
                id = "kb",
                frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
                text = TextPayload(RichTextValue.Plain("typing every letter")),
                builds = listOf(Build.Enter(beat = 1, effect = "keyboard", durationMs = 500, stagger = Stagger(manual = mapOf("t#0" to letterMs)))),
            )
            val doc = deck().let { base ->
                base.copy(slides = listOf(base.slides.single().copy(nodes = listOf(typing) + base.slides.single().nodes)))
            }
            val c = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
            c.select("kb", "d")
            assertEquals(limitMs, c.group(TimelineBarEdge.End, grabbed = "d").clamp(-250), "letter at $letterMs")

            for (delta in listOf(-250, 100)) {
                val spans = listOf("kb", "d").associateWith { c.bar(it).durationMs }
                val resize = c.group(TimelineBarEdge.End, grabbed = "d")
                val applied = resize.clamp(delta)
                assertTrue(resize.apply(c, delta))
                assertEquals(spans.mapValues { it.value + applied }, listOf("kb", "d").associateWith { c.bar(it).durationMs })
            }
        }
    }

    @Test
    fun `repeated whole-text keyboard typing grows by the group delta, not by it times the passes`() {
        val typing = NodeSpec(
            id = "kb",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
            text = TextPayload(RichTextValue.Plain("typing every letter")),
            builds = listOf(Build.Emphasis(beat = 1, effect = "keyboard", durationMs = 500, repeat = BuildRepeat.Count(2))),
        )
        val doc = deck().let { base ->
            base.copy(slides = listOf(base.slides.single().copy(nodes = listOf(typing) + base.slides.single().nodes)))
        }
        val c = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        c.select("kb", "d")
        val spans = listOf("kb", "d").associateWith { c.bar(it).durationMs }

        assertTrue(c.group(TimelineBarEdge.End, grabbed = "d").apply(c, 100))
        assertEquals(600, (c.build("kb") as Build.Emphasis).durationMs)
        assertEquals(spans.mapValues { it.value + 100 }, listOf("kb", "d").associateWith { c.bar(it).durationMs })
    }

    @Test
    fun `keyboard typing on empty text keeps the repeat conversion in a group resize`() {
        val typing = NodeSpec(
            id = "kb",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
            text = TextPayload(RichTextValue.Plain("")),
            builds = listOf(Build.Emphasis(beat = 1, effect = "keyboard", durationMs = 250, repeat = BuildRepeat.Count(2))),
        )
        val doc = deck().let { base ->
            base.copy(slides = listOf(base.slides.single().copy(nodes = listOf(typing) + base.slides.single().nodes)))
        }
        val c = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        c.select("kb", "d")
        val spans = listOf("kb", "d").associateWith { c.bar(it).durationMs }

        assertTrue(c.group(TimelineBarEdge.End, grabbed = "d").apply(c, 100))
        assertEquals(300, (c.build("kb") as Build.Emphasis).durationMs)
        assertEquals(spans.mapValues { it.value + 100 }, listOf("kb", "d").associateWith { c.bar(it).durationMs })
    }

    @Test
    fun `an unmatched row on a transition that cuts unmatched objects takes no part in a group edit`() {
        val base = deck()
        val s1 = base.slides.single()
        val doc = base.copy(
            slides = listOf(
                s1.copy(transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, fadeUnmatched = false)),
                SlideSpec(id = "s2", beats = List(2) { BeatSpec() }, nodes = listOf(node("z", Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)))),
            ),
        )
        val c = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        val unmatched = c.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .first { it.isUnmatchedExit }.trackId
        val ordered = listOf(c.row("d"), unmatched)
        c.selectRow(ordered.first())
        c.toggleTrackInSelection(unmatched, ordered)

        val resize = c.group(TimelineBarEdge.End, grabbed = "d")
        assertEquals(listOf(c.row("d")), resize.members.map { it.trackId })
        // The cut row's zero span no longer stops the group from shrinking.
        assertTrue(resize.apply(c, -100), "apply")
        val d = c.store.document.slides.first().nodes.single { it.id == "d" }.builds.single() as Build.Enter
        assertEquals(200, d.durationMs)
        assertTrue(c.hasMultiRowSelection, "selection kept")
        assertNull(c.groupBarEditFor(unmatched, TimelineBarEdge.End))

        // The cut ignores the row's delay too, so it has no free offset that could stop a move left.
        val move = c.group(TimelineBarEdge.Move, grabbed = "d")
        assertEquals(listOf(c.row("d")), move.members.map { it.trackId })
        assertTrue(move.apply(c, -100), "move")
        val moved = c.store.document.slides.first().nodes.single { it.id == "d" }.builds.single() as Build.Enter
        assertEquals(20, moved.delayMs)
        assertNull(c.groupBarEditFor(unmatched, TimelineBarEdge.Move))
    }

    @Test
    fun `a nested row that its unmatched container carries takes no part in a group edit`() {
        val column = NodeSpec(
            id = "column",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 200.0, h = 200.0),
            stack = ContainerPayload(children = listOf(node("child", Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)).copy(builds = emptyList()))),
        )
        val base = deck()
        val doc = base.copy(
            slides = listOf(
                base.slides.single().copy(transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600)),
                SlideSpec(id = "s2", beats = List(1) { BeatSpec() }, nodes = listOf(column)),
            ),
        )
        val c = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        val child = c.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .single { it.nodeId == "child" && !it.isUnmatchedExit }
        assertNull(child.magicMoveUnmatchedElement(doc), "the container carries the child")
        val ordered = listOf(c.row("d"), child.trackId)
        c.selectRow(ordered.first())
        c.toggleTrackInSelection(child.trackId, ordered)

        // Resizing the child's row would write the transition-wide enter phase and retime the container.
        val resize = c.group(TimelineBarEdge.End, grabbed = "d")
        assertEquals(listOf(c.row("d")), resize.members.map { it.trackId })
        assertTrue(resize.apply(c, 100), "apply")
        val after = c.store.document
        assertEquals(400, (after.slides.first().nodes.single { it.id == "d" }.builds.single() as Build.Enter).durationMs)
        assertNull(after.slides.first().transition?.phases?.enter, "the shared enter phase is untouched")
        assertEquals(listOf(c.row("d")), c.group(TimelineBarEdge.Move, grabbed = "d").members.map { it.trackId })
        assertNull(c.groupBarEditFor(child.trackId, TimelineBarEdge.End))
    }

    @Test
    fun `grabbing a later bar of a selected merged row joins the group with that bar`() {
        // One element with two animations shows as one row, which takes its first track's id.
        val m = node("m", Build.Enter(beat = 1, effect = "dissolve", durationMs = 200)).let {
            it.copy(builds = it.builds + Build.Emphasis(beat = 1, effect = "pulse", durationMs = 300, delayMs = 100))
        }
        val base = deck()
        val doc = base.copy(slides = listOf(base.slides.single().copy(nodes = base.slides.single().nodes + m)))
        val c = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        val (first, later) = listOf(0, 1).map { index ->
            c.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .single { it.nodeId == "m" && it.buildIndex == index }.trackId
        }
        val rows = groupTrackRowsByElement(c.snapshot.snapshot.tracks, c.snapshot.trackRefsByTrackId) { null }
        val rowOf = { id: String -> rows.rowIdShowing(id) }
        assertEquals(first, rowOf(later), "the merged row shows both bars")
        val ordered = listOf(first, c.row("d"))
        c.selectRow(ordered.first())
        c.toggleTrackInSelection(ordered.last(), ordered, rowOf)

        val group = assertNotNull(c.groupBarEditFor(later, TimelineBarEdge.Move, rowOf))
        assertEquals(setOf(later, c.row("d")), group.members.map { it.trackId }.toSet())
        val dStart = c.bar("d").startMs
        assertTrue(group.apply(c, 100))
        assertEquals(dStart + 100, c.bar("d").startMs)
        assertTrue(c.hasMultiRowSelection, "selection kept")
    }

    @Test
    fun `a group move ignores an after cycle the way the planner does`() {
        // Each node's second build names the other's: the planner drops the cyclic `after` and plans both.
        fun cyclic(id: String, other: String) = node(id, Build.Enter(beat = 1, effect = "dissolve", durationMs = 200, id = "a")).let {
            it.copy(builds = it.builds + Build.Emphasis(beat = 1, effect = "pulse", durationMs = 300, delayMs = 100, id = "b", after = "$other#b"))
        }
        val base = deck()
        val doc = base.copy(slides = listOf(base.slides.single().copy(nodes = base.slides.single().nodes + cyclic("p", "q") + cyclic("q", "p"))))
        val c = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        val second = listOf("p", "q").map { id ->
            c.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().single { it.nodeId == id && it.buildIndex == 1 }.trackId
        }
        val ordered = second + c.row("d")
        c.selectRow(ordered.first())
        ordered.drop(1).forEach { c.toggleTrackInSelection(it, ordered) }
        fun start(id: String) = c.snapshot.snapshot.tracks.flatMap { it.blocks }.single { it.trackId == id }.startMs
        val before = ordered.associateWith { start(it) }

        assertTrue(c.group(TimelineBarEdge.Move, grabbed = "d").apply(c, 100))
        assertEquals(before.mapValues { it.value + 100 }, ordered.associateWith { start(it) })
    }

    @Test
    fun `a code warp's minimum span limits how far the group can shrink`() {
        val code = NodeSpec(
            id = "w",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 600.0, h = 160.0),
            code = CodePayload(value = "val x = 1", language = "kotlin"),
            builds = listOf(
                Build.Change(beat = 1, durationMs = 100, set = buildJsonObject { put("code", buildJsonObject { put("value", "val x = 42") }) }),
            ),
        )
        val doc = deck().let { base ->
            base.copy(slides = listOf(base.slides.single().copy(nodes = listOf(code) + base.slides.single().nodes)))
        }
        val c = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        assertNotNull(c.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().single { it.nodeId == "w" }.trackPlan.warpSchedule)
        c.select("w", "d")
        val spans = listOf("w", "d").associateWith { c.bar(it).durationMs }
        val floor = warpSchedule(0, reducedMotion = false).totalSpanMs
        assertTrue(spans.getValue("w") > floor)

        // Ask for far more than the warp can give: every bar shrinks by the same clamped amount.
        assertTrue(c.group(TimelineBarEdge.End, grabbed = "d").apply(c, -10_000))
        val shrunk = listOf("w", "d").associateWith { spans.getValue(it) - c.bar(it).durationMs }
        assertEquals(spans.getValue("w") - floor, shrunk.getValue("w"))
        assertEquals(shrunk.getValue("w"), shrunk.getValue("d"))
    }

    @Test
    fun `a group start-edge resize keeps every end fixed`() {
        val c = controller()
        c.select("a", "b", "d")
        val starts = c.starts("a", "b", "d")
        val ends = c.ends("a", "b", "d")

        c.group(TimelineBarEdge.Start, grabbed = "b").apply(c, 100)

        assertEquals(starts.getValue("b") + 100, c.bar("b").startMs)
        assertEquals(starts.getValue("d") + 100, c.bar("d").startMs)
        assertEquals(ends, c.ends("a", "b", "d"), "the ends stay")
        assertEquals(starts.getValue("a"), c.bar("a").startMs, "a click-started bar takes no start delta")
        assertEquals(400, (c.build("a") as Build.Enter).durationMs)
        assertEquals(300, (c.build("b") as Build.Enter).durationMs)
        assertEquals(200, (c.build("d") as Build.Enter).durationMs)
    }

    @Test
    fun `a group end-edge resize changes every duration, click-started bars included`() {
        val c = controller()
        c.select("a", "b", "c")

        c.group(TimelineBarEdge.End, grabbed = "a").apply(c, 100)

        assertEquals(500, (c.build("a") as Build.Enter).durationMs)
        assertEquals(500, (c.build("b") as Build.Enter).durationMs)
        assertEquals(700, (c.build("c") as Build.Enter).durationMs)
    }

    @Test
    fun `the group delta is clamped by the tightest bar`() {
        val c = controller()
        // Moving earlier: d has 120 ms of delay left, b 500; c follows b and sets no limit.
        c.select("b", "c", "d")
        val move = c.group(TimelineBarEdge.Move, grabbed = "b")
        assertEquals(-120, move.clamp(-1_000))
        val starts = c.starts("b", "c", "d")
        move.apply(c, -1_000)
        assertEquals(starts.mapValues { it.value - 120 }, c.starts("b", "c", "d"), "every bar takes the same clamped delta")
        assertEquals(0, c.build("d").delayMs)

        // Shortening: the 300 ms bar sets the limit for the 400 ms and 600 ms bars.
        val c2 = controller()
        c2.select("b", "c", "d")
        val shrink = c2.group(TimelineBarEdge.End, grabbed = "c")
        assertEquals(-300, shrink.clamp(-1_000))
        shrink.apply(c2, -1_000)
        assertEquals(100, (c2.build("b") as Build.Enter).durationMs)
        assertEquals(300, (c2.build("c") as Build.Enter).durationMs)
        assertEquals(0, (c2.build("d") as Build.Enter).durationMs)

        // Start edge: the start cannot pass the shortest end, nor go before the smallest delay.
        val c3 = controller()
        c3.select("b", "d")
        val start = c3.group(TimelineBarEdge.Start, grabbed = "d")
        assertEquals(300, start.clamp(1_000))
        assertEquals(-120, start.clamp(-1_000))
    }

    @Test
    fun `every bar gets the delta of the grabbed bar`() {
        val c = controller()
        c.select("b", "c", "d", "e")
        val before = c.starts("b", "c", "d", "e")
        // The grabbed bar's delta is what the pointer gives; the others take exactly the same one.
        for (grabbed in listOf("b", "e")) {
            val cc = controller().apply { select("b", "c", "d", "e") }
            cc.group(TimelineBarEdge.Move, grabbed = grabbed).apply(cc, 333)
            assertEquals(before.mapValues { it.value + 333 }, cc.starts("b", "c", "d", "e"), "grabbed $grabbed")
        }
    }

    @Test
    fun `a whole gesture is one undo step`() {
        val c = controller()
        val initial = c.store.document
        c.select("a", "b", "c")
        val group = c.group(TimelineBarEdge.Move, grabbed = "b")
        assertTrue(c.beginGesture(group.label()))
        for (delta in listOf(40, 120, 260, 180)) group.apply(c, delta)
        c.commitActiveGesture()
        assertNotEquals(initial, c.store.document)

        assertTrue(c.store.canUndo)
        c.store.undo()
        assertEquals(initial, c.store.document, "one undo restores the document")
        assertFalse(c.store.canUndo, "the gesture was one step")
    }

    @Test
    fun `a group gesture that starts while a reload is still being planned uses the reloaded timings`() {
        val c = controller()
        c.select("a", "b", "d")
        // A reload lengthens b and d. Nothing plans it yet, so the snapshot still shows the old bars.
        val reloaded = c.store.document.let { doc ->
            doc.copy(
                slides = doc.slides.map { slide ->
                    slide.copy(
                        nodes = slide.nodes.map { node ->
                            val longer = mapOf("b" to 700, "d" to 500)[node.id] ?: return@map node
                            node.copy(builds = node.builds.map { (it as Build.Enter).copy(durationMs = longer) })
                        },
                    )
                },
            )
        }
        c.store.applyExternalChange(reloaded)
        assertEquals(400, c.bar("b").durationMs, "the snapshot is behind the reload")

        val group = c.group(TimelineBarEdge.End, grabbed = "b")
        assertTrue(c.beginGesture(group.label()))
        assertTrue(group.apply(c, 100), "the edit is not refused")
        c.commitActiveGesture()

        assertEquals(500, (c.build("a") as Build.Enter).durationMs)
        assertEquals(800, (c.build("b") as Build.Enter).durationMs, "resized from the reloaded 700 ms")
        assertEquals(600, (c.build("d") as Build.Enter).durationMs, "resized from the reloaded 500 ms")
    }

    @Test
    fun `single selection keeps the lone-bar drag`() {
        val c = controller()
        c.selectRow(c.row("b"))
        assertNull(c.groupBarEditFor(c.row("b"), TimelineBarEdge.Move), "one row: no group")

        c.select("a", "b")
        assertNull(c.groupBarEditFor(c.row("d"), TimelineBarEdge.Move), "a bar outside the selection drags alone")
    }

    @Test
    fun `loop rows in the selection are skipped`() {
        val c = TimelineFixtures.controller().apply {
            updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
            setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        }
        val rows = filterTracksForScope(c.snapshot, TimelineTrackFilterMode.CurrentSlide, 0, "").map { it.trackId }
        val build = rows.first { c.snapshot.trackRefsByTrackId[it] is DocumentTimelineTrackRef.SlideBuildTrack }
        val loop = rows.first { c.snapshot.trackRefsByTrackId[it] is DocumentTimelineTrackRef.LoopTrackBar }
        c.selectRow(build)
        c.toggleTrackInSelection(loop, rows)

        val group = assertNotNull(c.groupBarEditFor(build, TimelineBarEdge.End))
        assertEquals(listOf(build), group.members.map { it.trackId })
    }

    @Test
    fun `dragging a selected bar moves every selected bar and keeps the selection`() = runComposeUiTest {
        val c = controller()
        c.updatePresentedLocation("s1", sceneIndex = 0, beatIndex = 1)
        c.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        val initial = c.store.document
        c.select("a", "b", "d")
        val before = c.starts("a", "b", "d")
        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 620.dp)) { DocumentTimelineStudioPanel(controller = c) }
            }
        }
        waitForIdle()

        onNodeWithTag("ciacola-doc-track-bar-${c.row("b")}", useUnmergedTree = true).performTouchInput {
            down(center)
            repeat(6) { moveBy(Offset(20f, 0f), delayMillis = 16L) }
            up()
        }
        waitForIdle()

        assertFalse(c.store.hasOpenTransaction)
        val delta = c.bar("b").startMs - before.getValue("b")
        assertTrue(delta > 0, "the grabbed bar moved")
        assertEquals(before.getValue("d") + delta, c.bar("d").startMs, "the other selected bar moved by the same delta")
        assertEquals(before.getValue("a"), c.bar("a").startMs, "the click-started bar stayed")
        assertEquals(setOf(c.row("a"), c.row("b"), c.row("d")), c.selectedTrackIds.toSet(), "the selection stays")
        c.store.undo()
        assertEquals(initial, c.store.document, "one undo step")
    }

    private fun assertNotEquals(a: Any?, b: Any?) = assertTrue(a != b, "expected a change")
}

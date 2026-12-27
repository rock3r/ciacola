package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.shortcut
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Studio's Animation Painter: copying builds between nodes of matching and differing kinds. */
@OptIn(ExperimentalTestApi::class, ExperimentalJewelApi::class)
class DocumentTimelineBuildClipboardTest {

    private val sourceBuilds = listOf(
        Build.Enter(
            id = "in",
            beat = 1,
            effect = "rise",
            by = DeliveryBy.Character,
            stagger = Stagger(ms = 40, manual = mapOf("c0" to 200)),
            channels = mapOf("rotation" to MotionChannelSpec(from = 8.0, to = 0.0)),
            durationMs = 700,
        ),
        Build.Emphasis(beat = 2, effect = "pulse", repeat = BuildRepeat.Count(2), after = "title#in"),
        Build.Change(beat = 3, set = buildJsonObject { put("opacity", 0.5) }),
        Build.Exit(beat = 3, effect = "keyboard", by = DeliveryBy.Character),
    )

    private fun doc() = DeckDocument(
        id = "painter",
        title = "Painter",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(id = "title", frame = FrameSpec(0.0, 0.0, 600.0, 120.0), text = TextPayload(RichTextValue.Plain("Hello")), builds = sourceBuilds),
                    NodeSpec(id = "caption", frame = FrameSpec(0.0, 200.0, 600.0, 80.0), text = TextPayload(RichTextValue.Plain("World"))),
                    NodeSpec(
                        id = "box",
                        frame = FrameSpec(0.0, 400.0, 200.0, 200.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        builds = listOf(
                            Build.Enter(beat = 1, effect = "dissolve"),
                            Build.Change(beat = 2, set = buildJsonObject { put("rotation", 45) }),
                        ),
                    ),
                ),
            ),
            SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(NodeSpec(id = "late", text = TextPayload(RichTextValue.Plain("Late"))))),
        ),
    )

    private fun DeckDocument.node(slide: String, id: String) = slides.first { it.id == slide }.nodes.first { it.id == id }

    @Test
    fun `copying keeps the effect builds and pasting onto text keeps their delivery`() {
        val copied = assertNotNull(DocumentTimelineBuildClipboard.copy("s0", doc().node("s0", "title")))
        assertEquals(3, copied.builds.size, "changes describe the source's own content and are not copied")
        val (pasted, result) = DocumentTimelineBuildClipboard.paste(doc(), "s0", "caption", copied)
        assertEquals(3, result.pasted)
        val builds = pasted.node("s0", "caption").builds
        val enter = builds[0] as Build.Enter
        assertNull(enter.id)
        assertEquals(DeliveryBy.Character, enter.by)
        assertEquals(emptyMap(), enter.stagger!!.manual)
        assertEquals(40, enter.stagger!!.ms)
        assertEquals(sourceBuilds[0].let { (it as Build.Enter).channels }, enter.channels)
        val emphasis = builds[1] as Build.Emphasis
        assertNull(emphasis.after)
        assertEquals(BuildRepeat.Count(2), emphasis.repeat)
    }

    @Test
    fun `pasting onto another kind adapts delivery, skips what cannot play and keeps the target's changes`() {
        val copied = assertNotNull(DocumentTimelineBuildClipboard.copy("s0", doc().node("s0", "title")))
        val (pasted, result) = DocumentTimelineBuildClipboard.paste(doc(), "s0", "box", copied)
        assertEquals(2, result.pasted)
        assertTrue(result.skipped.single().contains("keyboard"), "${result.skipped}")
        val builds = pasted.node("s0", "box").builds
        // The box's own change stays; its old enter is replaced in place, ahead of the change.
        assertEquals(listOf("enter", "change", "emphasis"), builds.map { it::class.simpleName!!.lowercase() })
        assertEquals(DeliveryBy.Whole, (builds[0] as Build.Enter).by)
    }

    @Test
    fun `beats clamp to the target slide`() {
        val copied = assertNotNull(DocumentTimelineBuildClipboard.copy("s0", doc().node("s0", "title")))
        val (pasted, _) = DocumentTimelineBuildClipboard.paste(doc(), "s1", "late", copied)
        assertTrue(pasted.node("s1", "late").builds.all { it.beat <= 1 })
    }

    /** A focused timeline root with its own keys, inside [outerBindings]. */
    private fun ComposeUiTest.showTimelineRoot(
        controller: DocumentTimelineController,
        keysEnabled: () -> Boolean = { true },
        outerBindings: Modifier = Modifier,
    ) {
        setKeymapContent {
            Box(
                outerBindings
                    .timelineRootCommandBindings(
                        controller = controller,
                        keysEnabled = keysEnabled(),
                        rootIsFocused = true,
                        surface = TimelineSurface.Docked,
                    )
                    .size(100.dp)
                    .focusable()
                    .testTag("timeline-root"),
            )
        }
        onNodeWithTag("timeline-root").requestFocus()
        waitForIdle()
    }

    /** Presses `⇧⌘` ([key]) on the timeline root, `Ctrl+Shift` off macOS. */
    private fun ComposeUiTest.pressShiftPrimary(key: Key) {
        onNodeWithTag("timeline-root").performKeyInput {
            withKeyDown(PrimaryModifierKey) { withKeyDown(Key.ShiftLeft) { pressKey(key) } }
        }
        waitForIdle()
    }

    @Test
    fun `the shortcut copies and pastes through the controller and undo restores the target`() = runComposeUiTest {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s0", 0, 0)
        controller.selectTracksForNode("s0", "title")
        var keysEnabled by mutableStateOf(false)
        showTimelineRoot(controller, keysEnabled = { keysEnabled })
        pressShiftPrimary(Key.C)
        assertNull(controller.copiedBuilds, "the keys are off while a text field has focus")

        runOnIdle { keysEnabled = true }
        waitForIdle()
        pressShiftPrimary(Key.C)
        assertEquals(3, controller.copiedBuilds!!.builds.size)
        runOnIdle { controller.selectTracksForNode("s0", "caption") }
        pressShiftPrimary(Key.V)
        assertEquals(3, store.document.node("s0", "caption").builds.size)
        store.undo()
        assertTrue(store.document.node("s0", "caption").builds.isEmpty())
        // Pasting onto the source itself does nothing.
        controller.selectTracksForNode("s0", "title")
        assertNull(controller.pasteBuildsOntoInspectedNode())
    }

    private fun boxDoc(boxBuilds: List<Build>, other: List<Build> = emptyList()) = doc().let { d ->
        d.copy(
            slides = d.slides.map { slide ->
                if (slide.id != "s0") {
                    slide
                } else {
                    slide.copy(
                        nodes = slide.nodes.map { n ->
                            when (n.id) {
                                "box" -> n.copy(builds = boxBuilds)
                                "caption" -> n.copy(builds = other)
                                else -> n
                            }
                        },
                    )
                }
            },
        )
    }

    private val zoomIn = CopiedBuilds("s0", "title", listOf(Build.Enter(beat = 1, effect = "zoom")))

    @Test
    fun `pasted builds keep the target's order on a shared beat`() {
        val d = boxDoc(listOf(Build.Enter(beat = 1, effect = "dissolve"), Build.Change(beat = 1, set = buildJsonObject { put("rotation", 45) })))
        val (pasted, _) = DocumentTimelineBuildClipboard.paste(d, "s0", "box", zoomIn)
        val builds = pasted.node("s0", "box").builds
        // Same-node builds on a beat play in list order: still enter, then change.
        assertEquals(listOf("enter", "change"), builds.map { it::class.simpleName!!.lowercase() })
        assertEquals("zoom", (builds[0] as Build.Enter).effect)
    }

    @Test
    fun `builds waiting on a replaced build are re-pointed, not left dangling`() {
        val d = boxDoc(
            listOf(
                Build.Enter(id = "in", beat = 1, effect = "dissolve"),
                Build.Change(beat = 1, after = "box#in", set = buildJsonObject { put("rotation", 45) }),
            ),
            other = listOf(Build.Enter(beat = 1, effect = "dissolve", after = "box#in")),
        )
        assertTrue(DeckDocumentCodec.validate(d).none { it.code == "DANGLING_AFTER_BUILD" })
        val (pasted, _) = DocumentTimelineBuildClipboard.paste(d, "s0", "box", zoomIn)
        val issues = DeckDocumentCodec.validate(pasted).filter { it.code == "DANGLING_AFTER_BUILD" }
        assertTrue(issues.isEmpty(), "$issues")
        assertTrue(pasted.slides.flatMap { it.nodes }.flatMap { it.builds }.none { it.after == "box#in" })
    }

    @Test
    fun `a paste that leaves everything out still explains why`() = runComposeUiTest {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s0", 0, 0)
        // Only the keyboard exit, which cannot play on a shape.
        controller.copiedBuilds = CopiedBuilds("s0", "title", listOf(sourceBuilds[3]))
        controller.selectTracksForNode("s0", "box")
        val result = assertNotNull(controller.pasteBuildsOntoInspectedNode())
        assertEquals(0, result.pasted)
        assertTrue(result.skipped.single().contains("keyboard"), "${result.skipped}")
        // The shortcut still counts as handled, and the box keeps its builds.
        var outerPastes = 0
        showTimelineRoot(controller, outerBindings = Modifier.shortcut(StudioActions.TimelinePasteBuilds) { outerPastes++ })
        pressShiftPrimary(Key.V)
        assertEquals(0, outerPastes, "the press goes no further")
        assertEquals(doc().node("s0", "box").builds, store.document.node("s0", "box").builds)
    }

    @Test
    fun `pasted builds keep their copy order around a beat's other builds`() {
        // enter, exit, enter on beats 1/2/3, pasted onto a two-beat slide: all clamp to beat 1,
        // where the target already changes. Same-beat builds play in list order, so the copy order
        // decides whether the node ends shown.
        val copied = CopiedBuilds(
            "s0",
            "title",
            listOf(
                Build.Enter(beat = 1, effect = "dissolve"),
                Build.Exit(beat = 2, effect = "dissolve"),
                Build.Enter(beat = 3, effect = "dissolve"),
            ),
        )
        val d = doc().let { base ->
            base.copy(
                slides = base.slides.map { slide ->
                    if (slide.id != "s1") {
                        slide
                    } else {
                        slide.copy(nodes = slide.nodes.map { it.copy(builds = listOf(Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.8) }))) })
                    }
                },
            )
        }
        val (pasted, result) = DocumentTimelineBuildClipboard.paste(d, "s1", "late", copied)
        assertEquals(3, result.pasted)
        val late = pasted.node("s1", "late")
        assertEquals(listOf("enter", "exit", "enter", "change"), late.builds.map { it::class.simpleName!!.lowercase() })
        assertTrue(late.builds.all { it.beat == 1 })
        assertTrue(JsonMergePatch.isNodePresentAtBeat(late, 1), "enter, exit, enter leaves the node shown")
    }

    @Test
    fun `exits and emphasis that land on a single-beat slide's first beat are pasted and play in the entrance`() {
        val copied = CopiedBuilds(
            "s0",
            "title",
            listOf(
                Build.Enter(beat = 1, effect = "dissolve"),
                Build.Emphasis(beat = 2, effect = "pulse"),
                Build.Exit(beat = 3, effect = "dissolve"),
            ),
        )
        val d = doc().let { base ->
            base.copy(slides = base.slides + SlideSpec(id = "single", nodes = listOf(NodeSpec(id = "solo", text = TextPayload(RichTextValue.Plain("Solo"))))))
        }
        val (pasted, result) = DocumentTimelineBuildClipboard.paste(d, "single", "solo", copied)
        assertEquals(3, result.pasted)
        assertTrue(result.skipped.isEmpty(), "${result.skipped}")
        val solo = pasted.node("single", "solo")
        assertEquals(listOf("enter", "emphasis", "exit"), solo.builds.map { it::class.simpleName!!.lowercase() })
        assertTrue(solo.builds.all { it.beat == 0 })
        assertFalse(JsonMergePatch.isNodePresentAtBeat(solo, 0), "the exit plays in the entrance and leaves the node gone")
        // The pasted builds are planned on the entrance, one after another in lifecycle order.
        val tracks = SegmentPlanner.planSegment(pasted, "single", beat = 0).tracks
            .filter { it.nodeId == "solo" }.sortedBy { it.startMs }
        assertEquals(3, tracks.size, "$tracks")
        assertTrue(tracks.zipWithNext().all { (a, b) -> b.startMs >= a.endMs }, "$tracks")
        // An exit already on the first beat of the source pastes onto the first beat too.
        val atZero = CopiedBuilds("s0", "title", listOf(Build.Exit(beat = 0, effect = "dissolve")))
        val (zeroDoc, zero) = DocumentTimelineBuildClipboard.paste(doc(), "s0", "caption", atZero)
        assertEquals(1, zero.pasted)
        assertTrue(zero.skipped.isEmpty(), "${zero.skipped}")
        assertEquals(0, zeroDoc.node("s0", "caption").builds.filterIsInstance<Build.Exit>().single().beat)
    }

    private fun enterOn(beat: Int, after: String? = null) = Build.Enter(beat = beat, effect = "dissolve", after = after, durationMs = 300)

    private fun pulseOn(beat: Int) = Build.Emphasis(beat = beat, effect = "pulse", durationMs = 200)

    private fun turnOn(beat: Int) = Build.Change(beat = beat, set = buildJsonObject { put("rotation", 45) })

    /** Slide `a` with the elements `source`, `target` and `other`, and slide `b` with `late`. [starts] are the hand-set starts of `a`, by step. */
    private fun startsDoc(
        source: List<Build>,
        target: List<Build> = emptyList(),
        steps: Int = 3,
        lateSteps: Int = 2,
        starts: Map<Int, Map<String, Int>>,
    ): DeckDocument {
        fun box(id: String, builds: List<Build>) =
            NodeSpec(id = id, frame = FrameSpec(0.0, 0.0, 200.0, 200.0), shape = ShapePayload(geometry = ShapeGeometry.Rect), builds = builds)
        return doc().copy(
            slides = listOf(
                SlideSpec(
                    id = "a",
                    beats = List(steps) { step -> BeatSpec(stagger = starts[step]?.let { Stagger(manual = it) }) },
                    nodes = listOf(box("source", source), box("target", target), box("other", listOf(enterOn(1)))),
                ),
                SlideSpec(id = "b", beats = List(lateSteps) { BeatSpec() }, nodes = listOf(box("late", emptyList()))),
            ),
        )
    }

    /** Copies the animations of `source` and pastes them onto [nodeId], as the commands do. */
    private fun pasteOnto(document: DeckDocument, slideId: String, nodeId: String): DeckDocumentStore {
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        fun inspect(slide: String, node: String) {
            controller.updatePresentedLocation(slide, store.document.slides.indexOfFirst { it.id == slide }, 0)
            controller.selectTracksForNode(slide, node)
        }
        inspect("a", "source")
        assertTrue(controller.copyBuildsOfInspectedNode())
        inspect(slideId, nodeId)
        assertNotNull(controller.pasteBuildsOntoInspectedNode())
        return store
    }

    private fun DeckDocument.handSetStarts(slideId: String) = slides.first { it.id == slideId }.beats.map { it.stagger?.manual.orEmpty() }

    private fun DeckDocument.startOf(slideId: String, beat: Int, nodeId: String): Int =
        SegmentPlanner.planSegment(this, slideId, beat).tracks.first { it.nodeId == nodeId }.startMs

    @Test
    fun `pasted animations start when the copied ones do, and one undo takes that back`() {
        val before = startsDoc(
            source = listOf(enterOn(1), pulseOn(2)),
            target = listOf(enterOn(1)),
            starts = mapOf(1 to mapOf("source" to 800, "target" to 400, "other" to 90), 2 to mapOf("source" to 250)),
        )
        val store = pasteOnto(before, "a", "target")
        assertEquals(800, store.document.startOf("a", 1, "target"))
        assertEquals(250, store.document.startOf("a", 2, "target"))
        assertEquals(90, store.document.startOf("a", 1, "other"))
        assertEquals(800, store.document.startOf("a", 1, "source"))
        store.undo()
        assertEquals(before, store.document)
    }

    @Test
    fun `animations deleted after the copy can be pasted back onto their element`() {
        val before = startsDoc(source = listOf(enterOn(1), pulseOn(2)), starts = mapOf(1 to mapOf("source" to 800)))
        val store = DeckDocumentStore(before, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("a", 0, 0)
        controller.selectTracksForNode("a", "source")
        assertTrue(controller.copyBuildsOfInspectedNode())
        repeat(2) { assertTrue(controller.deleteBuild("a", "source", 0)) }
        controller.selectTracksForNode("a", "source")
        assertEquals(BuildPasteResult(2, emptyList()), controller.pasteBuildsOntoInspectedNode())
        assertEquals(before, store.document)
    }

    @Test
    fun `an animation pasted after a change does not delay what waits for the change`() {
        val turn = Build.Change(beat = 1, set = buildJsonObject { put("rotation", 45) }, durationMs = 500)
        val document = startsDoc(source = listOf(pulseOn(1)), target = listOf(turn), starts = emptyMap()).let { doc ->
            val slide = doc.slides.first()
            val nodes = slide.nodes.map { if (it.id == "other") it.copy(builds = listOf(enterOn(1, after = "target"))) else it }
            doc.copy(slides = listOf(slide.copy(nodes = nodes)) + doc.slides.drop(1))
        }
        assertEquals(500, document.startOf("a", 1, "other"))
        val pasted = pasteOnto(document, "a", "target").document
        assertEquals(2, pasted.node("a", "target").builds.size)
        assertEquals(500, pasted.startOf("a", 1, "other"))
    }

    @Test
    fun `a paste drops the starts of the animations it replaces and keeps those of the target's changes`() {
        val document = startsDoc(
            source = listOf(pulseOn(1)),
            // Step 2 loses its enter, so its change plays first now. Step 3 has only a change. Step 4 has nothing left.
            target = listOf(enterOn(1), enterOn(2), turnOn(2), turnOn(3), Build.Exit(beat = 4, effect = "dissolve")),
            steps = 5,
            starts = mapOf(
                1 to mapOf("target" to 400, "other" to 90),
                2 to mapOf("target" to 500),
                3 to mapOf("target" to 600),
                4 to mapOf("target" to 700),
            ),
        )
        val pasted = pasteOnto(document, "a", "target").document
        assertEquals(listOf(emptyMap(), mapOf("other" to 90), emptyMap(), mapOf("target" to 600), emptyMap()), pasted.handSetStarts("a"))
    }

    @Test
    fun `on a slide with fewer steps a start follows its animation, and counts only if it did before`() {
        val two = startsDoc(source = listOf(enterOn(2), pulseOn(3)), steps = 4, starts = mapOf(2 to mapOf("source" to 800), 3 to mapOf("source" to 500)))
        assertEquals(800, pasteOnto(two, "b", "late").document.startOf("b", 1, "late"))

        // The pulse starts when the enter ends, so its own start says nothing about the enter.
        val onlySecond = startsDoc(source = listOf(enterOn(2), pulseOn(3)), steps = 4, starts = mapOf(3 to mapOf("source" to 500)))
        assertEquals(0, pasteOnto(onlySecond, "b", "late").document.startOf("b", 1, "late"))

        // An animation that starts after another element ignores its hand-set start. The pasted one starts after nothing.
        val waits = startsDoc(source = listOf(enterOn(1, after = "other")), starts = mapOf(1 to mapOf("source" to 800)))
        assertEquals(0, pasteOnto(waits, "b", "late").document.startOf("b", 1, "late"))
    }

    @Test
    fun `a chart that builds in over several steps keeps the start of a later step`() {
        // It waits for `other` on step 1 only: `other` does nothing on step 2, so the start there counts.
        val enter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Set, perBeat = true, after = "other", durationMs = 300)
        val bars = ChartPayload(type = ChartType.Bar, categories = listOf("A", "B", "C"), series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0))))
        val boxes = startsDoc(source = listOf(enter), steps = 5, starts = mapOf(1 to mapOf("source" to 800), 2 to mapOf("source" to 350)))
        val charts = boxes.copy(
            slides = boxes.slides.map { slide ->
                slide.copy(nodes = slide.nodes.map { if (it.id == "source" || it.id == "target") it.copy(shape = null, chart = bars) else it })
            },
        )
        assertEquals(listOf(300, 350), listOf(1, 2).map { charts.startOf("a", it, "source") })
        val pasted = pasteOnto(charts, "a", "target").document
        assertEquals(listOf(null, null, 350, null, null), pasted.handSetStarts("a").map { it["target"] })
    }
}

package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.snapshots.Snapshot
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.export.BeatExportSpan
import dev.bnorm.storyboard.easel.export.StoryboardVideoExporter
import dev.bnorm.storyboard.easel.export.VideoFrameSink
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Path
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A loop on the last Build Step of a slide keeps playing while the slide leaves, from the time it had
 * when the hold ended. One pass lasts 1000 ms and the hold 500 ms, so the slide leaves in the middle of
 * a pass, where the loop is far from its resting look.
 */
class LoopThroughTransitionRenderTest {

    private fun loop(effect: String = "pulse", by: DeliveryBy = DeliveryBy.Whole) = Build.Emphasis(
        beat = 1,
        effect = effect,
        args = if (effect == "pulse") mapOf("amount" to JsonPrimitive(0.4)) else emptyMap(),
        durationMs = 1000,
        by = by,
        stagger = if (by == DeliveryBy.Whole) null else Stagger(ms = 40),
        repeat = BuildRepeat.Loop,
    )

    /** A white 100 × 40 box in the centre of the stage. At the top of a pulse it is 140 wide. */
    private fun box(builds: List<Build> = listOf(loop()), x: Double = 70.0, y: Double = 40.0) = NodeSpec(
        id = "box",
        frame = FrameSpec(x, y, 100.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
        builds = builds,
    )

    private fun depthStack() = NodeSpec(
        id = "stack",
        frame = FrameSpec(105.0, 45.0, 30.0, 30.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
        repeat = RepeatSpec(count = 4, step = Vec2(12.0, 0.0)),
        builds = listOf(loop("depthStack")),
    )

    private fun letters() = NodeSpec(
        id = "letters",
        frame = FrameSpec(20.0, 30.0, 200.0, 60.0),
        text = TextPayload(value = RichTextValue.Plain("LOOP"), color = "#FFFFFF"),
        builds = listOf(loop(by = DeliveryBy.Character)),
    )

    private fun group(builds: List<Build>, child: NodeSpec) = NodeSpec(
        id = "group",
        frame = FrameSpec(50.0, 20.0, 140.0, 80.0),
        stack = ContainerPayload(children = listOf(child)),
        builds = builds,
    )

    /** A group with the size of the looping box in it, so the pulse draws past the frame of the group. */
    private fun tightGroup() = group(builds = emptyList(), child = box(x = 0.0, y = 0.0)).copy(frame = FrameSpec(70.0, 40.0, 100.0, 40.0))

    /** Slide `a` holds [node] and leaves with [type] to an empty slide. */
    private fun deck(node: NodeSpec, type: TransitionType) = DeckDocument(
        id = "loop-through-transition",
        stage = compactStage(240, 120),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(node),
                transition = TransitionSpec(
                    type = type,
                    durationMs = 400,
                    curve = Curve.Linear,
                    phases = Phases(exit = Timing(delayMs = 0, durationMs = 400, curve = Curve.Linear)),
                ),
            ),
            SlideSpec(id = "b", background = Fill.Solid("#000000")),
        ),
    )

    /** [node] with every loop played once, so it rests during the hold. The beats keep their length. */
    private fun playedOnce(node: NodeSpec): NodeSpec = node.copy(
        builds = node.builds.map { if (it is Build.Emphasis) it.copy(repeat = null) else it },
        stack = node.stack?.let { stack -> stack.copy(children = stack.children.map(::playedOnce)) },
    )

    private fun config(reducedMotion: Boolean = false) =
        DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath(), reducedMotion = reducedMotion)

    /** All frames of a 50 fps export, and the index of the first frame of the transition to slide `b`. */
    private class Exported(val frames: List<RenderedFrame>, val cross: Int)

    private fun export(document: DeckDocument): Exported {
        val frames = ArrayList<RenderedFrame>()
        val spans = ArrayList<BeatExportSpan>()
        val sink = object : VideoFrameSink {
            override suspend fun writeFrame(rgbaBytes: ByteArray) {
                frames += RenderedFrame(document.stage.width, document.stage.height, rgbaBytes.copyOf())
            }

            override suspend fun finish() = Unit
            override fun abort() = Unit
        }
        val exporter = StoryboardVideoExporter(
            fps = 50,
            beatHoldMillis = 500L,
            ffmpegChecker = { true },
            sinkFactory = { _, _, _, _ -> sink },
            onBeatSpan = { spans += it },
        )
        val storyboard = buildDocumentStoryboard(session = RenderSession.forVideo(document), config = config())
        runBlocking { exporter.exportAsMp4(storyboard, Path.of("loop-through-transition.mp4")) }
        return Exported(frames, spans.single { it.index == Storyboard.Index(1, 0) }.transitionStartFrame)
    }

    private fun difference(a: RenderedFrame, b: RenderedFrame): Long {
        var sum = 0L
        for (i in a.rgba.indices step 4) sum += abs((a.rgba[i].toInt() and 0xFF) - (b.rgba[i].toInt() and 0xFF))
        return sum
    }

    /** Width of what shows on the middle row of the stage, at half of its brightness, so a fade does not change it. */
    private fun RenderedFrame.shownWidth(): Int {
        val row = (0 until width).map { pixelRgba(it, height / 2)[0] }
        val half = row.max() / 2
        return if (half == 0) 0 else row.count { it > half }
    }

    private fun assertLeavesInMotion(node: NodeSpec, type: TransitionType, what: String) {
        val looped = export(deck(node, type))
        val once = export(deck(playedOnce(node), type))
        assertEquals(once.frames.size, looped.frames.size, "$what: a loop does not change the length")
        assertEquals(once.cross, looped.cross, "$what: the slide leaves at the same time")
        val held = looped.frames[looped.cross - 1]
        val toRest = difference(once.frames[looped.cross], held)
        assertTrue(toRest > 10_000, "$what: the hold ends away from the resting look ($toRest)")
        val step = difference(looped.frames[looped.cross], held)
        assertTrue(step * 3 < toRest, "$what: no jump when the slide starts to leave (step $step, to rest $toRest)")
        val mid = looped.cross + 8
        val fromRest = difference(looped.frames[mid], once.frames[mid])
        assertTrue(fromRest * 5 > toRest, "$what: the loop still plays in the transition ($fromRest, to rest $toRest)")
    }

    @Test
    fun `a loop goes on without a jump while its slide dissolves`() {
        assertLeavesInMotion(box(), TransitionType.Dissolve, "whole node")
        assertLeavesInMotion(depthStack(), TransitionType.Dissolve, "repeat copies")
        assertLeavesInMotion(letters(), TransitionType.Dissolve, "text by letter")
    }

    @Test
    fun `an element that leaves in a Magic Move goes on without a jump`() {
        assertLeavesInMotion(box(), TransitionType.MagicMove, "whole node")
        assertLeavesInMotion(depthStack(), TransitionType.MagicMove, "repeat copies")
        assertLeavesInMotion(letters(), TransitionType.MagicMove, "text by letter")
    }

    @Test
    fun `loops in a container go on in a dissolve and in a Magic Move`() {
        val own = group(builds = emptyList(), child = box(x = 20.0, y = 20.0))
        val byChild = group(builds = listOf(loop(by = DeliveryBy.Child)), child = box(builds = emptyList(), x = 20.0, y = 20.0))
        for (type in listOf(TransitionType.Dissolve, TransitionType.MagicMove)) {
            assertLeavesInMotion(own, type, "$type, loop of a child")
            assertLeavesInMotion(byChild, type, "$type, loop by child")
        }
    }

    @Test
    fun `a loop is not cut at the frame while its element fades out in a Magic Move`() {
        for ((what, node) in listOf("root element" to box(), "child of a group" to tightGroup())) {
            val exported = export(deck(node, TransitionType.MagicMove))
            for (offset in listOf(0, 1, 5, 10)) {
                val width = exported.frames[exported.cross + offset].shownWidth()
                assertTrue(width > 105, "$what: the pulse is wider than the frame $offset frames into the move ($width)")
            }
        }
    }

    @Test
    fun `the loop moves during the transition and every export has the same frames`() {
        for (type in listOf(TransitionType.Dissolve, TransitionType.MagicMove)) {
            val first = export(deck(box(), type))
            val start = first.frames[first.cross].shownWidth()
            val later = first.frames[first.cross + 12].shownWidth()
            assertTrue(start > 130, "$type: the slide leaves at the top of the pulse ($start)")
            assertTrue(later in 103..start - 3, "$type: the pulse goes down while the slide leaves ($start, then $later)")
            val second = export(deck(box(), type))
            assertEquals(first.frames.size, second.frames.size)
            for (i in first.frames.indices) {
                assertTrue(first.frames[i].rgba.contentEquals(second.frames[i].rgba), "$type: frame $i is the same in every export")
            }
        }
    }

    private class Clock {
        val ms = mutableLongStateOf(0L)
    }

    private fun live(
        document: DeckDocument,
        clock: Clock = Clock(),
        reducedMotion: Boolean = false,
        playheadMs: Long? = null,
    ) = DocumentStageHarness(
        document,
        initialConfig = config(reducedMotion),
        existingSession = RenderSession.forPresent(
            documentProvider = { document },
            freeClockMillis = { clock.ms.longValue },
            masterPlayheadMillis = { playheadMs },
        ),
    )

    private fun DocumentStageHarness.setClock(clock: Clock, ms: Long): RenderedFrame {
        onUiThread {
            clock.ms.longValue = ms
            Snapshot.sendApplyNotifications()
        }
        return settle(2)
    }

    /** The middle of the transition between the two slides, played in [direction]. */
    private fun DocumentStageHarness.midCross(direction: AdvanceDirection): RenderedFrame {
        val cross = crossFromStateIndex(0)
        return advanceAndCaptureAt(direction, 0.5f, matchSegment = { from, to -> minOf(from, to) == cross }).first
    }

    /** Slide `a` held on its last step for 500 ms, then the middle of the transition to slide `b`. */
    private fun midAfterHold(document: DeckDocument, reducedMotion: Boolean = false): RenderedFrame {
        val clock = Clock()
        return live(document, clock, reducedMotion).use { h ->
            h.advanceToRest(AdvanceDirection.Forward)
            h.setClock(clock, 500L)
            h.midCross(AdvanceDirection.Forward)
        }
    }

    @Test
    fun `a live advance keeps the held time and going back shows the slide at rest`() {
        for (type in listOf(TransitionType.Dissolve, TransitionType.MagicMove)) {
            val clock = Clock()
            live(deck(box(), type), clock).use { h ->
                h.advanceToRest(AdvanceDirection.Forward)
                assertTrue(h.setClock(clock, 500L).shownWidth() > 130, "$type: the held loop plays")
                val leaving = h.midCross(AdvanceDirection.Forward).shownWidth()
                assertTrue(leaving > 130, "$type: the leaving loop keeps its time ($leaving)")
                h.setClock(clock, 1000L)
                val back = h.midCross(AdvanceDirection.Backward).shownWidth()
                assertTrue(back in 98..102, "$type: the slide comes back at rest ($back)")
            }
        }
    }

    @Test
    fun `stills, a scrubbed transition and reduced motion show the loop at rest`() {
        for (type in listOf(TransitionType.Dissolve, TransitionType.MagicMove)) {
            val looped = deck(box(), type)
            val once = deck(playedOnce(box()), type)
            fun scrubbed(document: DeckDocument): RenderedFrame = live(document, Clock().also { it.ms.longValue = 700L }, playheadMs = 0L)
                .use { h -> h.seekSegment(h.crossFromStateIndex(0), 0.5f) }
            fun still(document: DeckDocument): RenderedFrame = DocumentStageHarness(document, initialConfig = config(), purpose = RenderPurpose.Still)
                .use { h -> h.seekSegment(h.crossFromStateIndex(0), 0.5f) }
            assertFramesEqual(scrubbed(once), scrubbed(looped), "$type: Timeline scrubbing")
            assertFramesEqual(still(once), still(looped), "$type: still")
            assertFramesEqual(midAfterHold(once, reducedMotion = true), midAfterHold(looped, reducedMotion = true), "$type: reduced motion")
        }
    }
}

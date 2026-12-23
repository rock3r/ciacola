package dev.bnorm.storyboard.easel.export

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.SceneFormat
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.LocalExportEmittedFrameIndex
import java.awt.EventQueue
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class OffscreenSceneThreadTest {

    private class CountingSink : VideoFrameSink {
        var frames = 0
        var finished = false

        override suspend fun writeFrame(rgbaBytes: ByteArray) {
            frames++
        }

        override suspend fun finish() {
            finished = true
        }

        override fun abort() = Unit
    }

    @Test
    fun invokeAndWaitRunsOnTheEventThreadAndRethrows() {
        assertFalse(EventQueue.isDispatchThread())
        assertTrue(OffscreenSceneThread.invokeAndWait { EventQueue.isDispatchThread() })
        assertEquals(42, OffscreenSceneThread.invokeAndWait { 42 })
        val error = assertFailsWith<IllegalStateException> {
            OffscreenSceneThread.invokeAndWait<Unit> { error("boom") }
        }
        assertEquals("boom", error.message)
        // Nested calls run in place instead of deadlocking on the event queue.
        assertEquals(7, OffscreenSceneThread.invokeAndWait { OffscreenSceneThread.invokeAndWait { 7 } })
    }

    @Test
    fun headlessVideoExportComposesAndLaysOutOnTheEventThread() {
        val compositionThreads = CopyOnWriteArrayList<Boolean>()
        val layoutThreads = CopyOnWriteArrayList<Boolean>()
        val deck = Storyboard.build(title = "ThreadProbe", format = SceneFormat(IntSize(32, 18), Density(1f))) {
            scene(frames = listOf(0, 1)) {
                compositionThreads += EventQueue.isDispatchThread()
                Box(
                    Modifier.fillMaxSize().layout { measurable, constraints ->
                        layoutThreads += EventQueue.isDispatchThread()
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    },
                )
            }
        }
        val sink = CountingSink()
        val exporter = StoryboardVideoExporter(
            fps = 30,
            beatHoldMillis = 100L,
            ffmpegChecker = { true },
            sinkFactory = { _, _, _, _ -> sink },
        )
        val dir = Files.createTempDirectory("offscreen-scene-thread")
        try {
            // Like the command-line export: a plain thread that is not the event thread.
            runBlocking(Dispatchers.Default) { exporter.exportAsMp4(deck, dir.resolve("probe.mp4")) }
        } finally {
            dir.deleteRecursively()
        }

        assertNull(exporter.status, "Export must finish cleanly: ${(exporter.status as? ExportStatus.Failed)?.message}")
        assertTrue(sink.finished)
        assertTrue(compositionThreads.isNotEmpty() && layoutThreads.isNotEmpty())
        assertTrue(compositionThreads.all { it }, "Every composition must run on the event thread: $compositionThreads")
        assertTrue(layoutThreads.all { it }, "Every layout pass must run on the event thread: $layoutThreads")
    }

    private class ReadProbe(var state: State<Int>, var heardOnEventThread: MutableList<Boolean>) :
        Modifier.Node(), ObserverModifierNode {
        override fun onAttach() {
            observeReads { state.value }
        }

        override fun onObservedReadsChanged() {
            heardOnEventThread += EventQueue.isDispatchThread()
        }
    }

    private data class ReadProbeElement(val state: State<Int>, val heardOnEventThread: MutableList<Boolean>) :
        ModifierNodeElement<ReadProbe>() {
        override fun create() = ReadProbe(state, heardOnEventThread)

        override fun update(node: ReadProbe) {
            node.state = state
            node.heardOnEventThread = heardOnEventThread
        }
    }

    /**
     * Another thread applies a snapshot while the event thread lays out a frame, like a deck that saves
     * during an export. The exported scene must hear of it on the event thread, after that layout.
     */
    @Test
    fun aSnapshotAppliedOnAnotherThreadInvalidatesTheExportedSceneOnTheEventThread() {
        val state = mutableIntStateOf(0)
        val heard = CopyOnWriteArrayList<Boolean>()
        val heardDuringLayout = CopyOnWriteArrayList<Boolean>()
        val applied = AtomicBoolean(false)
        val deck = Storyboard.build(title = "ApplyProbe", format = SceneFormat(IntSize(32, 18), Density(1f))) {
            scene(frames = listOf(0)) {
                Box(
                    Modifier.fillMaxSize().then(ReadProbeElement(state, heard)).layout { measurable, constraints ->
                        if (applied.compareAndSet(false, true)) {
                            thread(isDaemon = true) { Snapshot.withMutableSnapshot { state.intValue++ } }.join(5_000)
                            heardDuringLayout += heard
                        }
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    },
                )
            }
        }
        val sink = CountingSink()
        val exporter = StoryboardVideoExporter(
            fps = 30,
            beatHoldMillis = 200L,
            ffmpegChecker = { true },
            sinkFactory = { _, _, _, _ -> sink },
        )
        val dir = Files.createTempDirectory("offscreen-scene-apply")
        try {
            runBlocking(Dispatchers.Default) { exporter.exportAsMp4(deck, dir.resolve("apply.mp4")) }
        } finally {
            dir.deleteRecursively()
        }

        assertNull(exporter.status, "Export must finish cleanly: ${(exporter.status as? ExportStatus.Failed)?.message}")
        assertTrue(applied.get())
        assertEquals(emptyList(), heardDuringLayout.toList(), "Nothing may invalidate the scene in the middle of its layout")
        assertEquals(listOf(true), heard.toList())
    }

    /**
     * Reproduces the race behind "Inserted child N without valid parent index". Each frame replaces
     * many layout nodes (so removals fragment Compose's rect list) and then places a slow layout.
     * Placing nodes schedules Compose's delayed rect callback on the event thread. A slow layout
     * lets that callback run, and it compacts the rect list while new children are inserted.
     * When the frame runs on another thread, the two overlap and the export fails.
     */
    @Test
    fun slowChurningLayoutsExportWithoutRectListErrors() {
        val deck = Storyboard.build(title = "RectChurn", format = SceneFormat(IntSize(64, 36), Density(1f))) {
            scene(frames = listOf(0)) {
                val frame = (LocalExportEmittedFrameIndex.current ?: 0L).toInt()
                Box(Modifier.fillMaxSize()) {
                    key(frame) {
                        repeat(CHURN_NODES) { Box(Modifier.size(1.dp)) }
                        SlowLayout {
                            repeat(CHURN_NODES) { Box(Modifier.size(1.dp)) }
                        }
                    }
                }
            }
        }
        val sink = CountingSink()
        val exporter = StoryboardVideoExporter(
            fps = 30,
            beatHoldMillis = 2_000L,
            ffmpegChecker = { true },
            sinkFactory = { _, _, _, _ -> sink },
        )
        val dir = Files.createTempDirectory("offscreen-scene-churn")
        try {
            runBlocking(Dispatchers.Default) { exporter.exportAsMp4(deck, dir.resolve("churn.mp4")) }
        } finally {
            dir.deleteRecursively()
        }

        assertNull(exporter.status, "Export must finish cleanly: ${(exporter.status as? ExportStatus.Failed)?.message}")
        assertEquals(60, sink.frames)
    }

    @Composable
    private fun SlowLayout(content: @Composable () -> Unit) {
        Layout(content) { measurables, constraints ->
            val placeables = measurables.map { it.measure(constraints) }
            layout(constraints.maxWidth, constraints.maxHeight) {
                placeables.forEachIndexed { i, placeable ->
                    // Spread the inserts over more than Compose's 16 ms callback delay.
                    if (i % SLOW_EVERY == 0) Thread.sleep(1)
                    placeable.place(0, 0)
                }
            }
        }
    }

    private companion object {
        const val CHURN_NODES = 400
        const val SLOW_EVERY = 16
    }
}

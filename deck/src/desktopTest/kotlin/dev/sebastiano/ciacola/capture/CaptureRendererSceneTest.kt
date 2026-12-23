package dev.sebastiano.ciacola.capture

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import dev.bnorm.storyboard.Frame
import dev.bnorm.storyboard.SceneFormat
import dev.bnorm.storyboard.Storyboard
import java.awt.EventQueue
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CaptureRendererSceneTest {

    private val format = SceneFormat(IntSize(32, 18), Density(1f))

    private fun frameAt(stateIndex: Int) = PlannedFrame(
        seek = CaptureSeek(stateIndex, 0f),
        mountClockMs = 0L,
        clockMs = 0L,
        moment = CaptureMoment(
            slideNumber = 1, slideId = "s", beat = 0, phase = "rest", atMs = 0, transitionMs = 0, timeMs = 0, loopMs = 0L,
        ),
    )

    @Test
    fun `a slide that crashes fails the capture instead of repeating the frame before it`() {
        val deck = Storyboard.build(title = "CaptureCrash", format = format) {
            scene(frames = listOf(0, 1)) {
                val target = transition.targetState
                check(target !is Frame.Value || target.value < 1) { "broken slide" }
                Box(Modifier.fillMaxSize().background(Color.Red))
            }
        }
        CaptureRenderer(deck, 32, 18).use { renderer ->
            renderer.captureRgba(frameAt(0))
            val error = assertFailsWith<IOException> { renderer.captureRgba(frameAt(1)) }
            assertTrue("broken slide" in error.message.orEmpty(), error.message)
        }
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

    /** The same probe as the exporter's `OffscreenSceneThreadTest`. */
    @Test
    fun `a snapshot applied on another thread reaches the captured scene on the event thread`() {
        val state = mutableIntStateOf(0)
        val heard = CopyOnWriteArrayList<Boolean>()
        val heardDuringLayout = CopyOnWriteArrayList<Boolean>()
        val applied = AtomicBoolean(false)
        val deck = Storyboard.build(title = "CaptureApply", format = format) {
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
        CaptureRenderer(deck, 32, 18).use { it.captureRgba(frameAt(0)) }
        assertTrue(applied.get())
        assertEquals(emptyList(), heardDuringLayout.toList(), "Nothing may invalidate the scene in the middle of its layout")
        assertTrue(heard.all { it }, "Every invalidation must be on the event thread: $heard")
    }
}

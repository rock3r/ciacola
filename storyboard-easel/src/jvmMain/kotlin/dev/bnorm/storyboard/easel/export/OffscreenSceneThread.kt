package dev.bnorm.storyboard.easel.export

import java.awt.EventQueue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.jetbrains.skiko.MainUIDispatcher

/**
 * Runs offscreen Compose scene work (`ImageComposeScene` and friends) on the AWT event thread.
 *
 * Compose desktop posts delayed layout-rect callbacks (`RectManager.dispatchCallbacks`) to
 * [MainUIDispatcher], which is the AWT event thread. A layout pass schedules one of these
 * callbacks and cancels it when the pass ends. When the pass takes longer than the delay, for
 * example under CPU load, the callback runs anyway. If the scene lays out on another thread, the
 * callback then changes the scene's rect list in the middle of that layout. Compose fails with
 * errors such as "Inserted child N without valid parent index" or "LayoutNode N not found in
 * RectList".
 *
 * Studio already drives its scenes from the event thread. Headless callers, such as command-line
 * tools that start on the main thread, use these helpers to do the same.
 */
object OffscreenSceneThread {
    /**
     * The dispatcher for offscreen scenes. On the AWT event thread it runs work in place, like
     * `Dispatchers.Unconfined`. From any other thread it posts the work to the event thread.
     *
     * Do not give a scene `Dispatchers.Unconfined`: it runs the scene's work on the thread that asks
     * for it. When a background thread applies a snapshot, that thread then invalidates the scene
     * while the event thread lays it out or draws it ("Detected multithreaded access to
     * SnapshotStateObserver"). The snapshot need not be about the scene: applying any snapshot also
     * announces the writes that the event thread has not announced yet.
     */
    val dispatcher: CoroutineDispatcher = EventThreadDispatcher

    private object EventThreadDispatcher : CoroutineDispatcher() {
        override fun isDispatchNeeded(context: CoroutineContext): Boolean = !EventQueue.isDispatchThread()

        override fun dispatch(context: CoroutineContext, block: Runnable) = EventQueue.invokeLater(block)
    }

    /** Runs [block] on the AWT event thread and waits for it, rethrowing what it throws. */
    fun <T> invokeAndWait(block: () -> T): T {
        if (EventQueue.isDispatchThread()) return block()
        var result: Result<T>? = null
        EventQueue.invokeAndWait { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    /**
     * Runs the suspending [block] on the AWT event thread, the way Studio's export coroutines run.
     * Other event-thread work, including Compose's delayed callbacks, runs only while [block] is
     * suspended, so it cannot overlap a frame. When the caller already is on the event thread,
     * [block] runs in place.
     */
    suspend fun <T> run(block: suspend CoroutineScope.() -> T): T =
        if (EventQueue.isDispatchThread()) coroutineScope(block) else withContext(MainUIDispatcher, block)
}

package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import java.awt.EventQueue
import javax.swing.Timer
import kotlinx.coroutines.Dispatchers

/**
 * The offscreen Compose scenes that all deck check engines share: one scene for each size and density.
 *
 * Creating an [ImageComposeScene] takes about 40 ms on the AWT event thread. Before, each engine created
 * its own scene, and Studio creates a new engine for each deck that it opens. So the first check after
 * every deck switch paid for a new scene, and the UI thread stopped for that time.
 *
 * Threading: every call that touches a scene runs on the AWT event thread. The backdrop renderer already
 * renders there (see [OffscreenSceneThread]), because Compose posts layout callbacks to that thread. One
 * thread serializes all engines: the full-deck check thread and a single-slide check each wait in
 * [OffscreenSceneThread.invokeAndWait] until the other render has finished. [withScene] checks this.
 *
 * Lifetime: a scene is created on its first use. It is closed when no engine has used it for
 * [IDLE_CLOSE_MS], when a render in it fails, or when [closeAll] runs on app exit. Each scene holds a
 * raster surface of `width * height * 4` bytes and the composition of the last slide that it rendered.
 */
internal object LintBackdropSceneHost {

    /** How long a scene can stay unused before it is closed. */
    const val IDLE_CLOSE_MS: Int = 5 * 60 * 1000

    data class SceneSpec(val width: Int, val height: Int, val density: Float)

    private class SharedScene(val spec: SceneSpec) {
        val content = mutableStateOf<(@Composable () -> Unit)?>(null)
        val epoch = mutableIntStateOf(0)

        @OptIn(ExperimentalComposeUiApi::class)
        val scene = ImageComposeScene(
            width = spec.width,
            height = spec.height,
            density = Density(spec.density),
            coroutineContext = Dispatchers.Unconfined,
        ) {
            val current = content.value
            if (current != null) {
                // A new epoch disposes the previous slide, so no state leaks from one render to the next.
                key(epoch.intValue) { current() }
            }
        }
    }

    // Read and written on the AWT event thread only.
    private val scenes = LinkedHashMap<SceneSpec, SharedScene>()
    private var idleTimer: Timer? = null

    @Volatile
    private var liveSurfaceBytes: Long = 0L

    /** How many scenes were created since the app started. Tests use it to see that engines share a scene. */
    @Volatile
    var scenesCreated: Int = 0
        private set

    /** The raster memory of the open scenes. It is shared by all engines. */
    fun estimatedBytes(): Long = liveSurfaceBytes

    /**
     * Shows [content] in the shared scene for [spec] as a new composition, then runs [block] on that scene.
     * It must run on the AWT event thread. When [block] throws, the scene is closed, so the next call
     * starts from a new scene.
     */
    fun <T> withScene(spec: SceneSpec, content: @Composable () -> Unit, block: (ImageComposeScene) -> T): T {
        check(EventQueue.isDispatchThread()) { "Shared check scenes are used on the AWT event thread only" }
        val shared = scenes[spec] ?: SharedScene(spec).also {
            scenes[spec] = it
            scenesCreated++
            updateSurfaceBytes()
        }
        try {
            shared.content.value = content
            shared.epoch.intValue++
            Snapshot.sendApplyNotifications()
            return block(shared.scene)
        } catch (failure: Throwable) {
            close(spec)
            throw failure
        } finally {
            restartIdleTimer()
        }
    }

    /** Closes every shared scene. Studio calls it on exit; a later check creates a new scene. */
    fun closeAll() {
        runCatching {
            OffscreenSceneThread.invokeAndWait {
                idleTimer?.stop()
                for (spec in scenes.keys.toList()) close(spec)
            }
        }
    }

    private fun close(spec: SceneSpec) {
        val shared = scenes.remove(spec) ?: return
        shared.content.value = null
        runCatching { shared.scene.close() }
        updateSurfaceBytes()
    }

    private fun updateSurfaceBytes() {
        liveSurfaceBytes = scenes.keys.sumOf { it.width.toLong() * it.height.toLong() * 4L }
    }

    private fun restartIdleTimer() {
        val timer = idleTimer ?: Timer(IDLE_CLOSE_MS) { for (spec in scenes.keys.toList()) close(spec) }
            .apply { isRepeats = false }
            .also { idleTimer = it }
        timer.restart()
    }
}

/**
 * Closes the offscreen scenes that all deck check engines share. Call it on app exit. A check that runs
 * later creates a new scene.
 */
fun closeSharedDeckCheckScenes() {
    LintBackdropSceneHost.closeAll()
}

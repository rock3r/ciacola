package dev.sebastiano.ciacola.decks

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.hasInvalidations
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Color
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface
import org.jetbrains.skiko.ExperimentalSkikoApi
import org.jetbrains.skiko.graphicapi.DirectXOffscreenContext
import org.jetbrains.skiko.graphicapi.MetalOffscreenContext

/** Where the headless playback check draws each frame. */
internal enum class PlaybackBackend(val id: String) {
    /** CPU raster through `ImageComposeScene`. Works everywhere, so it is the default. */
    Raster("raster"),

    /** Offscreen GPU render target (Metal on macOS, Direct3D on Windows), like the app's window. */
    Gpu("gpu"),
    ;

    companion object {
        fun parse(value: String): PlaybackBackend =
            entries.firstOrNull { it.id.equals(value.trim(), ignoreCase = true) }
                ?: error("Invalid --playback-backend value: '$value' (expected raster or gpu)")
    }
}

/** Draws one Compose scene frame by frame for the playback profiler. */
internal interface PlaybackFrameRenderer : AutoCloseable {
    /** Human-readable backend label for reports, for example `raster` or `gpu (Metal)`. */
    val label: String

    fun hasInvalidations(): Boolean

    /**
     * Renders one frame and returns how long its work took, in nanoseconds. The time covers only
     * the frame's own work, and it ends after that work is complete on this backend.
     */
    fun renderFrame(nanoTime: Long): Long
}

/** Renderer the profiler used, plus why it fell back to raster when GPU was requested. */
internal class PlaybackRendererSelection(
    val renderer: PlaybackFrameRenderer,
    val fallbackReason: String?,
)

@OptIn(ExperimentalComposeUiApi::class)
internal fun createPlaybackFrameRenderer(
    requested: PlaybackBackend,
    widthPx: Int,
    heightPx: Int,
    density: Density,
    gpuContextFactory: () -> OffscreenGpuContext = { OffscreenGpuContext.forHost() },
    content: @Composable () -> Unit,
): PlaybackRendererSelection {
    fun raster(fallbackReason: String?) =
        PlaybackRendererSelection(RasterPlaybackFrameRenderer(widthPx, heightPx, density, content), fallbackReason)

    if (requested == PlaybackBackend.Raster) return raster(null)
    val ctx = try {
        OffscreenSceneThread.invokeAndWait(gpuContextFactory)
    } catch (t: Throwable) {
        return raster("GPU offscreen context unavailable (${t.javaClass.simpleName}: ${t.message})")
    }
    return try {
        val renderer = OffscreenSceneThread.invokeAndWait { GpuPlaybackFrameRenderer(ctx, widthPx, heightPx, density, content) }
        PlaybackRendererSelection(renderer, null)
    } catch (t: Throwable) {
        OffscreenSceneThread.invokeAndWait { ctx.close() }
        raster("GPU render target unavailable (${t.javaClass.simpleName}: ${t.message})")
    }
}

/** A Skia [DirectContext] backed by an offscreen GPU device that this object owns. */
internal class OffscreenGpuContext(
    val apiLabel: String,
    val directContext: DirectContext,
    private val onClose: () -> Unit,
) : AutoCloseable {
    override fun close() = onClose()

    companion object {
        /**
         * Opens the host's offscreen GPU backend. Throws when the OS has none that keeps its
         * context current for the caller's whole lifetime (Linux OpenGL only does so per block).
         */
        @OptIn(ExperimentalSkikoApi::class)
        fun forHost(osName: String = System.getProperty("os.name").orEmpty()): OffscreenGpuContext {
            val os = osName.lowercase()
            return when {
                os.contains("mac") -> MetalOffscreenContext().let { OffscreenGpuContext("Metal", it.directContext, it::close) }
                os.contains("windows") -> DirectXOffscreenContext().let { OffscreenGpuContext("Direct3D", it.directContext, it::close) }
                else -> error("no offscreen GPU backend for the playback check on '$osName'")
            }
        }
    }
}

/**
 * Renders with a plain [ImageComposeScene]. Like [GpuPlaybackFrameRenderer], it runs every scene
 * call on the AWT event thread, where Compose runs the scene's delayed layout-rect callbacks.
 */
@OptIn(ExperimentalComposeUiApi::class)
private class RasterPlaybackFrameRenderer(
    widthPx: Int,
    heightPx: Int,
    density: Density,
    content: @Composable () -> Unit,
) : PlaybackFrameRenderer {
    private val scene = OffscreenSceneThread.invokeAndWait {
        ImageComposeScene(
            width = widthPx,
            height = heightPx,
            density = density,
            coroutineContext = Dispatchers.Unconfined,
            content = content,
        )
    }

    override val label: String = PlaybackBackend.Raster.id

    override fun hasInvalidations(): Boolean = OffscreenSceneThread.invokeAndWait { scene.hasInvalidations() }

    override fun renderFrame(nanoTime: Long): Long = OffscreenSceneThread.invokeAndWait {
        val t0 = System.nanoTime()
        val image = scene.render(nanoTime)
        val workNanos = System.nanoTime() - t0
        image.close()
        workNanos
    }

    override fun close() = OffscreenSceneThread.invokeAndWait { scene.close() }
}

/**
 * Mirrors `ImageComposeScene.render`, but draws into a GPU render target and waits for the GPU
 * to finish the frame, so GPU time is part of the measured wall time.
 *
 * Compose desktop runs the scene's delayed layout-rect callbacks on the AWT event thread, so
 * every scene and GPU call here also runs there. Otherwise a callback can run during a frame's
 * layout on another thread and corrupt the scene's rect list.
 */
@OptIn(InternalComposeUiApi::class)
private class GpuPlaybackFrameRenderer(
    private val gpu: OffscreenGpuContext,
    widthPx: Int,
    heightPx: Int,
    density: Density,
    content: @Composable () -> Unit,
) : PlaybackFrameRenderer {
    private val surface: Surface =
        Surface.makeRenderTarget(gpu.directContext, false, ImageInfo.makeN32Premul(widthPx, heightPx))
            ?: error("Failed to create a ${widthPx}x$heightPx ${gpu.apiLabel} render target")
    private val canvas = surface.canvas.asComposeCanvas()
    private val frameRecomposer = FrameRecomposer(Dispatchers.Unconfined)
    private val scene = CanvasLayersComposeScene(
        frameRecomposer = frameRecomposer,
        density = density,
        size = IntSize(widthPx, heightPx),
        platformContext = SizedPlatformContext(IntSize(widthPx, heightPx), density),
    ).also { it.setContent(content = content) }

    override val label: String = "${PlaybackBackend.Gpu.id} (${gpu.apiLabel})"

    override fun hasInvalidations(): Boolean = OffscreenSceneThread.invokeAndWait { frameRecomposer.hasPendingWork() || scene.hasInvalidations() }

    override fun renderFrame(nanoTime: Long): Long = OffscreenSceneThread.invokeAndWait {
        val t0 = System.nanoTime()
        surface.canvas.clear(Color.TRANSPARENT)
        frameRecomposer.performFrame(nanoTime)
        scene.measureAndLayout()
        scene.draw(canvas)
        gpu.directContext.flushAndSubmit(surface, syncCpu = true)
        System.nanoTime() - t0
    }

    override fun close() = OffscreenSceneThread.invokeAndWait {
        try {
            scene.close()
            frameRecomposer.close()
            surface.close()
        } finally {
            gpu.close()
        }
    }
}

/** Focused window with the stage size, matching what `ImageComposeScene` reports. */
@OptIn(InternalComposeUiApi::class)
private class SizedPlatformContext(size: IntSize, density: Density) : PlatformContext.Empty() {
    override val windowInfo: WindowInfo = object : WindowInfo {
        override val isWindowFocused: Boolean = true
        override val containerSize: IntSize = size
        override val containerDpSize: DpSize =
            with(density) { DpSize((size.width / this.density).dp, (size.height / this.density).dp) }
    }
}

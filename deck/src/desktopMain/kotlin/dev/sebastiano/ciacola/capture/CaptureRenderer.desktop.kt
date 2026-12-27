package dev.sebastiano.ciacola.capture

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.LocalExportEmittedFrameIndex
import dev.bnorm.storyboard.easel.LocalExportFps
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.export.OffscreenSceneFailure
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.render.LocalStagePicker
import dev.sebastiano.ciacola.document.render.StagePicker
import dev.sebastiano.ciacola.document.render.elementsAt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo

private const val MAX_SEEK_FRAMES = 400
private const val MAX_SETTLE_FRAMES = 3
private const val FRAME_STEP_NANOS = 16_000_000L

/**
 * Renders one storyboard offscreen at chosen Animatic positions and loop-clock times.
 *
 * Each instance owns its own scene, so several renderers can live in one JVM. Scene work runs on
 * the AWT event thread (see [OffscreenSceneThread]); call this class from any other thread.
 *
 * Loops run on the video-export clock, set to deck time: frame index `n` at 1000 fps is `n`
 * milliseconds. The render session gives each loop its origin on that clock, so a loop keeps its
 * phase when a seek rebuilds the scene. Positions are reached with [Animatic.seekToSegment], the
 * same seek Studio's Timeline uses.
 */
@OptIn(ExperimentalComposeUiApi::class)
internal class CaptureRenderer(
    storyboard: Storyboard,
    val width: Int,
    val height: Int,
    /** Set to answer [pick]. */
    private val picker: StagePicker? = null,
) : AutoCloseable {

    private var deckClockMs by mutableLongStateOf(0L)
    private lateinit var animatic: Animatic
    private lateinit var scope: CoroutineScope
    private val sceneFailure = OffscreenSceneFailure()
    private val scene: ImageComposeScene
    private val info = ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
    private val bitmap = Bitmap().apply { allocPixels(info) }
    private var tick = 0L
    private var lastSeek: CaptureSeek? = null

    init {
        scene = OffscreenSceneThread.invokeAndWait {
            val created = ImageComposeScene(
                width = width,
                height = height,
                density = storyboard.format.density,
                coroutineContext = OffscreenSceneThread.dispatcher + sceneFailure,
            ) {
                scope = rememberCoroutineScope()
                val a = rememberAnimatic(storyboard = { storyboard })
                animatic = a
                CompositionLocalProvider(
                    LocalExportEmittedFrameIndex provides deckClockMs,
                    LocalExportFps provides 1_000,
                    LocalStagePicker provides picker,
                ) {
                    Easel(a, mode = SceneMode.Preview)
                }
            }
            created.render(nextNanos()).close()
            settle(created)
            created
        }
    }

    private fun nextNanos(): Long = (tick++) * FRAME_STEP_NANOS

    private fun settle(target: ImageComposeScene = scene) {
        var passes = 0
        while (target.hasInvalidations() && passes++ < MAX_SETTLE_FRAMES) {
            target.render(nextNanos()).close()
        }
    }

    /**
     * Seeks to [PlannedFrame.seek] (when it differs from the last one) with the deck clock at
     * [PlannedFrame.mountClockMs], moves the clock to [PlannedFrame.clockMs], and returns the
     * frame as RGBA bytes.
     */
    fun captureRgba(frame: PlannedFrame): ByteArray = OffscreenSceneThread.invokeAndWait {
        val seek = frame.seek
        if (seek != lastSeek) {
            setClock(frame.mountClockMs)
            val job = scope.launch { animatic.seekToSegment(seek.stateIndex, seek.fraction, rebuildScene = true) }
            var frames = 0
            while (!job.isCompleted && frames++ < MAX_SEEK_FRAMES) {
                scene.render(nextNanos()).close()
            }
            check(job.isCompleted) { "Seeking to state ${seek.stateIndex} at ${seek.fraction} did not finish" }
            scene.render(nextNanos()).close()
            settle()
            lastSeek = seek
        }
        setClock(frame.clockMs)
        scene.render(nextNanos()).close()
        settle()
        val image = scene.render(nextNanos())
        try {
            sceneFailure.throwIfFailed()
            check(image.readPixels(bitmap, 0, 0)) { "Could not read the rendered frame" }
            bitmap.readPixels(info, width * 4, 0, 0) ?: error("Could not read the rendered frame's pixels")
        } finally {
            image.close()
        }
    }

    /** What the frame that [captureRgba] just returned as [rgba] shows at [point]. */
    fun pick(point: PickPoint, rgba: ByteArray): CapturePick {
        val stagePicker = checkNotNull(picker) { "This renderer has no picker" }
        val result = OffscreenSceneThread.invokeAndWait { stagePicker.elementsAt(point.toOffset()) }
        return capturePick(point, result, rgba, width, height)
    }

    fun encodePng(rgba: ByteArray): ByteArray =
        SkiaImage.makeRaster(info, rgba, width * 4).use { raster ->
            raster.encodeToData(EncodedImageFormat.PNG)?.bytes ?: error("Could not encode the frame as PNG")
        }

    private fun setClock(ms: Long) {
        if (deckClockMs != ms) {
            deckClockMs = ms
            Snapshot.sendApplyNotifications()
        }
    }

    override fun close() {
        OffscreenSceneThread.invokeAndWait {
            bitmap.close()
            scene.close()
        }
    }
}

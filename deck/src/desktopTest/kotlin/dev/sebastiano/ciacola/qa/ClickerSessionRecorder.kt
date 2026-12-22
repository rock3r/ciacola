package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeWindow
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Records the slides window and the Presenter window side by side under a [caption], into [folder].
 *
 * [record] keeps the size of its first frame, so it cannot follow a window that goes full screen. This
 * recorder scales every frame onto one fixed picture. It captures only the app's own windows, never the
 * desktop. Without `ffmpeg` it keeps the numbered frames instead of a video.
 */
internal class ClickerSessionRecorder(
    private val folder: File,
    private val slides: () -> ComposeWindow?,
    private val presenter: () -> ComposeWindow?,
) {
    @Volatile
    var caption: String = "Studio, before the first key"

    private val frames = File(folder, "frames")
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var job: Job? = null
    private var startedAt = 0L

    @Volatile
    private var frameCount = 0

    fun start() {
        frames.deleteRecursively()
        frames.mkdirs()
        startedAt = System.nanoTime()
        job = scope.launch {
            while (isActive) {
                try {
                    ImageIO.write(picture(), "jpg", File(frames, "%05d.jpg".format(frameCount)))
                    frameCount++
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (ignored: Exception) {
                    // A window that is opening, closing or changing size has no frame yet.
                }
                delay(FRAME_PAUSE_MS)
            }
        }
    }

    /** Saves the current picture as `clicker-session-[name].png`. */
    suspend fun still(name: String) {
        ImageIO.write(picture(), "png", File(folder, "clicker-session-$name.png"))
    }

    /** Ends the recording. Returns the video, or the folder of frames when it could not be made. */
    suspend fun stop(): File? {
        job?.cancelAndJoin()
        if (frameCount == 0) return null
        val seconds = (System.nanoTime() - startedAt) / 1_000_000_000.0
        val video = File(folder, "clicker-session.mp4")
        return try {
            runFfmpeg(
                "-y", "-framerate", "%.3f".format(Locale.ROOT, frameCount / seconds),
                "-i", File(frames, "%05d.jpg").path,
                "-r", "30", "-c:v", "libx264", "-crf", "20", "-pix_fmt", "yuv420p", "-movflags", "+faststart",
                video.path,
            )
            frames.deleteRecursively()
            video
        } catch (failure: Exception) {
            println("CLICKER no video: ${failure.message}")
            frames
        }
    }

    private suspend fun picture(): BufferedImage {
        val slidesImage = slides()?.let { screenshot(it, settleDelayMs = 0) }
        val presenterImage = presenter()?.let { screenshot(it, settleDelayMs = 0) }
        val picture = BufferedImage(PANEL_WIDTH * 2, CAPTION_HEIGHT + PANEL_HEIGHT, BufferedImage.TYPE_INT_RGB)
        val g = picture.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        // Grey, so a slides window that is blanked to black or white stands out.
        g.color = Color(0x4B5563)
        g.fillRect(0, 0, picture.width, picture.height)
        g.color = Color.WHITE
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 26)
        g.drawString(caption, 20, 38)
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 18)
        g.drawString("Slides window", 20, 70)
        g.drawString(if (presenterImage == null) "Presenter window: closed" else "Presenter window", PANEL_WIDTH + 20, 70)
        slidesImage?.let { g.drawFitted(it, 0) }
        presenterImage?.let { g.drawFitted(it, PANEL_WIDTH) }
        g.dispose()
        return picture
    }

    private fun Graphics2D.drawFitted(image: BufferedImage, left: Int) {
        val room = PANEL_WIDTH - 2 * PANEL_MARGIN
        val scale = min(room.toDouble() / image.width, (PANEL_HEIGHT - PANEL_MARGIN).toDouble() / image.height)
        val width = (image.width * scale).roundToInt()
        val height = (image.height * scale).roundToInt()
        drawImage(image, left + (PANEL_WIDTH - width) / 2, CAPTION_HEIGHT, width, height, null)
    }

    private companion object {
        const val PANEL_WIDTH = 960
        const val PANEL_HEIGHT = 620
        const val PANEL_MARGIN = 10
        const val CAPTION_HEIGHT = 80
        const val FRAME_PAUSE_MS = 80L
    }
}

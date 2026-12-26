package dev.bnorm.storyboard.easel.export

import dev.bnorm.storyboard.Storyboard
import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.dialogs.openFileSaver
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.extension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.yield
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

/** The file formats [StoryboardImageExporter] writes. The target file's extension picks one. */
enum class ImageExportFormat(val label: String) {
    Png("PNG"),
    Jpeg("JPEG");

    companion object {
        /** File extensions the save dialog offers. PNG comes first because it is the default. */
        val Extensions: Set<String> = linkedSetOf("png", "jpg", "jpeg")

        /** Extensions that say what a file is, for formats that are not exported. */
        private val OtherExtensions = setOf("webp", "gif", "bmp", "tif", "tiff", "heic", "avif", "svg", "pdf")

        /**
         * [Jpeg] for a `.jpg` or `.jpeg` file (in any case), otherwise [Png], also for a name such as
         * `Talk 2.0`. Throws an [IOException] for the extension of another format.
         */
        fun forPath(path: Path): ImageExportFormat = when (val extension = path.extension.lowercase()) {
            "jpg", "jpeg" -> Jpeg
            in OtherExtensions -> throw IOException("images cannot be saved as .$extension. Use a name that ends in .png or .jpg.")
            else -> Png
        }
    }
}

/** JPEG quality (0-100) of an exported image: high enough that slide text keeps clean edges. */
const val IMAGE_EXPORT_JPEG_QUALITY: Int = 92

/**
 * Exports one resting state of a storyboard (one slide at one build step) as a PNG or JPEG image,
 * at the storyboard's own size. It draws the frame the same way the PDF export draws a page (see
 * [renderStoryboardFrame]), and it shares [coordinator] with the other exporters, so only one
 * export runs at a time and a failure shows in the same export popup.
 *
 * [chooseTarget] asks where to write the file. It gets the suggested file name without an extension
 * and returns `null` when the user cancels. The default shows the native save dialog.
 */
class StoryboardImageExporter(
    private val coordinator: ExportCoordinator = ExportCoordinator(),
    private val chooseTarget: suspend (suggestedName: String) -> Path? = ::chooseImageExportTarget,
) {
    val status: ExportStatus? get() = coordinator.status

    /** `true` from the moment an export is requested (file dialog included) until it ends. */
    val isExporting: Boolean get() = coordinator.isExporting

    /** Clears an [ExportStatus.Failed] status. */
    fun dismissFailure() = coordinator.dismissFailure()

    /**
     * Asks for a target file and writes [frame] of [storyboard] to it, as PNG or JPEG by the file's
     * extension. Ignored while an export is running.
     */
    suspend fun export(storyboard: Storyboard, frame: Storyboard.Index, suggestedName: String = exportFileName(storyboard.title)) {
        coordinator.runExclusive(kind = KIND, failureMessage = ::failureMessage) { updateStatus ->
            val path = chooseTarget(suggestedName)
            if (path != null) {
                OffscreenSceneThread.run { exportLocked(storyboard, frame, path, updateStatus) }
            }
        }
    }

    /** Writes [frame] of [storyboard] to [path] without a save dialog. Ignored while an export is running. */
    suspend fun exportAsImage(storyboard: Storyboard, frame: Storyboard.Index, path: Path) {
        coordinator.runExclusive(kind = KIND, failureMessage = ::failureMessage) { updateStatus ->
            OffscreenSceneThread.run { exportLocked(storyboard, frame, path, updateStatus) }
        }
    }

    private fun failureMessage(e: Throwable): String =
        "Image export failed: ${exportErrorDetail(e)}"

    private suspend fun exportLocked(
        storyboard: Storyboard,
        frame: Storyboard.Index,
        path: Path,
        updateStatus: (ExportStatus?) -> Unit,
    ) {
        require(frame in storyboard.indices) { "${storyboard.title} has no state $frame" }
        val format = ImageExportFormat.forPath(path)
        val size = storyboard.format.size
        coordinator.reportStarted(
            path,
            "${format.label} of ${size.width}x${size.height}, scene ${frame.sceneIndex} frame ${frame.frameIndex}",
        )
        updateStatus(ExportStatus.Exporting(0f, "Rendering image…"))
        yield()
        // The scene composes on this (event) thread; encoding and writing the file do not.
        val image = renderStoryboardFrame(storyboard, frame)
        try {
            updateStatus(ExportStatus.Exporting(0.5f, "Saving ${format.label}…"))
            val bytes = runInterruptible(Dispatchers.Default) { encodeExportImage(image, format) }
            runInterruptible(Dispatchers.IO) { writeExportFile(path, bytes) }
        } finally {
            image.close()
        }
        updateStatus(null)
    }

    private companion object {
        const val KIND = "Image"
    }
}

/**
 * Encodes [image] as [format]. JPEG has no alpha channel, so the image is first drawn over an
 * opaque matte. The matte is the color of the image's top-left pixel when that pixel is opaque
 * (the slide's own background), and black otherwise.
 */
internal fun encodeExportImage(image: Image, format: ImageExportFormat): ByteArray = when (format) {
    ImageExportFormat.Png -> image.encodeToData(EncodedImageFormat.PNG)?.bytes
        ?: throw IOException("Unable to encode the image as PNG")
    ImageExportFormat.Jpeg -> Surface.makeRasterN32Premul(image.width, image.height).use { surface ->
        surface.canvas.clear(jpegMatte(image))
        surface.canvas.drawImage(image, 0f, 0f)
        surface.makeImageSnapshot().use { flat ->
            flat.encodeToData(EncodedImageFormat.JPEG, IMAGE_EXPORT_JPEG_QUALITY)?.bytes
        } ?: throw IOException("Unable to encode the image as JPEG")
    }
}

private fun jpegMatte(image: Image): Int {
    val corner = org.jetbrains.skia.Bitmap().use { bitmap ->
        bitmap.allocN32Pixels(1, 1)
        if (image.readPixels(bitmap, 0, 0)) bitmap.getColor(0, 0) else Color.BLACK
    }
    return if (Color.getA(corner) == 0xFF) corner else Color.BLACK
}

private suspend fun chooseImageExportTarget(suggestedName: String): Path? =
    FileKit.openFileSaver(
        suggestedName = suggestedName,
        defaultExtension = "png",
        allowedExtensions = ImageExportFormat.Extensions,
    )?.file?.toPath()

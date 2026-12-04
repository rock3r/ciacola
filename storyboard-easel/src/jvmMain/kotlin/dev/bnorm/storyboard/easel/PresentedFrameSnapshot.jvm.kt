package dev.bnorm.storyboard.easel

import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import org.jetbrains.skia.Picture
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.Rect

/**
 * Records [layer] into a Skia picture. Finishing the recording replaces every render node the layer
 * draws with a copy of that node's current content, so the picture no longer references the nodes
 * and stays valid after they are freed. Drawing the picture replays the same draw commands as the
 * live frame, on the same canvas, so a frozen frame looks exactly like the frame it was taken from.
 *
 * Recording is cheap. A pixel copy instead rasterizes the whole stage on the CPU, which took 50 to
 * 270 ms on slides with shaders, blurs or many zoom thumbnails, inside the frame that starts a
 * transition.
 */
internal actual fun DrawScope.snapshotPresentedFrame(layer: GraphicsLayer): PresentedFrameSnapshot? {
    if (size.width <= 0f || size.height <= 0f) return null
    val recorder = PictureRecorder()
    val picture = try {
        val canvas = recorder.beginRecording(Rect.makeWH(size.width, size.height))
        CanvasDrawScope().draw(this, layoutDirection, canvas.asComposeCanvas(), size) { drawLayer(layer) }
        recorder.finishRecordingAsPicture()
    } finally {
        recorder.close()
    }
    return PicturePresentedFrameSnapshot(picture)
}

private class PicturePresentedFrameSnapshot(private val picture: Picture) : PresentedFrameSnapshot {
    override fun DrawScope.drawSnapshot() {
        if (picture.isClosed) return
        drawIntoCanvas { it.nativeCanvas.drawPicture(picture) }
    }

    override fun release() {
        if (!picture.isClosed) picture.close()
    }
}

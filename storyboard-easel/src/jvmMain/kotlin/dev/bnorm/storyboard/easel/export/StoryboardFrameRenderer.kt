package dev.bnorm.storyboard.easel.export

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.ScenePreview
import org.jetbrains.skia.Image

private const val MAX_LAYOUT_SETTLE_PASSES = 3

/**
 * Renders the resting state [frame] of [storyboard] offscreen, at the storyboard's own size and
 * density. The PDF export draws each page with it, and the image export draws its one frame with it,
 * so both write the same pixels for the same state.
 *
 * [inspect] sees the laid-out scene before it closes (the PDF export reads the text layout there).
 * The caller owns the returned image and closes it.
 *
 * Call it on the AWT event thread (see [OffscreenSceneThread]). Composing an [ImageComposeScene] on
 * another thread while a live window composes on the event thread can deadlock on the global
 * snapshot observer locks.
 */
@OptIn(ExperimentalComposeUiApi::class)
internal fun renderStoryboardFrame(
    storyboard: Storyboard,
    frame: Storyboard.Index,
    inspect: (ImageComposeScene) -> Unit = {},
): Image {
    val failure = OffscreenSceneFailure()
    val scene = ImageComposeScene(
        width = storyboard.format.size.width,
        height = storyboard.format.size.height,
        density = storyboard.format.density,
        coroutineContext = OffscreenSceneThread.dispatcher + failure,
    ) {
        ScenePreview(storyboard, frame)
    }
    try {
        var image = scene.render(0L)
        try {
            var settlePass = 0
            while (scene.hasInvalidations() && settlePass < MAX_LAYOUT_SETTLE_PASSES) {
                image.close()
                image = scene.render(0L)
                settlePass++
            }
            failure.throwIfFailed()
            inspect(scene)
        } catch (e: Throwable) {
            image.close()
            throw e
        }
        return image
    } finally {
        scene.close()
    }
}

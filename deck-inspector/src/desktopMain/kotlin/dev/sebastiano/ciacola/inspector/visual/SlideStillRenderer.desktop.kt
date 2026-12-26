package dev.sebastiano.ciacola.inspector.visual

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import dev.bnorm.storyboard.easel.export.OffscreenSceneFailure
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.theme.DeckHostTheme
import dev.sebastiano.ciacola.DeckTextRendererProvider
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DefaultMagicTextV2Renderer
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo

/** Opens a render session for one deck snapshot in one theme at one size. */
fun interface SlideStillRendererFactory {
    fun open(document: DeckDocument, themeName: String, width: Int, height: Int): SlideStillRenderSession
}

/** Renders resting slide beats of one deck snapshot to PNG bytes. */
interface SlideStillRenderSession : AutoCloseable {
    /**
     * Renders `Storyboard.Index(sceneIndex, beatIndex)` at rest and returns PNG bytes. Throws an
     * [java.io.IOException] when a slide crashed, instead of returning the last picture it drew.
     */
    fun renderPng(sceneIndex: Int, beatIndex: Int): ByteArray
}

/**
 * In-process still renderer backed by an offscreen [ImageComposeScene], mirroring
 * `:deck:renderSlides`: a still [RenderSession], reduced motion, Preview mode, `jumpTo` each beat
 * and settle before reading pixels. No Gradle or subprocess is involved.
 */
class ComposeSlideStillRendererFactory(
    private val specimens: DeckSpecimenRegistry,
    private val assetsRootDir: String?,
    private val fontsDir: String?,
) : SlideStillRendererFactory {
    override fun open(document: DeckDocument, themeName: String, width: Int, height: Int): SlideStillRenderSession =
        OffscreenSceneThread.invokeAndWait {
            ComposeSlideStillRenderSession(document, themeName, width, height, specimens, assetsRootDir, fontsDir)
        }
}

@OptIn(ExperimentalComposeUiApi::class)
private class ComposeSlideStillRenderSession(
    document: DeckDocument,
    themeName: String,
    private val width: Int,
    private val height: Int,
    specimens: DeckSpecimenRegistry,
    assetsRootDir: String?,
    fontsDir: String?,
) : SlideStillRenderSession {
    private val storyboard: Storyboard
    private val sceneFailure = OffscreenSceneFailure()
    private var scene: ImageComposeScene? = null
    private val info = ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
    private val bitmap = Bitmap().apply { allocPixels(info) }
    private var animatic: Animatic? = null
    private var scope: CoroutineScope? = null
    private var tick = 0L

    init {
        val hostTheme = resolveDeckTheme(document, themeName)
        val isDark = !hostTheme.isLight
        val stageDecorator = ContentDecorator { inner ->
            DeckTextRendererProvider(DefaultMagicTextV2Renderer) {
                CiacolaJewelTheme(isDark = isDark) {
                    DeckHostTheme(hostTheme) {
                        inner()
                    }
                }
            }
        }
        val config = DocumentRenderConfig(
            themeName = themeName,
            specimens = specimens,
            reducedMotion = true,
            assetsRootDir = assetsRootDir,
            fontsDir = fontsDir,
            isEditMode = false,
            keyboardController = null,
            stageDecorator = stageDecorator,
        )
        storyboard = buildDocumentStoryboard(session = RenderSession.forStill(documentSnapshot = document), config = config)
    }

    /** The scene, opened on [first]: a slide that crashes must not stop a session that draws other slides. */
    private fun sceneFor(first: Storyboard.Index): ImageComposeScene = scene ?: ImageComposeScene(
        width = width,
        height = height,
        density = storyboard.format.density,
        coroutineContext = OffscreenSceneThread.dispatcher + sceneFailure,
    ) {
        scope = rememberCoroutineScope()
        val active = rememberAnimatic(initialIndex = first, storyboard = { storyboard })
        animatic = active
        Easel(active, mode = SceneMode.Preview)
    }.also {
        scene = it
        settle(it)
    }

    private fun nextNanos(): Long = (tick++) * FRAME_NANOS

    private fun settle(scene: ImageComposeScene) {
        scene.render(nextNanos()).close()
        var passes = 0
        while (scene.hasInvalidations() && passes < SETTLE_PASSES) {
            scene.render(nextNanos()).close()
            passes++
        }
    }

    // Every scene call runs on the AWT event thread, where Compose posts its RectList callbacks.
    override fun renderPng(sceneIndex: Int, beatIndex: Int): ByteArray =
        OffscreenSceneThread.invokeAndWait { renderPngOnSceneThread(sceneIndex, beatIndex) }

    private fun renderPngOnSceneThread(sceneIndex: Int, beatIndex: Int): ByteArray {
        val target = Storyboard.Index(sceneIndex, beatIndex)
        check(target in storyboard.indices) { "The deck has no $target" }
        val scene = sceneFor(target)
        val active = checkNotNull(animatic) { "Still scene did not compose" }
        val launchScope = checkNotNull(scope) { "Still scene did not compose" }
        if (active.currentIndex != target) {
            val job = launchScope.launch { active.jumpTo(target) }
            var pump = 0
            while (!job.isCompleted && pump++ < MAX_JUMP_PUMPS) {
                scene.render(nextNanos()).close()
            }
            sceneFailure.throwIfFailed()
            check(job.isCompleted) { "Timed out jumping to $target after $pump frames" }
        }
        settle(scene)
        scene.render(nextNanos()).close()
        val image = scene.render(nextNanos())
        try {
            sceneFailure.throwIfFailed()
            check(image.readPixels(bitmap, 0, 0)) { "Failed to read pixels for $target" }
            val rgba = bitmap.readPixels(info, width * 4, 0, 0) ?: error("Failed to extract pixels for $target")
            return SkiaImage.makeRaster(info, rgba, width * 4).use { raster ->
                raster.encodeToData(EncodedImageFormat.PNG)?.bytes ?: error("Failed to encode PNG for $target")
            }
        } finally {
            image.close()
        }
    }

    override fun close() {
        OffscreenSceneThread.invokeAndWait {
            bitmap.close()
            scene?.close()
        }
    }

    private companion object {
        const val FRAME_NANOS = 16_000_000L
        const val SETTLE_PASSES = 3
        const val MAX_JUMP_PUMPS = 200
    }
}

package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckTextRendererProvider
import dev.sebastiano.ciacola.decks.loadClasspathDeckDocument
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DefaultMagicTextV2Renderer
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo

/**
 * The warm-up draws a full-size slide under the Studio stage and covers it. These tests render the
 * shader slides and a shader transition of the shaders deck with and without that hidden slide, and
 * check that every pixel is the same.
 */
@OptIn(ExperimentalComposeUiApi::class)
class PresentationWarmUpStagePixelTest {

    @Test
    fun `shader slides look the same with the warm-up stage under them`() {
        val entry = DeckCatalog.shadersQuickie2025
        val doc = loadClasspathDeckDocument(entry)
        // Two of the slides whose first frame stalled in Present before the warm-up drew at full size.
        val slides = doc.slides.filter { it.id in setOf("s06", "s08") }
        val plain = renderRests(doc.copy(slides = slides), entry.specimens, underlay = false)
        val warmed = renderRests(doc.copy(slides = slides), entry.specimens, underlay = true)
        assertSameFrames(plain, warmed)
    }

    @Test
    fun `a shader transition looks the same with the warm-up stage under it`() {
        val entry = DeckCatalog.shadersQuickie2025
        val doc = loadClasspathDeckDocument(entry)
        val slides = doc.slides.filter { it.id in setOf("s10", "s11") }
        val plain = renderTransition(doc.copy(slides = slides), entry.specimens, underlay = false)
        val warmed = renderTransition(doc.copy(slides = slides), entry.specimens, underlay = true)
        assertSameFrames(plain, warmed)
    }

    private fun renderRests(doc: DeckDocument, specimens: DeckSpecimenRegistry, underlay: Boolean): List<Pair<String, String>> =
        Harness(doc, specimens, underlay).use { h ->
            doc.slides.indices.map { index ->
                h.jumpTo(Storyboard.Index(index, 0))
                "rest of ${doc.slides[index].id}" to checksum(h.settle(frames = 3))
            }
        }

    private fun renderTransition(doc: DeckDocument, specimens: DeckSpecimenRegistry, underlay: Boolean): List<Pair<String, String>> =
        Harness(doc, specimens, underlay).use { h ->
            // Every segment from the last beat of the first slide to the end of the second one.
            val from = h.animatic.stateDescriptors.first { it.sceneIndex == 0 && it.isBoundaryEnd }.stateIndex
            val last = h.animatic.stateDescriptors.last().stateIndex
            (from until last).flatMap { segment ->
                listOf(0.1f, 0.25f, 0.5f, 0.75f, 0.9f).map { progress ->
                    "segment $segment at $progress" to checksum(h.seek(segment, progress))
                }
            }
        }

    private fun assertSameFrames(plain: List<Pair<String, String>>, warmed: List<Pair<String, String>>) {
        assertTrue(plain.isNotEmpty(), "Nothing was rendered")
        assertTrue(plain.map { it.first } == warmed.map { it.first }, "Both runs render the same frames")
        for ((a, b) in plain.zip(warmed)) {
            assertTrue(a.second == b.second, "${a.first}: the pixels differ with the warm-up stage under the slide")
        }
    }

    /** Stands for all the pixels of a frame. Keeping the frames themselves took hundreds of megabytes. */
    private fun checksum(pixels: ByteArray): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pixels))

    /**
     * Renders [doc] the way the Studio shell does: an opaque shell background, then the slide on top
     * with a margin of shell background around it, where the underlay would show if it leaked.
     * With [underlay], a second animatic stands on a shader slide, is recorded at 1.5 times the slide
     * size (so the underlay draws it as several moved copies), and is drawn under the slide and
     * covered.
     */
    private class Harness(doc: DeckDocument, specimens: DeckSpecimenRegistry, underlay: Boolean) : AutoCloseable {
        private val slideWidth = doc.stage.width
        private val slideHeight = doc.stage.height
        private val width = slideWidth + 2 * MARGIN
        private val height = slideHeight + 2 * MARGIN
        private var clockNanos = 0L
        private lateinit var scope: CoroutineScope
        lateinit var animatic: Animatic
            private set

        private val scene: ImageComposeScene = OffscreenSceneThread.invokeAndWait {
            ImageComposeScene(width, height, Density(1f, 1f), coroutineContext = Dispatchers.Unconfined) {
                scope = rememberCoroutineScope()
                val storyboard = buildDocumentStoryboard(
                    session = RenderSession.forVideo(doc),
                    config = DocumentRenderConfig(baseDensity = 1f, specimens = specimens),
                )
                val warmStoryboard = buildDocumentStoryboard(
                    session = RenderSession.forVideo(doc),
                    config = DocumentRenderConfig(baseDensity = 1f, specimens = specimens),
                )
                CiacolaJewelTheme(isDark = false) {
                    DeckTextRendererProvider(DefaultMagicTextV2Renderer) {
                        animatic = rememberAnimatic(storyboard = { storyboard })
                        val warm = rememberAnimatic(
                            initialIndex = Storyboard.Index(doc.slides.lastIndex, 0),
                            storyboard = { warmStoryboard },
                        )
                        val layer = rememberGraphicsLayer()
                        val warmUp = PresentationWarmUp(runningController()) { warmStoryboard }
                        val stage = PresentationStageSize(
                            screen = IntSize((slideWidth * 1.5f).toInt(), (slideHeight * 1.6f).toInt()),
                            slide = IntSize((slideWidth * 1.5f).toInt(), (slideHeight * 1.5f).toInt()),
                            density = 1f,
                        )
                        DisposableEffect(layer) {
                            warmUp.stageLayer = layer
                            warmUp.stageSize = stage
                            onDispose {}
                        }
                        Box(Modifier.fillMaxSize().background(SHELL)) {
                            if (underlay) PresentationWarmUpStageUnderlay(warmUp, SHELL, Modifier.matchParentSize())
                            // The notice preview records the warm-up slide in both runs. It sits
                            // under the slide here, so only the underlay can change what shows.
                            Box(Modifier.size(1.dp)) {
                                WarmUpStage(layer, stage) { Easel(warm, mode = SceneMode.Preview) }
                            }
                            Box(Modifier.align(Alignment.Center).size(slideWidth.dp, slideHeight.dp)) {
                                Easel(animatic, mode = SceneMode.Preview)
                            }
                        }
                    }
                }
            }
        }

        init {
            settle()
        }

        /** Draws a frame that no assertion reads, so its pixels are not copied. */
        private fun step() = OffscreenSceneThread.invokeAndWait {
            clockNanos += 16_000_000L
            scene.render(clockNanos).close()
        }

        private fun capture(stepNanos: Long = 16_000_000L): ByteArray = OffscreenSceneThread.invokeAndWait {
            clockNanos += stepNanos
            val image = scene.render(clockNanos)
            try {
                val info = ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
                val bitmap = Bitmap()
                bitmap.allocPixels(info)
                check(image.readPixels(bitmap, 0, 0)) { "Could not read the rendered pixels" }
                val bytes = checkNotNull(bitmap.readPixels(info, width * 4, 0, 0))
                bitmap.close()
                bytes
            } finally {
                image.close()
            }
        }

        fun settle(frames: Int = 6): ByteArray {
            repeat(frames - 1) { step() }
            return capture()
        }

        private fun drain(job: kotlinx.coroutines.Job) {
            var steps = 0
            while (!job.isCompleted && steps++ < 400) step()
            check(job.isCompleted) { "The animatic did not finish within 400 frames" }
        }

        fun jumpTo(index: Storyboard.Index) {
            OffscreenSceneThread.invokeAndWait { drain(scope.launch { animatic.jumpTo(index) }) }
        }

        fun seek(segment: Int, progress: Float): ByteArray = OffscreenSceneThread.invokeAndWait {
            drain(scope.launch { animatic.seekToSegment(segment, progress, rebuildScene = true) })
            capture(1_000_000L)
        }

        override fun close() = OffscreenSceneThread.invokeAndWait { scene.close() }
    }

    private companion object {
        val SHELL = Color(0xFF2B2D30)
        const val MARGIN = 40

        fun runningController(): PresentationWarmUpController {
            val states = listOf(
                Animatic.StateDescriptor(0, 0, 0, isBoundaryStart = false, isBoundaryEnd = true),
                Animatic.StateDescriptor(1, 1, 0, isBoundaryStart = true, isBoundaryEnd = false),
            )
            return PresentationWarmUpController().apply {
                schedule(PresentationWarmUpPlanner.plan(states))
                check(canRun)
            }
        }
    }
}

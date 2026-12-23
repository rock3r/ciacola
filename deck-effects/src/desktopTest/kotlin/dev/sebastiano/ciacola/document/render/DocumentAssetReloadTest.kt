package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PlaybackAction
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Image files that change on disk while a slide that shows them is open. */
@OptIn(ExperimentalComposeUiApi::class)
class DocumentAssetReloadTest {
    private val root: File = Files.createTempDirectory("asset-reload").toFile()
    private var folder = root
    private val stage = compactStage()
    private val full = FrameSpec(0.0, 0.0, stage.width.toDouble(), stage.height.toDouble())
    private var mayReload = true

    private val clip = sample("sample.webp")

    private fun sample(name: String) = checkNotNull(javaClass.getResourceAsStream("/animated-images/$name")).use { it.readBytes() }

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively()
    }

    private class Kind(val name: String, val file: String, val before: ByteArray, val after: ByteArray, val slide: SlideSpec)

    private fun imageFill(src: String) = Fill.Image(ImageFillSpec(src, fit = "fill"))
    private fun slide(vararg nodes: NodeSpec, background: Fill? = null) =
        SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList(), background = background)
    private fun image(src: String, builds: List<Build> = emptyList(), posterMs: Int? = null) =
        NodeSpec(id = "n", frame = full, image = ImagePayload(src, fit = "fill", posterMs = posterMs), builds = builds)

    private val kinds = listOf(
        Kind("picture", "a.png", png(Color.RED), png(GREEN), slide(image("a.png"))),
        Kind("svg", "a.svg", svg("#ff0000"), svg("#00a000"), slide(image("a.svg"))),
        Kind("animated image", "a.webp", clip, png(GREEN), slide(image("a.webp"))),
        Kind("slide background", "a.png", png(Color.RED), png(GREEN), slide(background = imageFill("a.png"))),
        Kind(
            "shape fill", "a.png", png(Color.RED), png(GREEN),
            slide(NodeSpec(id = "n", frame = full, shape = ShapePayload(ShapeGeometry.Rect, fill = imageFill("a.png")))),
        ),
        Kind(
            "container surface", "a.png", png(Color.RED), png(GREEN),
            slide(NodeSpec(id = "n", frame = full, stack = ContainerPayload(surface = SurfaceSpec(fill = imageFill("a.png"))))),
        ),
    )

    private fun file(name: String) = File(folder, "reload.assets/$name").also { it.parentFile.mkdirs() }
    private fun deck(slide: SlideSpec) = DeckDocument(id = "reload", stage = stage, slides = listOf(slide))

    private fun open(document: DeckDocument, block: DocumentStageHarness.(DocumentAssetReloader) -> Unit) {
        val config = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath(), assetsRootDir = folder.absolutePath)
        DocumentStageHarness(initialDocument = document, initialConfig = config, purpose = RenderPurpose.Present).use {
            it.block(DocumentAssetReloader({ document }, folder.absolutePath) { mayReload })
        }
    }

    /** A changed file is taken once two checks in a row see it the same. */
    private fun DocumentAssetReloader.checkTwice() = repeat(2) { check() }

    private fun DocumentStageHarness.shown(): String {
        // Animated images decode in the background.
        repeat(40) {
            renderStep(1_000_000L)
            Thread.sleep(3)
        }
        val (r, g, b) = renderCurrent().pixelRgba(width * 10 / 64, height * 20 / 48)
        return when {
            r > 180 && g < 90 && b < 90 -> "red"
            g > 90 && r < 90 && b < 90 -> "green"
            b > 180 && r < 90 && g < 90 -> "blue"
            else -> "nothing"
        }
    }

    @Test
    fun `an image replaced on disk shows on the open slide`() {
        val shown = kinds.associate { kind ->
            folder = File(root, kind.name)
            file(kind.file).writeBytes(kind.before)
            var result = ""
            open(deck(kind.slide)) { reloader ->
                val before = shown()
                file(kind.file).writeBytes(kind.after)
                reloader.checkTwice()
                result = "$before then ${shown()}"
            }
            kind.name to result
        }
        assertEquals(kinds.associate { it.name to "red then green" }, shown)
    }

    @Test
    fun `a missing image added later shows on the open slide`() {
        val shown = kinds.associate { kind ->
            folder = File(root, kind.name)
            var result = ""
            open(deck(kind.slide)) { reloader ->
                val before = shown()
                file(kind.file).writeBytes(kind.after)
                reloader.checkTwice()
                result = "$before then ${shown()}"
            }
            kind.name to result
        }
        assertEquals(kinds.associate { it.name to "nothing then green" }, shown)
    }

    @Test
    fun `an animated image added later is animated`() {
        // Until it plays, an animation shows its poster frame. As a still, the file shows its red first frame.
        val play = Build.Playback(beat = 1, action = PlaybackAction.Play)
        open(deck(slide(image("late.webp", builds = listOf(play), posterMs = 700)))) { reloader ->
            assertEquals("nothing", shown())
            file("late.webp").writeBytes(clip)
            reloader.checkTwice()
            assertEquals("blue", shown())
        }
    }

    @Test
    fun `an image that a build swaps in is reloaded too`() {
        file("first.png").writeBytes(png(Color.BLUE))
        file("second.png").writeBytes(png(Color.RED))
        val swap = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("image") { put("src", "second.png") } })
        open(deck(slide(image("first.png", builds = listOf(swap))))) { reloader ->
            advanceToRest(AdvanceDirection.Forward)
            assertEquals("red", shown())
            file("second.png").writeBytes(png(GREEN))
            reloader.checkTwice()
            assertEquals("green", shown())
        }
    }

    @Test
    fun `a file still being written keeps the image that was there`() {
        val whole = png(GREEN)
        file("a.png").writeBytes(png(Color.RED))
        open(deck(slide(image("a.png")))) { reloader ->
            assertEquals("red", shown())
            file("a.png").writeBytes(whole.copyOf(whole.size / 2))
            reloader.checkTwice()
            assertEquals("red", shown(), "half a file")
            file("a.png").writeBytes(whole)
            reloader.check()
            assertEquals("red", shown(), "the file may still be growing")
            reloader.check()
            assertEquals("green", shown(), "the finished file")
        }
    }

    @Test
    fun `an animation still being written keeps the one that was there`() {
        val play = Build.Playback(beat = 1, action = PlaybackAction.Play)
        // The poster is the last frame. Three quarters of the file hold the first frame, but not all of that one.
        val clips = listOf(
            Triple("clip.webp", clip, 700),
            Triple("clip.gif", gif(64, 48, listOf(Color.RED, Color.BLUE)), 150),
        )
        val shown = clips.associate { (name, whole, posterMs) ->
            file(name).writeBytes(whole)
            var result = ""
            open(deck(slide(image(name, builds = listOf(play), posterMs = posterMs)))) { reloader ->
                val before = shown()
                file(name).writeBytes(whole.copyOf(whole.size * 3 / 4))
                reloader.checkTwice()
                result = "$before then ${shown()}"
            }
            name to result
        }
        assertEquals(mapOf("clip.webp" to "blue then blue", "clip.gif" to "blue then blue"), shown)
    }

    @Test
    fun `a load of the old file that ends after the reload does not bring it back`() {
        fun painterWidth() = loadDocumentImagePainter("reload", "big.svg", folder.absolutePath)?.intrinsicSize?.width
        fun frames() = DocumentAssetLoader.loadAnimation("reload", "long.gif", folder.absolutePath)?.size
        val document = deck(slide(image("big.svg"), image("long.gif").copy(id = "clip")))
        val reloader = DocumentAssetReloader({ document }, folder.absolutePath) { true }
        // Both take far longer to decode than the files that replace them.
        val shapes = """<rect width="1" height="1"/>""".repeat(400_000)
        file("big.svg").writeText("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100">$shapes</svg>""")
        file("long.gif").writeBytes(gif(640, 480, List(60) { Color.RED }))

        val loads = listOf(thread { painterWidth() }, thread { frames() })
        Thread.sleep(150)
        file("big.svg").writeBytes(svg("#00a000"))
        file("long.gif").writeBytes(gif(64, 48, listOf(Color.RED, Color.BLUE)))
        reloader.checkTwice()
        loads.forEach { it.join() }

        assertEquals("64.0 wide, 2 frames", "${painterWidth()} wide, ${frames()} frames")
    }

    @Test
    fun `an image reloaded while a slide is laid out offscreen does not disturb that layout`() {
        file("a.png").writeBytes(png(Color.RED))
        loadDocumentImagePainter("reload", "a.png", folder.absolutePath)
        val document = deck(slide(image("a.png")))
        val reloader = DocumentAssetReloader({ document }, folder.absolutePath) { true }
        val failures = CopyOnWriteArrayList<Throwable>()
        val layoutStarted = CountDownLatch(1)
        val reloaded = CountDownLatch(1)
        val holdLayout = mutableStateOf(false)
        // Like the scenes that check and warm up slides: unconfined, and used on the UI thread only.
        val scene = OffscreenSceneThread.invokeAndWait {
            ImageComposeScene(64, 48, coroutineContext = Dispatchers.Unconfined + CoroutineExceptionHandler { _, e -> failures += e }) {
                val version = DocumentAssetLoader.version("reload", "a.png", folder.absolutePath)
                Box(
                    Modifier.semantics { contentDescription = "version ${version.intValue}" }.layout { measurable, constraints ->
                        if (holdLayout.value) {
                            layoutStarted.countDown()
                            reloaded.await(500, TimeUnit.MILLISECONDS)
                        }
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    },
                )
            }
        }
        try {
            OffscreenSceneThread.invokeAndWait { scene.render() }
            file("a.png").writeBytes(png(GREEN))
            reloader.check()
            val render = thread {
                OffscreenSceneThread.invokeAndWait {
                    holdLayout.value = true
                    Snapshot.sendApplyNotifications()
                    scene.render(1_000_000L)
                }
            }
            assertTrue(layoutStarted.await(5, TimeUnit.SECONDS), "the layout runs")
            reloader.check()
            reloaded.countDown()
            render.join()
            assertEquals(emptyList(), failures.map { it.message })
        } finally {
            OffscreenSceneThread.invokeAndWait { scene.close() }
        }
    }

    @Test
    fun `nothing reloads while it may not and the change is taken afterwards`() {
        file("a.png").writeBytes(png(Color.RED))
        open(deck(slide(image("a.png")))) { reloader ->
            assertEquals("red", shown())
            mayReload = false
            file("a.png").writeBytes(png(GREEN))
            reloader.checkTwice()
            assertEquals("red", shown())
            mayReload = true
            reloader.checkTwice()
            assertEquals("green", shown())
        }
    }

    @Test
    fun `images whose files did not change are neither decoded nor drawn again`() {
        file("same.png").writeBytes(png(Color.RED))
        file("other.png").writeBytes(png(Color.RED))
        fun painter(src: String) = loadDocumentImagePainter("reload", src, folder.absolutePath)
        open(deck(slide(image("same.png"), image("other.png").copy(id = "other")))) { reloader ->
            shown()
            val same = painter("same.png")
            val other = painter("other.png")
            reloader.checkTwice()
            assertFalse(onUiThread { scene.hasInvalidations() }, "unchanged files ask for no new frame")

            file("other.png").writeBytes(png(GREEN))
            reloader.checkTwice()
            assertEquals(listOf(true, false), listOf(painter("same.png") === same, painter("other.png") === other))
        }
    }

    @Test
    fun `an image the deck does not use is left alone until it is used again`() {
        file("a.png").writeBytes(png(Color.RED))
        val used = deck(slide(image("a.png")))
        fun painter() = loadDocumentImagePainter("reload", "a.png", folder.absolutePath)
        val before = painter()
        var document = deck(slide())
        val reloader = DocumentAssetReloader({ document }, folder.absolutePath) { true }
        file("a.png").writeBytes(png(GREEN))
        reloader.checkTwice()
        assertEquals(true, painter() === before)
        document = used
        reloader.checkTwice()
        assertEquals(false, painter() === before)
    }

    private fun png(color: Color): ByteArray = ByteArrayOutputStream().also { out ->
        ImageIO.write(picture(64, 48, color), "png", out)
    }.toByteArray()

    private fun picture(width: Int, height: Int, color: Color) = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).apply {
        createGraphics().apply {
            this.color = color
            fillRect(0, 0, width, height)
            dispose()
        }
    }

    private fun gif(width: Int, height: Int, frames: List<Color>): ByteArray = ByteArrayOutputStream().also { out ->
        val writer = ImageIO.getImageWritersBySuffix("gif").next()
        ImageIO.createImageOutputStream(out).use { stream ->
            writer.output = stream
            writer.prepareWriteSequence(null)
            for (color in frames) writer.writeToSequence(IIOImage(picture(width, height, color), null, null), null)
            writer.endWriteSequence()
        }
        writer.dispose()
    }.toByteArray()

    private fun svg(color: String): ByteArray =
        """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 48"><rect width="64" height="48" fill="$color"/></svg>""".toByteArray()

    private companion object {
        val GREEN = Color(0, 160, 0)
    }
}

package dev.sebastiano.ciacola.capture

import dev.bnorm.storyboard.easel.export.VideoFrameSink
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import java.awt.image.BufferedImage
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CaptureServiceRenderTest {

    private fun differingPixels(a: BufferedImage, b: BufferedImage): Int {
        assertEquals(a.width, b.width)
        assertEquals(a.height, b.height)
        var count = 0
        for (y in 0 until a.height) for (x in 0 until a.width) if (a.getRGB(x, y) != b.getRGB(x, y)) count++
        return count
    }

    @Test
    fun `a mid-transition frame differs from both resting beats`() {
        val outDir = Files.createTempDirectory("ciacola-capture-render-")
        try {
            // Foundation slide "beats": beat 2 swaps the sentence and zooms in the badge.
            val result = CaptureService().capture(
                CaptureRequest(
                    deck = "foundation",
                    frames = listOf(
                        FrameTarget(slide = "beats", beat = 1),
                        FrameTarget(slide = "beats", beat = 2, atMs = 175),
                        FrameTarget(slide = "beats", beat = 2),
                    ),
                    width = 640,
                    height = 360,
                    outDir = outDir.toString(),
                ),
            )
            assertEquals(3, result.files.size)
            val (before, mid, after) = result.files
            assertEquals("rest", before.start.phase)
            assertEquals("transition", mid.start.phase)
            assertEquals(175, mid.start.atMs)
            assertEquals(2, mid.start.beat)
            assertEquals("rest", after.start.phase)
            assertTrue(Files.isRegularFile(Path.of(result.manifest)))

            val images = result.files.map { file ->
                val path = Path.of(file.path)
                assertTrue(path.isAbsolute && Files.isRegularFile(path), "Missing PNG at ${file.path}")
                ImageIO.read(path.toFile())
            }
            val total = 640 * 360
            val minChanged = total / 500
            assertTrue(differingPixels(images[0], images[1]) > minChanged, "Mid frame looks like the beat before it")
            assertTrue(differingPixels(images[1], images[2]) > minChanged, "Mid frame looks like the beat after it")
            assertTrue(differingPixels(images[0], images[2]) > minChanged, "The two beats look the same")
        } finally {
            outDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `a video that starts after the end of the deck names the start that was asked for`() {
        val request = CaptureRequest(
            deck = "foundation",
            videos = listOf(VideoTarget(fromMs = 90_000_000, toMs = 90_001_000)),
        )
        val error = assertFailsWith<CaptureException> { CaptureService(checkFfmpeg = {}).capture(request) }
        assertTrue("90000000 ms is not before the end of the deck" in error.message.orEmpty(), error.message)
    }

    @Test
    fun `a beat range video gets one frame per step plus the last moment`() {
        val outDir = Files.createTempDirectory("ciacola-capture-video-")
        var written = 0
        var finished = false
        val service = CaptureService(checkFfmpeg = {}) { path, _, _, _ ->
            object : VideoFrameSink {
                override suspend fun writeFrame(rgbaBytes: ByteArray) {
                    written++
                }

                override suspend fun finish() {
                    Files.writeString(path, "fake")
                    finished = true
                }

                override fun abort() = Unit
            }
        }
        try {
            val result = service.capture(
                CaptureRequest(
                    deck = "foundation",
                    videos = listOf(VideoTarget(from = SlideBeat("beats", 1), to = SlideBeat("beats", 2), fps = 10)),
                    width = 160,
                    height = 90,
                    outDir = outDir.toString(),
                ),
            )
            val clip = result.files.single()
            assertEquals("mp4", clip.kind)
            assertTrue(finished)
            assertEquals(clip.frameCount, written)
            assertEquals("rest", clip.start.phase)
            assertEquals(1, clip.start.beat)
            assertEquals("rest", clip.end!!.phase)
            assertEquals(2, clip.end.beat)
            // 1.5 s hold plus the 0.5 s step at 10 fps: 20 steps plus the final frame.
            assertEquals(21, clip.frameCount)
        } finally {
            outDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `a video shows a see-through slide over black, and a picture keeps it see-through`() {
        val dir = Files.createTempDirectory("ciacola-capture-see-through-")
        val frames = mutableListOf<ByteArray>()
        val service = CaptureService(checkFfmpeg = {}) { _, _, _, _ ->
            object : VideoFrameSink {
                override suspend fun writeFrame(rgbaBytes: ByteArray) {
                    frames += rgbaBytes.copyOf()
                }

                override suspend fun finish() = Unit

                override fun abort() = Unit
            }
        }
        try {
            val doc = DeckDocument(
                id = "capture-see-through",
                title = "Capture see-through",
                slides = listOf(SlideSpec(id = "a", title = "Red", background = Fill.Solid("#80FF0000"))),
            )
            val deck = dir.resolve("capture-see-through.deck.json")
            Files.writeString(deck, CanonicalJson.print(doc))
            val result = service.capture(
                CaptureRequest(
                    deck = deck.toString(),
                    frames = listOf(FrameTarget(slide = "a")),
                    videos = listOf(VideoTarget(loopAt = SlideBeat("a"), loopDurationMs = 200, fps = 10)),
                    width = 160,
                    height = 90,
                    outDir = dir.resolve("out").toString(),
                ),
            )

            assertTrue(frames.isNotEmpty())
            val middle = (45 * 160 + 80) * 4
            for (frame in frames) {
                val (red, green, blue, alpha) = List(4) { frame[middle + it].toInt() and 0xFF }
                assertTrue(red in 126..130, "Half-transparent red over black is dark red, got $red")
                assertEquals(listOf(0, 0, 255), listOf(green, blue, alpha))
            }
            val still = ImageIO.read(Path.of(result.files.single { it.kind == "png" }.path).toFile())
            assertTrue((still.getRGB(80, 45) ushr 24) in 126..130, "The PNG lost its transparency")
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `a capture that stops halfway leaves no summary of an earlier one`() {
        val outDir = Files.createTempDirectory("ciacola-capture-halfway-")
        val service = CaptureService(checkFfmpeg = {}) { _, _, _, _ ->
            object : VideoFrameSink {
                override suspend fun writeFrame(rgbaBytes: ByteArray) = throw IOException("disk full")

                override suspend fun finish() = Unit

                override fun abort() = Unit
            }
        }
        try {
            val stills = CaptureRequest(
                deck = "foundation",
                frames = listOf(FrameTarget(slide = "beats", beat = 1)),
                width = 160,
                height = 90,
                outDir = outDir.toString(),
            )
            val manifest = Path.of(service.capture(stills).manifest)
            assertTrue(Files.exists(manifest))
            val video = VideoTarget(from = SlideBeat("beats", 1), to = SlideBeat("beats", 2), fps = 10)
            assertFailsWith<IOException> { service.capture(stills.copy(videos = listOf(video))) }
            assertFalse(Files.exists(manifest), "capture.json still describes the earlier capture")
        } finally {
            outDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `particles show the captured moment whatever was captured before it`() {
        val dir = Files.createTempDirectory("ciacola-capture-particles-")
        try {
            val doc = DeckDocument(
                id = "capture-particles",
                title = "Capture particles",
                slides = listOf(
                    SlideSpec(
                        id = "a",
                        title = "Particles",
                        background = Fill.Solid("#000000"),
                        nodes = listOf(
                            NodeSpec(
                                id = "fountain",
                                frame = FrameSpec(0.0, 0.0, 1920.0, 1080.0),
                                particles = ParticlesPayload(
                                    seed = 5,
                                    emitters = listOf(
                                        ParticleEmitterSpec(
                                            id = "e",
                                            at = Vec2(960.0, 900.0),
                                            rate = 60.0,
                                            speed = 500.0,
                                            spread = 40.0,
                                            size = 40.0,
                                            colors = listOf("#FF0000"),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            )
            val deck = dir.resolve("capture-particles.deck.json")
            Files.writeString(deck, CanonicalJson.print(doc))
            fun capture(name: String, vararg timesMs: Int): List<BufferedImage> = CaptureService().capture(
                CaptureRequest(
                    deck = deck.toString(),
                    frames = timesMs.map { FrameTarget(timeMs = it) },
                    width = 640,
                    height = 360,
                    outDir = dir.resolve(name).toString(),
                ),
            ).files.map { ImageIO.read(Path.of(it.path).toFile()) }

            // Both moments are in the slide's only hold.
            val (early, late) = capture("both", 600, 1_400)
            val lateAlone = capture("alone", 1_400).single()
            assertTrue(differingPixels(early, late) > 0, "Two moments of one hold show the same particles")
            assertEquals(0, differingPixels(late, lateAlone), "An earlier capture changed the particles at 1400 ms")
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}

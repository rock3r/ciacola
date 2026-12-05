package dev.sebastiano.ciacola.capture

import dev.bnorm.storyboard.easel.export.VideoFrameSink
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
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
    fun `a beat range video gets one frame per step plus the last moment`() {
        val outDir = Files.createTempDirectory("ciacola-capture-video-")
        var written = 0
        var finished = false
        val service = CaptureService { path, _, _, _ ->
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
}

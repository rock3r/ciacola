package dev.bnorm.storyboard.easel.export

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue

/** The real encoder. The tests are skipped when ffmpeg is not installed. */
class FfmpegVideoFrameSinkTest {

    private fun withFfmpeg(block: suspend (Path) -> Unit) = runTest {
        assumeTrue("ffmpeg is not installed", defaultCheckFfmpegAvailable())
        val dir = Files.createTempDirectory("ffmpeg-sink")
        try {
            block(dir)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    /** Players read an HD video as BT.709, whether it says so or not. */
    @Test
    fun aPlayerThatReadsHdVideoAsBt709ShowsTheStageColors() = withFfmpeg { dir ->
        val stage = intArrayOf(0xFF, 0x6B, 0x5E)
        val shown = firstFrame(dir, WIDTH, HEIGHT, stage).first()
        assertTrue(isClose(shown, stage), "Stage ${stage.toList()}, video $shown")
    }

    /** H.264 needs even sides, and the color is stored for two pixels at a time: a black edge would spoil the one next to it. */
    @Test
    fun aStageWithOddSidesHasItsOwnColorUpToTheEdge() = withFfmpeg { dir ->
        val stage = intArrayOf(0x3B, 0x82, 0xF6)
        val shown = firstFrame(dir, 201, 113, stage)
        assertEquals(202 * 114, shown.size)
        val others = shown.withIndex().filterNot { isClose(it.value, stage) }.map { (i, color) -> "(${i % 202}, ${i / 202}) $color" }
        assertEquals(emptyList(), others.take(5), "${others.size} pixels do not have the stage color")
    }

    private fun isClose(shown: List<Int>, stage: IntArray): Boolean = shown.zip(stage.toList()).all { (a, b) -> abs(a - b) <= 4 }

    /** The pixels of the first frame of a video that shows only [color], as a player decodes them. */
    private suspend fun firstFrame(dir: Path, width: Int, height: Int, color: IntArray): List<List<Int>> {
        val frame = ByteArray(width * height * 4) { i -> if (i % 4 == 3) -1 else color[i % 4].toByte() }
        val video = dir.resolve("color.mp4")
        val sink = FfmpegVideoFrameSink(video, width, height, fps = 30)
        repeat(3) { sink.writeFrame(frame) }
        sink.finish()

        val decoded = dir.resolve("frame.rgb")
        val process = ProcessBuilder(
            findFfmpeg(), "-v", "error", "-i", video.toString(), "-frames:v", "1",
            "-vf", "scale=in_color_matrix=bt709,format=rgb24", "-f", "rawvideo", decoded.toString(),
        ).redirectErrorStream(true).redirectOutput(dir.resolve("log").toFile()).start()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS))
        assertEquals(0, process.exitValue())
        return decoded.readBytes().map { it.toInt() and 0xFF }.chunked(3)
    }

    /** ffmpeg stops at once on a size of zero, as it does later on a full disk. */
    @Test
    fun whenFfmpegStopsEarlyTheErrorSaysWhyAndNothingIsLeft() = withFfmpeg { dir ->
        val sink = FfmpegVideoFrameSink(dir.resolve("out.mp4"), width = 0, height = 0, fps = 30)
        val error = assertFailsWith<IOException> {
            repeat(200) { sink.writeFrame(ByteArray(1024 * 1024)) }
        }
        sink.abort()
        assertTrue(error.message.orEmpty().startsWith("ffmpeg exited with code"), "Got: ${error.message}")
        assertEquals(emptyList(), dir.listDirectoryEntries())
    }

    private companion object {
        const val WIDTH = 1280
        const val HEIGHT = 720
    }
}

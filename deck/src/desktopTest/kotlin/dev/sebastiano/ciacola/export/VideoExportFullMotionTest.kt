package dev.sebastiano.ciacola.export

import androidx.compose.ui.unit.IntSize
import dev.bnorm.storyboard.easel.export.StoryboardVideoExporter
import dev.bnorm.storyboard.easel.export.VideoFrameSink
import dev.sebastiano.ciacola.VideoExportSessionHolder
import dev.sebastiano.ciacola.buildVideoExportStoryboard
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking

/** The video that Studio exports, when Studio or macOS reduces motion. */
class VideoExportFullMotionTest {
    private val folder = Files.createTempDirectory("ciacola-video-full-motion-")

    @AfterTest
    fun cleanUp() {
        folder.toFile().deleteRecursively()
    }

    @Test
    fun `a video has full motion when Studio reduces motion`() {
        val full = export(reducedMotion = false)
        val reduced = export(reducedMotion = true)
        assertTrue(full.any(::isSplit), "the new slide pushes the old one away")
        assertEquals(full.size, reduced.size, "the transition is as long")
        for (i in full.indices) assertContentEquals(full[i], reduced[i], "frame $i")
    }

    /** Whether one side of the picture is red and the other blue, as halfway through a push and never in a dissolve. */
    private fun isSplit(frame: ByteArray): Boolean {
        fun channel(x: Int, channel: Int) = frame[(HEIGHT / 2 * WIDTH + x) * 4 + channel].toInt() and 0xFF
        val left = 8
        val right = WIDTH - 8
        fun isRed(x: Int) = channel(x, 0) > 240 && channel(x, 2) < 15
        fun isBlue(x: Int) = channel(x, 2) > 240 && channel(x, 0) < 15
        return isRed(left) && isBlue(right) || isBlue(left) && isRed(right)
    }

    private fun export(reducedMotion: Boolean): List<ByteArray> {
        val doc = DeckDocument(
            id = "video-motion",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "a",
                    background = Fill.Solid("#FF0000"),
                    transition = TransitionSpec(type = TransitionType.Push, direction = "rightToLeft", durationMs = 1000),
                ),
                SlideSpec(id = "b", background = Fill.Solid("#0000FF")),
            ),
        )
        val storyboard = buildVideoExportStoryboard(
            doc,
            DocumentRenderConfig(themeName = "dark", reducedMotion = reducedMotion),
            VideoExportSessionHolder(),
        )
        val frames = ArrayList<ByteArray>()
        val exporter = StoryboardVideoExporter(
            fps = 20,
            ffmpegChecker = { true },
            sinkFactory = { path, _, _, _ ->
                object : VideoFrameSink {
                    override suspend fun writeFrame(rgbaBytes: ByteArray) {
                        frames += rgbaBytes.copyOf()
                    }

                    override suspend fun finish() {
                        Files.write(path, byteArrayOf(0))
                    }

                    override fun abort() = Unit
                }
            },
            holdDurationForState = { 100.milliseconds },
            outputSize = IntSize(WIDTH, HEIGHT),
        )
        runBlocking { exporter.exportAsMp4(storyboard, folder.resolve("out.mp4")) }
        return frames
    }

    private companion object {
        const val WIDTH = 192
        const val HEIGHT = 108
    }
}

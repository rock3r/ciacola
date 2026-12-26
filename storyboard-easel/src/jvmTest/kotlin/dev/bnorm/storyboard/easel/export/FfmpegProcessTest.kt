package dev.bnorm.storyboard.easel.export

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest

/** Finding ffmpeg and cleaning up after it, with a stand-in for the real program. */
class FfmpegProcessTest {

    private val dir: Path = Files.createTempDirectory("ffmpeg-process")

    @AfterTest
    fun deleteFiles() {
        dir.toFile().deleteRecursively()
    }

    private fun folder(name: String, withFfmpeg: Boolean): String {
        val folder = dir.resolve(name).createDirectory()
        if (withFfmpeg) assertTrue(folder.resolve("ffmpeg").createFile().toFile().setExecutable(true))
        return folder.toString()
    }

    @Test
    fun homebrewsFfmpegIsFoundWhenThePathLacksIt() {
        val system = folder("system", withFfmpeg = false)
        val missing = dir.resolve("missing").toString()
        val homebrew = folder("homebrew", withFfmpeg = true)
        val expected = File(homebrew, "ffmpeg").path
        assertEquals(expected, findFfmpeg(searchPath = system, fallbackDirs = listOf(missing, homebrew)))
        assertEquals(expected, findFfmpeg(searchPath = null, fallbackDirs = listOf(missing, homebrew)))
    }

    @Test
    fun theFfmpegOnThePathComesFirst() {
        val path = listOf(folder("system", withFfmpeg = false), folder("tools", withFfmpeg = true)).joinToString(File.pathSeparator)
        assertEquals("ffmpeg", findFfmpeg(searchPath = path, fallbackDirs = listOf(folder("homebrew", withFfmpeg = true))))
    }

    @Test
    fun withoutAnyFfmpegThePlainNameIsUsed() {
        assertEquals("ffmpeg", findFfmpeg(searchPath = folder("system", withFfmpeg = false), fallbackDirs = emptyList()))
    }

    /** Ctrl+C or a logout ends the JVM without running the export's own cleanup. */
    @Test
    fun aShutdownDuringAnExportStopsFfmpegAndLeavesNoFiles() = runTest {
        val process = FakeProcess()
        val shutdown = FakeShutdown()
        val sink = newSink(process, shutdown)
        sink.writeFrame(ByteArray(16))
        assertEquals(2, dir.listDirectoryEntries().size, "the unfinished video and the log")

        shutdown.run()

        assertFalse(process.isAlive)
        assertEquals(emptyList(), dir.listDirectoryEntries())
    }

    @Test
    fun aCancelledExportLeavesNothingForTheShutdown() {
        val shutdown = FakeShutdown()
        newSink(FakeProcess(), shutdown).abort()
        assertEquals(0, shutdown.actions.size)
        assertEquals(emptyList(), dir.listDirectoryEntries())
    }

    @Test
    fun aFinishedExportLeavesNothingForTheShutdown() = runTest {
        val process = FakeProcess()
        val shutdown = FakeShutdown()
        val sink = newSink(process, shutdown)
        dir.listDirectoryEntries(".storyboard-export-*.mp4").single().writeText("video")
        process.exit(0)
        sink.finish()
        assertEquals(0, shutdown.actions.size)
        assertEquals(listOf(dir.resolve("out.mp4")), dir.listDirectoryEntries())
    }

    @Test
    fun theVideoIsEncodedByTheFfmpegThatWasFound() {
        val command = mutableListOf<String>()
        val sink = FfmpegVideoFrameSink(
            outputPath = dir.resolve("out.mp4"),
            width = 2,
            height = 2,
            fps = 30,
            ffmpeg = "/somewhere/bin/ffmpeg",
            startProcess = { builder -> FakeProcess().also { command += builder.command() } },
            onShutdown = FakeShutdown()::register,
        )
        sink.abort()
        assertEquals("/somewhere/bin/ffmpeg", command.first())
    }

    /** H.264 needs even sides. Each digit is a pixel, and each group is a row. */
    @Test
    fun anOddSideRepeatsTheLastColumnOrRowOfTheFrame() {
        assertEquals("4x2: 1233 4566", encoded(3, "123456"))
        assertEquals("2x4: 12 34 56 56", encoded(2, "123456"))
        assertEquals("4x4: 1233 4566 7899 7899", encoded(3, "123456789"))
        assertEquals("2x2: 12 34", encoded(2, "1234"), "an even frame stays as it is")
    }

    /** The size that ffmpeg is told, and the frame that it gets, for a frame of [pixels] that is [width] wide. */
    private fun encoded(width: Int, pixels: String): String {
        val command = mutableListOf<String>()
        val process = FakeProcess()
        val sink = newSink(process, FakeShutdown(), width, pixels.length / width) { command += it.command() }
        dir.listDirectoryEntries(".storyboard-export-*.mp4").single().writeText("video")
        process.exit(0)
        runBlocking {
            sink.writeFrame(ByteArray(pixels.length * 4) { pixels[it / 4].code.toByte() })
            sink.finish()
        }
        val size = command[command.indexOf("-s") + 1]
        val sent = process.input.toByteArray().toList().chunked(4) { pixel -> pixel.distinct().single().toInt().toChar() }
        return "$size: " + sent.joinToString("").chunked(size.substringBefore('x').toInt()).joinToString(" ")
    }

    private fun newSink(
        process: Process,
        shutdown: FakeShutdown,
        width: Int = 2,
        height: Int = 2,
        onStart: (ProcessBuilder) -> Unit = {},
    ) = FfmpegVideoFrameSink(
        outputPath = dir.resolve("out.mp4"),
        width = width,
        height = height,
        fps = 30,
        ffmpeg = "ffmpeg",
        startProcess = { process.also { _ -> onStart(it) } },
        onShutdown = shutdown::register,
    )

    /** Holds what would run when the JVM stops. */
    private class FakeShutdown {
        val actions = mutableListOf<() -> Unit>()

        fun register(action: () -> Unit): () -> Unit {
            actions += action
            return { actions -= action }
        }

        fun run() = actions.toList().forEach { it() }
    }

    /** Runs until it is destroyed or told to [exit]. */
    private class FakeProcess : Process() {
        private var exitCode: Int? = null
        val input = ByteArrayOutputStream()

        fun exit(code: Int) {
            exitCode = code
        }

        override fun getOutputStream(): OutputStream = input
        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int = exitValue()
        override fun exitValue(): Int = exitCode ?: throw IllegalThreadStateException("still running")
        override fun destroy() = exit(143)
    }
}

package dev.sebastiano.ciacola.capture

import dev.bnorm.storyboard.easel.export.requireFfmpeg
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClipStartErrorTest {
    @Test
    fun aVideoSaysBeforeItRendersThatTheInstalledFfmpegDoesNotWork() {
        val dir = Files.createTempDirectory("ciacola-capture-ffmpeg")
        try {
            assertTrue(Files.writeString(dir.resolve("ffmpeg"), "#!/bin/sh\nexit 1\n").toFile().setExecutable(true))
            val service = CaptureService(
                checkFfmpeg = { requireFfmpeg(searchPath = "", fallbackDirs = listOf("$dir")) },
                sinkFactory = { _, _, _, _ -> error("a clip was started") },
            )
            val video = VideoTarget(fromMs = 0, toMs = 100, fps = 10)
            val request = CaptureRequest(deck = "foundation", videos = listOf(video), width = 160, height = 90, outDir = "$dir/out")
            val error = assertFailsWith<Exception> { service.capture(request) }
            assertContains(error.message.orEmpty(), "ffmpeg is installed but does not work")
            assertFalse(Files.exists(dir.resolve("out")), "nothing is written")
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun aFolderThatCannotBeWrittenIsNotBlamedOnFfmpeg() {
        val message = clipStartError(AccessDeniedException("/locked/clip.mp4"))
        assertFalse("ffmpeg" in message, message)
        assertContains(message, "/locked/clip.mp4")
    }
}

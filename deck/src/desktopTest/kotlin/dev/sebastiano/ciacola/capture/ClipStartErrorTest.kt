package dev.sebastiano.ciacola.capture

import java.io.IOException
import java.nio.file.AccessDeniedException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class ClipStartErrorTest {
    @Test
    fun aMissingProgramIsReportedAsMissingFfmpeg() {
        val error = assertFailsWith<IOException> { ProcessBuilder("ciacola-no-such-program").start() }
        assertContains(clipStartError(error), "needs ffmpeg")
    }

    @Test
    fun aFolderThatCannotBeWrittenIsNotBlamedOnFfmpeg() {
        val message = clipStartError(AccessDeniedException("/locked/clip.mp4"))
        assertFalse("ffmpeg" in message, message)
        assertContains(message, "/locked/clip.mp4")
    }
}

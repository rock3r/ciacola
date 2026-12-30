package dev.sebastiano.ciacola.core.logging

import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.rolling.RollingFileAppender
import ch.qos.logback.core.rolling.SizeBasedTriggeringPolicy
import ch.qos.logback.core.util.Duration
import ch.qos.logback.core.util.FileSize
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.fileSize
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.slf4j.Logger
import org.slf4j.LoggerFactory

class CiacolaLogRotationTest {
    private val tempDir: Path = Files.createTempDirectory("ciacola-log-rotation-test")

    @AfterTest
    fun cleanUp() {
        CiacolaLogging.resetToFallback()
        tempDir.toFile().deleteRecursively()
    }

    @Test
    fun `the log rolls over at its size limit, prunes old files, and stays redacted`() {
        val logDir = tempDir.resolve("logs")
        val appPaths = CiacolaAppPaths.resolve(
            property = mapOf(CiacolaAppPaths.LOG_DIR_PROPERTY to logDir.toString())::get,
            env = { null },
            hostOs = CiacolaAppPaths.HostOs.Linux,
            userHome = tempDir.resolve("user-home"),
        )
        val maxFileSize = "2KB"
        val maxFileSizeBytes = FileSize.valueOf(maxFileSize).size
        val maxArchived = 3
        val chunkSize = 300
        val rounds = maxArchived + 2

        val logFile = assertNotNull(
            CiacolaLogging.installWithLimits(
                appPaths = appPaths,
                console = false,
                maxFileSize = maxFileSize,
                maxArchivedFiles = maxArchived,
            ),
        )

        val context = LoggerFactory.getILoggerFactory() as LoggerContext
        val fileAppender = context.getLogger(Logger.ROOT_LOGGER_NAME).getAppender("FILE") as RollingFileAppender<ILoggingEvent>
        val triggeringPolicy = fileAppender.triggeringPolicy as SizeBasedTriggeringPolicy<ILoggingEvent>
        triggeringPolicy.stop()
        triggeringPolicy.checkIncrement = Duration.buildByMilliseconds(0.0)
        triggeringPolicy.start()

        val logger = CiacolaLoggers.Present
        val filler = "x".repeat(chunkSize)
        val maxChunksPerRound = (maxFileSizeBytes / chunkSize + 20).toInt()
        for (round in 0 until rounds) {
            val marker = "roundMarker$round failed"
            logger.warn("$marker: api_key=rotationSecret$round Bearer bearerSecret$round")
            var chunks = 0
            while (logFile.readText().contains(marker)) {
                check(chunks++ < maxChunksPerRound) { "round $round did not roll over within $maxChunksPerRound chunks" }
                logger.info(filler)
            }
        }
        logger.info("finalMarker")
        CiacolaLogging.shutdown()

        val expectedFiles = listOf(CiacolaLogging.LOG_FILE_NAME) + (1..maxArchived).map { "ciacola.$it.log" }
        val actualFiles = logDir.listDirectoryEntries().map { it.fileName.toString() }.sorted()
        assertEquals(expectedFiles.sorted(), actualFiles)
        assertFalse(Files.exists(logDir.resolve("ciacola.${maxArchived + 1}.log")))

        val liveText = logFile.readText()
        assertTrue("finalMarker" in liveText, liveText)
        assertTrue(logFile.fileSize() < maxFileSizeBytes, "live file size ${logFile.fileSize()} should be < $maxFileSizeBytes")

        val allTexts = mutableListOf(liveText)
        for (index in 1..maxArchived) {
            val archive = logDir.resolve("ciacola.$index.log")
            val archiveText = archive.readText()
            allTexts += archiveText
            assertTrue(archive.fileSize() >= maxFileSizeBytes, "$archive size ${archive.fileSize()} should be >= $maxFileSizeBytes")
            val expectedRound = rounds - index
            assertTrue("roundMarker$expectedRound failed" in archiveText, "$archive should contain roundMarker$expectedRound failed")
            assertTrue("api_key=${LogRedaction.MASK}" in archiveText, "$archive should redact api_key")
            assertTrue("Bearer ${LogRedaction.MASK}" in archiveText, "$archive should redact Bearer token")
        }

        val combined = allTexts.joinToString("\n")
        for (round in 0 until rounds) {
            assertFalse("rotationSecret$round" in combined, "unredacted rotationSecret$round found in logs")
            assertFalse("bearerSecret$round" in combined, "unredacted bearerSecret$round found in logs")
        }
        for (round in 0 until (rounds - maxArchived)) {
            assertFalse("roundMarker$round failed" in combined, "pruned roundMarker$round failed found in logs")
        }
    }
}

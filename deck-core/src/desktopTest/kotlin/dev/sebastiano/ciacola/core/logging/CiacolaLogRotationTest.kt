package dev.sebastiano.ciacola.core.logging

import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.core.rolling.RollingFileAppender
import ch.qos.logback.core.rolling.SizeBasedTriggeringPolicy
import ch.qos.logback.core.util.Duration
import ch.qos.logback.core.util.FileSize
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * The app log rolls over at [CiacolaLogging.MAX_FILE_SIZE], keeps [CiacolaLogging.MAX_ARCHIVED_FILES]
 * old files, and masks credentials in every file. It uses the real limits, so it writes about
 * 40 MB to a temporary folder.
 */
class CiacolaLogRotationTest {
    private val tempDir: Path = Files.createTempDirectory("ciacola-log-rotation-test")
    private val logger = LoggerFactory.getLogger("dev.sebastiano.ciacola.RotationTest")

    @AfterTest
    fun restoreFallbackConfiguration() {
        CiacolaLogging.resetToFallback()
        tempDir.toFile().deleteRecursively()
    }

    @Test
    fun `the log rolls over at its size limit, prunes old files, and stays redacted`() {
        val logDir = tempDir.resolve("logs")
        val appPaths = CiacolaAppPaths.resolve(
            property = mapOf(CiacolaAppPaths.LOG_DIR_PROPERTY to logDir.toString())::get,
            env = { null },
            hostOs = CiacolaAppPaths.HostOs.MacOs,
            userHome = tempDir.resolve("user-home"),
        )
        val logFile = assertNotNull(CiacolaLogging.install(appPaths, console = false))
        checkFileSizeOnEveryEvent()
        val maxFileSize = FileSize.valueOf(CiacolaLogging.MAX_FILE_SIZE).size
        val maxArchived = CiacolaLogging.MAX_ARCHIVED_FILES
        val rounds = maxArchived + 2
        // Chunks are sized so that the file passes the limit only with a round's last chunk.
        val chunk = "x".repeat(CHUNK_SIZE)
        val chunksPerRound = (maxFileSize / CHUNK_SIZE + 1).toInt()

        repeat(rounds) { round ->
            logger.warn("roundMarker{} failed: api_key=rotationSecret{} Bearer bearerSecret{}", round, round, round)
            repeat(chunksPerRound) { logger.info("filler {}", chunk) }
        }
        logger.info("finalMarker")
        CiacolaLogging.shutdown()

        // One file per round survives: the live file holds only the final line, then the newest
        // rounds fill ciacola.1.log to ciacola.<maxArchived>.log, and older rounds are deleted.
        val logFiles = logDir.listDirectoryEntries().map { it.name }.sorted()
        val expectedFiles = (listOf(CiacolaLogging.LOG_FILE_NAME) + (1..maxArchived).map { "ciacola.$it.log" }).sorted()
        assertEquals(expectedFiles, logFiles)
        assertFalse(logDir.resolve("ciacola.${maxArchived + 1}.log").exists())

        val liveText = logFile.readText()
        assertTrue("finalMarker" in liveText, liveText)
        assertTrue(logFile.fileSize() < maxFileSize, "the live file starts again after the last roll-over")

        for (index in 1..maxArchived) {
            val archived = logDir.resolve("ciacola.$index.log")
            val round = rounds - index
            val text = archived.readText()
            assertTrue(archived.fileSize() >= maxFileSize, "ciacola.$index.log rolled over before the limit")
            assertTrue("roundMarker$round failed" in text, "ciacola.$index.log should hold round $round")
            assertTrue("api_key=${LogRedaction.MASK}" in text, "ciacola.$index.log is not redacted")
            assertTrue("Bearer ${LogRedaction.MASK}" in text, "ciacola.$index.log is not redacted")
        }

        val allText = logDir.listDirectoryEntries().joinToString("\n") { it.readText() }
        for (round in 0 until rounds) {
            assertFalse("rotationSecret$round" in allText, "a secret from round $round reached the log")
            assertFalse("bearerSecret$round" in allText, "a bearer token from round $round reached the log")
        }
        for (round in 0 until rounds - maxArchived) {
            assertFalse("roundMarker$round failed" in allText, "round $round should have been pruned")
        }
    }

    /**
     * Logback checks the file size before it writes an event, but at most once a minute by default.
     * The test checks on every event, so each round's first event rolls the file over.
     */
    private fun checkFileSizeOnEveryEvent() {
        val context = LoggerFactory.getILoggerFactory() as LoggerContext
        val appender = context.getLogger(Logger.ROOT_LOGGER_NAME).getAppender("FILE")
        val policy = (appender as RollingFileAppender<*>).triggeringPolicy as SizeBasedTriggeringPolicy<*>
        policy.checkIncrement = Duration.buildByMilliseconds(0.0)
        policy.start()
    }

    private companion object {
        const val CHUNK_SIZE = 500_000
    }
}

package dev.sebastiano.ciacola.core.logging

import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.util.ContextInitializer
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.slf4j.LoggerFactory

class CiacolaLoggingTest {
    private val tempDir: Path = Files.createTempDirectory("ciacola-logging-test")

    @AfterTest
    fun restoreFallbackConfiguration() {
        val context = LoggerFactory.getILoggerFactory() as LoggerContext
        context.reset()
        ContextInitializer(context).autoConfig()
        tempDir.toFile().deleteRecursively()
    }

    private fun appPaths(vararg properties: Pair<String, String>): CiacolaAppPaths =
        CiacolaAppPaths.resolve(
            property = mapOf(*properties)::get,
            env = { null },
            hostOs = CiacolaAppPaths.HostOs.MacOs,
            userHome = tempDir.resolve("user-home"),
        )

    @Test
    fun `log file defaults to the OS log directory`() {
        val logFile = CiacolaLogging.logFile(appPaths())

        assertEquals(tempDir.resolve("user-home/Library/Logs/Ciacola/ciacola.log").toAbsolutePath(), logFile)
    }

    @Test
    fun `log file follows the home override`() {
        val home = tempDir.resolve("home")

        val logFile = CiacolaLogging.logFile(appPaths(CiacolaAppPaths.HOME_DIR_PROPERTY to home.toString()))

        assertEquals(home.resolve("logs/ciacola.log").toAbsolutePath(), logFile)
    }

    @Test
    fun `log file follows the log directory override over the home override`() {
        val logs = tempDir.resolve("custom-logs")

        val logFile = CiacolaLogging.logFile(
            appPaths(
                CiacolaAppPaths.HOME_DIR_PROPERTY to tempDir.resolve("home").toString(),
                CiacolaAppPaths.LOG_DIR_PROPERTY to logs.toString(),
            ),
        )

        assertEquals(logs.resolve("ciacola.log").toAbsolutePath(), logFile)
    }

    @Test
    fun `uncaught exception on another thread reaches the log file with its stack trace`() {
        val logFile = assertNotNull(
            CiacolaLogging.install(
                appPaths(CiacolaAppPaths.LOG_DIR_PROPERTY to tempDir.resolve("logs").toString()),
                console = false,
            ),
        )
        var forwarded: Throwable? = null
        val worker = Thread { throw NoSuchMethodError("crashMarker42") }
        worker.name = "crashing-worker"
        worker.uncaughtExceptionHandler = CiacolaLogging.uncaughtExceptionHandler { _, t -> forwarded = t }

        worker.start()
        worker.join()
        CiacolaLogging.shutdown()

        val text = logFile.readText()
        assertTrue("Uncaught exception in thread 'crashing-worker'" in text, text)
        assertTrue("java.lang.NoSuchMethodError: crashMarker42" in text, text)
        assertTrue("at dev.sebastiano.ciacola.core.logging.CiacolaLoggingTest" in text, text)
        assertTrue(forwarded is NoSuchMethodError, "the previous handler still receives the exception")
    }

    @Test
    fun `default uncaught handler is installed and chains to the previous one`() {
        val original = Thread.getDefaultUncaughtExceptionHandler()
        var forwarded: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { _, t -> forwarded = t }
        try {
            val logFile = assertNotNull(
                CiacolaLogging.install(
                    appPaths(CiacolaAppPaths.HOME_DIR_PROPERTY to tempDir.resolve("home").toString()),
                    console = false,
                ),
            )
            CiacolaLogging.installUncaughtExceptionHandler()

            val worker = Thread { error("defaultHandlerMarker") }
            worker.start()
            worker.join()
            CiacolaLogging.shutdown()

            assertTrue("defaultHandlerMarker" in logFile.readText())
            assertTrue(forwarded is IllegalStateException)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original)
        }
    }

    @Test
    fun `the same throwable is logged only once`() {
        val logFile = assertNotNull(
            CiacolaLogging.install(
                appPaths(CiacolaAppPaths.HOME_DIR_PROPERTY to tempDir.resolve("home").toString()),
                console = false,
            ),
        )
        val crash = IllegalStateException("onceMarker")

        assertTrue(CiacolaLogging.logUncaught("Window crash", crash))
        assertFalse(CiacolaLogging.logUncaught("Thread crash", crash))
        CiacolaLogging.shutdown()

        assertEquals(1, Regex("onceMarker").findAll(logFile.readText()).count())
    }

    @Test
    fun `startup line names the Java runtime and the log file`() {
        val logFile = assertNotNull(
            CiacolaLogging.install(
                appPaths(CiacolaAppPaths.HOME_DIR_PROPERTY to tempDir.resolve("home").toString()),
                console = false,
            ),
        )

        CiacolaLogging.logStartup(logFile)
        CiacolaLogging.logExit()
        CiacolaLogging.shutdown()

        val text = logFile.readText()
        assertTrue("Ciacola " in text && "starting on" in text && "Java " in text, text)
        assertTrue("Writing the app log to $logFile" in text, text)
        assertTrue("Ciacola exited normally" in text, text)
    }
}

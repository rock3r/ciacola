package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.core.logging.CiacolaLogging
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DeckSwitchTimingLogTest {

    private fun switchOnce(): DeckSwitchTiming {
        var now = 0L
        val timer = DeckSwitchTimer(nanoClock = { now })
        timer.markRequested("foundation", "shaders-quickie-2025")
        now = 40_000_000L
        timer.markPreOpened()
        now = 180_000_000L
        return assertNotNull(timer.markFirstFrameDrawn())
    }

    /** Runs [block] with the app log at [level] in a temporary folder, and returns the log text. */
    private fun withAppLog(level: String, vararg properties: Pair<String, String>, block: () -> Unit): String {
        val tmpDir = Files.createTempDirectory("ciacola-deck-switch-log-")
        val names = listOf(CiacolaLogging.LEVEL_PROPERTY) + properties.map { it.first }
        val previous = names.associateWith { System.getProperty(it) }
        try {
            System.setProperty(CiacolaLogging.LEVEL_PROPERTY, level)
            properties.forEach { (name, value) -> System.setProperty(name, value) }
            val appPaths = CiacolaAppPaths.resolve(
                property = mapOf(CiacolaAppPaths.LOG_DIR_PROPERTY to tmpDir.resolve("logs").toString())::get,
                env = { null },
                hostOs = CiacolaAppPaths.HostOs.MacOs,
                userHome = tmpDir.resolve("user-home"),
            )
            val logFile: Path = assertNotNull(CiacolaLogging.install(appPaths, console = false))
            block()
            CiacolaLogging.shutdown()
            return logFile.readText()
        } finally {
            previous.forEach { (name, value) ->
                if (value == null) System.clearProperty(name) else System.setProperty(name, value)
            }
            CiacolaLogging.resetToFallback()
            tmpDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `a deck switch timing goes to the app log at DEBUG by default`() {
        val log = withAppLog("DEBUG") { switchOnce() }
        val expected = "DEBUG ["
        assertTrue(
            log.lines().any {
                expected in it && "deck-switch foundation -> shaders-quickie-2025: preOpen=40ms firstFrame=180ms" in it
            },
            "Expected the timing line at DEBUG, got:\n$log",
        )
    }

    @Test
    fun `a deck switch timing is not in the default INFO log unless requested`() {
        val quiet = withAppLog("INFO") { switchOnce() }
        assertTrue("deck-switch" !in quiet, "Expected no timing line at INFO, got:\n$quiet")

        val requested = withAppLog("INFO", DECK_SWITCH_LOG_PROPERTY to "true") { switchOnce() }
        assertTrue(
            requested.lines().any { "INFO  [" in it && "deck-switch foundation -> shaders-quickie-2025" in it },
            "Expected the timing line at INFO when requested, got:\n$requested",
        )
    }
}

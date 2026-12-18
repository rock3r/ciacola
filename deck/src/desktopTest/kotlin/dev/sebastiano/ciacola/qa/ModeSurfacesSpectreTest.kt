package dev.sebastiano.ciacola.qa

import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

/**
 * Real-window check that windows and overlays follow the Studio mode ([ModeSurfacesScenario]):
 * Present hides the Review panel, Review brings it back, Edit closes it, and the warm-up notice at the
 * 640 × 420 minimum window is small, closable and stays on the stage.
 *
 * The scenario runs the real application in a separate JVM, on a copy of a bundled deck. Set
 * `CIACOLA_SPECTRE_CAPTURE_DIR` to keep the screenshots.
 */
class ModeSurfacesSpectreTest {

    @Test
    fun windowsAndOverlaysFollowTheStudioMode(): Unit = runSpectreTest(timeout = 300.seconds) {
        val root = Files.createTempDirectory("mode-surfaces").toFile()
        val decks = File(root, "decks").apply { mkdirs() }
        File(root, "settings.gradle.kts").writeText("// Marks the workspace root.\n")
        val source = File("src/desktopMain/resources/decks").absoluteFile
        File(source, "$DECK.deck.json").copyTo(File(decks, "$DECK.deck.json"))
        File(source, "$DECK.assets").takeIf { it.isDirectory }?.copyRecursively(File(decks, "$DECK.assets"))
        val shots = defaultSpectreCaptureDir() ?: File(root, "shots")
        val output = File(root, "scenario-output.txt")
        val classpath = System.getProperty(CHILD_CLASSPATH_PROPERTY)?.takeIf { it.isNotBlank() }
            ?: fail("$CHILD_CLASSPATH_PROPERTY is not set: run this test with ./gradlew :deck:spectreTest")
        val java = ProcessHandle.current().info().command().orElseGet { File(System.getProperty("java.home"), "bin/java").path }
        val command = listOf(
            java,
            "-Xmx3g",
            "-Djava.awt.headless=false",
            "-Dapple.awt.UIElement=true",
            "-Dciacola.cli.server=false",
            "-Duser.dir=${root.path}",
            "-Dciacola.home.dir=${File(root, "home").path}",
            "-Dciacola.decks.dir=${decks.path}",
            "-Dciacola.deck=$DECK",
            "-cp",
            classpath,
            ModeSurfacesScenario::class.java.name,
            shots.path,
        )
        val process = ProcessBuilder(command).directory(root).redirectErrorStream(true).redirectOutput(output).start()
        try {
            val finished = process.waitFor(SCENARIO_WAIT_SECONDS, TimeUnit.SECONDS)
            val log = output.readText()
            log.lineSequence().filter { it.startsWith("MODES ") }.forEach(::println)
            if (!finished) fail("The scenario did not finish in $SCENARIO_WAIT_SECONDS s.\n${log.takeLast(LOG_TAIL)}")
            if (process.exitValue() != 0 || ModeSurfacesScenario.PASSED !in log) {
                fail("The scenario failed (exit ${process.exitValue()}).\n${log.takeLast(LOG_TAIL)}")
            }
        } finally {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
            process.waitFor(10, TimeUnit.SECONDS)
            root.deleteRecursively()
        }
    }

    private companion object {
        const val DECK = "foundation"
        const val SCENARIO_WAIT_SECONDS = 240L
        const val LOG_TAIL = 8_000
        const val CHILD_CLASSPATH_PROPERTY = "ciacola.spectre.childClasspath"
    }
}

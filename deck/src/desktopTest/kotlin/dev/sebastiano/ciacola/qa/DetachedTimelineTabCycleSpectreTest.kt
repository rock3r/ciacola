package dev.sebastiano.ciacola.qa

import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

/**
 * Tab and Shift+Tab go round the detached timeline window with no invisible stop and no trap.
 *
 * Before this test, the window's root and the timeline panel inside it were Tab stops. Both cover
 * the whole window and draw no focus ring, so the user saw no focus at all on them.
 *
 * The test runs [DetachedTimelineTabCycleScenario] in a separate JVM, on a copy of the `foundation`
 * sample deck. The scenario starts the real application (`main`), opens the detached window with
 * `F6`, and sends its keys straight to that window. It uses synthetic input only.
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to keep the PNG crops of the window and of each stop.
 */
class DetachedTimelineTabCycleSpectreTest {

    @Test
    fun tabAndShiftTabGoRoundTheDetachedTimelineWindow(): Unit = runSpectreTest(timeout = 300.seconds) {
        val root = Files.createTempDirectory("detached-tab-cycle").toFile()
        val decks = prepareWorkspace(root)
        val shots = defaultSpectreCaptureDir() ?: File(root, "shots")
        val output = File(root, "scenario-output.txt")
        val process = ProcessBuilder(scenarioCommand(root, decks, shots))
            .directory(root)
            .redirectErrorStream(true)
            .redirectOutput(output)
            .start()
        try {
            val finished = process.waitFor(SCENARIO_WAIT_SECONDS, TimeUnit.SECONDS)
            val log = output.readText()
            val walk = log.lineSequence().filter { it.startsWith("detached-tab: ") }.toList()
            walk.forEach(::println)
            File(shots.apply { mkdirs() }, "detached-tab-walk.txt").writeText(walk.joinToString("\n", postfix = "\n"))
            if (!finished) fail("The scenario did not finish in $SCENARIO_WAIT_SECONDS s.\n${log.takeLast(LOG_TAIL)}")
            if (process.exitValue() != 0 || DetachedTimelineTabCycleScenario.PASSED !in log) {
                fail("The scenario failed (exit ${process.exitValue()}).\n${log.takeLast(LOG_TAIL)}")
            }
        } finally {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
            process.waitFor(10, TimeUnit.SECONDS)
            root.deleteRecursively()
        }
    }

    /** A workspace with its own copy of the deck, so the test never edits the checked-in one. */
    private fun prepareWorkspace(root: File): File {
        File(root, "settings.gradle.kts").writeText("// Marks the workspace root.\n")
        val decks = File(root, "decks").apply { mkdirs() }
        val source = File("src/desktopMain/resources/decks").absoluteFile
        File(source, "$DECK.deck.json").copyTo(File(decks, "$DECK.deck.json"))
        File(source, "$DECK.assets").takeIf { it.isDirectory }?.copyRecursively(File(decks, "$DECK.assets"))
        return decks
    }

    private fun scenarioCommand(root: File, decks: File, shots: File): List<String> {
        val classpath = System.getProperty(CHILD_CLASSPATH_PROPERTY)?.takeIf { it.isNotBlank() }
            ?: fail("$CHILD_CLASSPATH_PROPERTY is not set: run this test with ./gradlew :deck:spectreTest")
        val java = ProcessHandle.current().info().command().orElseGet {
            File(System.getProperty("java.home"), "bin/java").path
        }
        return listOf(
            java,
            "-Xmx3g",
            "-Djava.awt.headless=false",
            // No Dock icon and no activation: the app never takes the screen or the keyboard.
            "-Dapple.awt.UIElement=true",
            "-Dciacola.cli.server=false",
            "-Duser.dir=${root.path}",
            "-Dciacola.home.dir=${File(root, "home").path}",
            "-Dciacola.decks.dir=${decks.path}",
            "-Dciacola.deck=$DECK",
            "-cp",
            classpath,
            DetachedTimelineTabCycleScenario::class.java.name,
            shots.path,
        )
    }

    private companion object {
        const val DECK = "foundation"
        const val SCENARIO_WAIT_SECONDS = 240L
        const val LOG_TAIL = 8_000
        const val CHILD_CLASSPATH_PROPERTY = "ciacola.spectre.childClasspath"
    }
}

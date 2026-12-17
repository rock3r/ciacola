package dev.sebastiano.ciacola.qa

import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

/**
 * Tab and Shift+Tab go round the whole Studio window and come back to the stage, with no invisible
 * stop and no trap. Each part of the App Bar (#701) is one stop on the way.
 *
 * Before this test, the timeline's docked root (the focus fallback for the timeline keys) was a Tab
 * stop. It covers the stage and the panels and draws no focus ring, so Shift+Tab from the stage
 * stopped on it. Its focus recovery also took the keyboard back from the App Bar one frame after Tab
 * or Shift+Tab reached it, so the App Bar was never a stop, and Shift+Tab stayed on the invisible
 * root for ever.
 *
 * The test runs [StudioTabCycleScenario] in a separate JVM, on a copy of the `foundation` sample
 * deck. The scenario starts the real application (`main`), so the App Bar, the stage, the timeline
 * and the inspector all take part, as they do for a user. It uses synthetic input only.
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to keep the PNG crops of each App Bar stop.
 */
class StudioTabCycleSpectreTest {

    @Test
    fun tabAndShiftTabGoRoundTheWholeStudioWindow(): Unit = runSpectreTest(timeout = 300.seconds) {
        val root = Files.createTempDirectory("studio-tab-cycle").toFile()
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
            val walk = log.lineSequence().filter { it.startsWith("tab-cycle: ") }.toList()
            walk.forEach(::println)
            File(shots.apply { mkdirs() }, "tab-cycle-walk.txt").writeText(walk.joinToString("\n", postfix = "\n"))
            if (!finished) fail("The scenario did not finish in $SCENARIO_WAIT_SECONDS s.\n${log.takeLast(LOG_TAIL)}")
            if (process.exitValue() != 0 || StudioTabCycleScenario.PASSED !in log) {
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
            StudioTabCycleScenario::class.java.name,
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

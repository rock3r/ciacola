package dev.sebastiano.ciacola.qa

import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

/**
 * The real Studio menu bar and the keys of its items (#512). The test runs [MenuBarKeymapScenario]
 * in a separate JVM on a copy of a bundled deck. The scenario starts the real application with the
 * menu bar drawn in the Story window, reads and opens the real menus, and presses the real keys of
 * View ▸ Issues. The test fails when the scenario fails or the log shows an exception.
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to keep the menu and window images.
 */
class MenuBarKeymapSpectreTest {

    @Test
    fun eachCommandHasOneMenuItemAndItsKeysRunItOnce(): Unit = runSpectreTest(timeout = 300.seconds) {
        val root = Files.createTempDirectory("menu-bar-keymap").toFile()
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
            log.lineSequence().filter { it.startsWith("SMOKE ") }.forEach(::println)
            if (!finished) fail("The scenario did not finish in $SCENARIO_WAIT_SECONDS s.\n${log.takeLast(LOG_TAIL)}")
            if (process.exitValue() != 0 || MenuBarKeymapScenario.PASSED !in log) {
                fail("The scenario failed (exit ${process.exitValue()}).\n${log.takeLast(LOG_TAIL)}")
            }
            val exceptions = log.lines().filter { EXCEPTION.containsMatchIn(it) }
            if (exceptions.isNotEmpty()) fail("The app log shows exceptions:\n${exceptions.joinToString("\n")}")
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
            // The menu bar draws in the Story window, so the scenario can open its menus.
            "-Dapple.laf.useScreenMenuBar=false",
            "-Dciacola.cli.server=false",
            "-Duser.dir=${root.path}",
            "-Dciacola.home.dir=${File(root, "home").path}",
            "-Dciacola.decks.dir=${decks.path}",
            "-Dciacola.deck=$DECK",
            "-cp",
            classpath,
            MenuBarKeymapScenario::class.java.name,
            shots.path,
        )
    }

    private companion object {
        // Its themes include a light one ("keynoteLight"), so the scenario sees both Studio themes.
        const val DECK = "foundation"
        val EXCEPTION = Regex("""\b\w+(Exception|Error)\b(:|\s+at\b|$)""")
        const val SCENARIO_WAIT_SECONDS = 240L
        const val LOG_TAIL = 8_000
        const val CHILD_CLASSPATH_PROPERTY = "ciacola.spectre.childClasspath"
    }
}

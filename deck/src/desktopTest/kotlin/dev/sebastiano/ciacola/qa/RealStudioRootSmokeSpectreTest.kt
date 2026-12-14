package dev.sebastiano.ciacola.qa

import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

/**
 * A smoke check of the real Studio root in `Main.kt`, which the QA harness does not use (#228).
 *
 * The test runs [RealStudioRootScenario] in a separate JVM, on copies of two bundled decks. The
 * scenario starts the real application and drives it with synthetic input only: it steps forward and
 * back, jumps to a slide, and checks that the breadcrumb follows and that stepping does not recompose
 * the Studio root. It opens and closes the Presenter window, the Review panel, the Issues dock and (in
 * Present mode) the lint window twice each, and switches deck with the Review panel open. The test
 * fails when the scenario fails or the log shows an exception.
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to keep the Story window screenshots.
 */
class RealStudioRootSmokeSpectreTest {

    @Test
    fun theRealStudioRootFollowsNavigationAndWindowToggles(): Unit = runSpectreTest(timeout = 300.seconds) {
        val root = Files.createTempDirectory("real-studio-root").toFile()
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
            if (process.exitValue() != 0 || RealStudioRootScenario.PASSED !in log) {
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

    /** A workspace with its own copies of the decks, so the test never edits the checked-in ones. */
    private fun prepareWorkspace(root: File): File {
        File(root, "settings.gradle.kts").writeText("// Marks the workspace root.\n")
        val decks = File(root, "decks").apply { mkdirs() }
        val source = File("src/desktopMain/resources/decks").absoluteFile
        for (deck in DECKS) {
            File(source, "$deck.deck.json").copyTo(File(decks, "$deck.deck.json"))
            File(source, "$deck.assets").takeIf { it.isDirectory }?.copyRecursively(File(decks, "$deck.assets"))
        }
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
            "-Dciacola.deck=${DECKS.first()}",
            "-cp",
            classpath,
            RealStudioRootScenario::class.java.name,
            decks.path,
            shots.path,
        )
    }

    private companion object {
        val DECKS = listOf("jewel-talk-2024", "foundation")
        val EXCEPTION = Regex("""\b\w+(Exception|Error)\b(:|\s+at\b|$)""")
        const val SCENARIO_WAIT_SECONDS = 240L
        const val LOG_TAIL = 8_000
        const val CHILD_CLASSPATH_PROPERTY = "ciacola.spectre.childClasspath"
    }
}

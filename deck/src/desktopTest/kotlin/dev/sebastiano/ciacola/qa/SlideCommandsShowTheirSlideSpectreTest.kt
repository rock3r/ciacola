package dev.sebastiano.ciacola.qa

import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.GraphicsEnvironment
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import org.junit.Assume.assumeTrue

/**
 * The slide commands show the slide they leave behind, on the stage, in the timeline and in the
 * breadcrumb. Insert Slide and Duplicate Slide used to change the slide count while the whole Studio
 * stayed on the previous slide: the edit rebuilt the stage's animatic, and the seek to the new slide
 * went to the animatic that was being replaced.
 *
 * The test runs [SlideCommandsScenario] in a separate JVM, on a copy of the `jewel-talk-2024` deck.
 * The scenario starts the real application (`main`) and drives it with real keyboard and mouse input
 * from `java.awt.Robot`, because the synthetic events of the QA harness did not show the bug. A separate
 * JVM keeps the application's windows, system properties and `exitProcess` away from the other tests in
 * this JVM, and the test always ends that JVM.
 *
 * Real input needs a real, focusable app window, so the test runs only with
 * `-Pciacola.sckRecording=true` (which turns off `apple.awt.UIElement`), and it takes over the screen
 * while it runs:
 *
 * ```bash
 * ./gradlew :deck:spectreTest --tests '*SlideCommandsShowTheirSlideSpectreTest*' -Pciacola.sckRecording=true
 * ```
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to save a screenshot after each command.
 */
class SlideCommandsShowTheirSlideSpectreTest {

    @Test
    fun insertDuplicateMoveAndDeleteShowTheSlideTheyLeaveBehind(): Unit = runSpectreTest(timeout = 300.seconds) {
        assumeTrue(
            "Needs real input: run with -Pciacola.sckRecording=true",
            System.getProperty("apple.awt.UIElement") == "false" && !GraphicsEnvironment.isHeadless(),
        )
        val root = Files.createTempDirectory("slide-commands").toFile()
        val decks = prepareWorkspace(root)
        val output = File(root, "scenario-output.txt")
        val process = ProcessBuilder(scenarioCommand(root, decks))
            .directory(root)
            .redirectErrorStream(true)
            .redirectOutput(output)
            .start()
        try {
            val finished = process.waitFor(SCENARIO_WAIT_SECONDS, TimeUnit.SECONDS)
            val log = output.readText()
            if (!finished) fail("The scenario did not finish in $SCENARIO_WAIT_SECONDS s.\n${log.takeLast(LOG_TAIL)}")
            if (process.exitValue() != 0 || SlideCommandsScenario.PASSED !in log) {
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
        File(source, "$DECK.assets").copyRecursively(File(decks, "$DECK.assets"))
        return decks
    }

    /**
     * The same Java as this JVM and the test runtime class path, with the workspace set through system
     * properties. The `spectreTest` task passes the class path in [CHILD_CLASSPATH_PROPERTY], because
     * `java.class.path` can be only Gradle's worker class path.
     */
    private fun scenarioCommand(root: File, decks: File): List<String> {
        val classpath = System.getProperty(CHILD_CLASSPATH_PROPERTY)?.takeIf { it.isNotBlank() }
            ?: fail("$CHILD_CLASSPATH_PROPERTY is not set: run this test with ./gradlew :deck:spectreTest")
        val java = ProcessHandle.current().info().command().orElseGet {
            File(System.getProperty("java.home"), "bin/java").path
        }
        return listOf(
            java,
            "-Xmx3g",
            "-Djava.awt.headless=false",
            "-Dapple.awt.UIElement=false",
            "-Duser.dir=${root.path}",
            "-Dciacola.home.dir=${File(root, "home").path}",
            "-Dciacola.decks.dir=${decks.path}",
            "-Dciacola.deck=$DECK",
            "-cp",
            classpath,
            SlideCommandsScenario::class.java.name,
            decks.path,
        )
    }

    private companion object {
        const val DECK = "jewel-talk-2024"
        const val SCENARIO_WAIT_SECONDS = 240L
        const val LOG_TAIL = 6_000
        const val CHILD_CLASSPATH_PROPERTY = "ciacola.spectre.childClasspath"
    }
}

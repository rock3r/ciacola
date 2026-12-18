package dev.sebastiano.ciacola.qa

import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

/**
 * An idle Studio draws no frames.
 *
 * Before this check, the ambient loop clock asked for a frame on every display refresh while Studio
 * was open in Edit mode, also on slides with no loops. Studio drew about 120 frames a second while
 * nobody touched it. That cost CPU and GPU time, and it made Skiko force a garbage collection every
 * 30 seconds (it does so after 1,000 frames in 30 seconds). The Presenter window and the Story
 * window also woke each other on every refresh, because the Presenter's slide previews wrote their
 * sizes into the stage's registries.
 *
 * The test runs [IdleFramesScenario] in a separate JVM on copies of the bundled talk deck, with the
 * presentation warm-up off, because the warm-up draws on purpose. For each state the scenario counts
 * the frames that every window draws in [IdleFramesScenario.MEASURE_MS] while nothing happens. The
 * test fails when a window draws more than [MAX_IDLE_FRAMES] of them. A window that asks for frames
 * all the time draws far more, even when macOS slows it down to about three frames a second.
 */
class IdleFramesSpectreTest {

    @Test
    fun anIdleStudioDrawsNoFrames(): Unit = runSpectreTest(timeout = 330.seconds) {
        val root = Files.createTempDirectory("idle-frames").toFile()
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
            val lines = log.lines().filter { it.startsWith(IdleFramesScenario.LINE_PREFIX) }
            lines.forEach(::println)
            if (!finished) fail("The scenario did not finish in $SCENARIO_WAIT_SECONDS s.\n${log.takeLast(LOG_TAIL)}")
            if (process.exitValue() != 0 || IdleFramesScenario.DONE !in log) {
                fail("The scenario failed (exit ${process.exitValue()}).\n${log.takeLast(LOG_TAIL)}")
            }
            assertTrue(lines.isNotEmpty(), "The scenario measured nothing.\n${log.takeLast(LOG_TAIL)}")
            // A real pointer over a window is input: the window may draw hover states and tooltips
            // then. That allows a few dozen frames, still far fewer than a window that never stops.
            val busy = lines.filter {
                val frames = FRAMES.find(it)?.groupValues?.get(1)?.toLong() ?: 0L
                frames > if ("pointer=true" in it) MAX_FRAMES_UNDER_POINTER else MAX_IDLE_FRAMES
            }
            assertTrue(busy.isEmpty(), "An idle window draws at most $MAX_IDLE_FRAMES frames:\n${busy.joinToString("\n")}")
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
            // No Dock icon and no activation: the app never takes the screen or the keyboard.
            "-Dapple.awt.UIElement=true",
            "-Dciacola.cli.server=false",
            // The presentation warm-up draws on purpose until it is done.
            "-Dciacola.debug.warmUp=off",
            "-Duser.dir=${root.path}",
            "-Dciacola.home.dir=${File(root, "home").path}",
            "-Dciacola.decks.dir=${decks.path}",
            "-Dciacola.deck=$DECK",
            "-cp",
            classpath,
            IdleFramesScenario::class.java.name,
        )
    }

    private companion object {
        const val DECK = "jewel-talk-2024"

        /** Frames an idle window may draw in one measurement, for a stray repaint from the system. */
        const val MAX_IDLE_FRAMES = 3L

        /**
         * Frames a window may draw while the real pointer is over it. A window that asks for a frame
         * on every refresh draws hundreds in one measurement.
         */
        const val MAX_FRAMES_UNDER_POINTER = 100L
        val FRAMES = Regex("""frames=(\d+)""")
        const val SCENARIO_WAIT_SECONDS = 270L
        const val LOG_TAIL = 8_000
        const val CHILD_CLASSPATH_PROPERTY = "ciacola.spectre.childClasspath"
    }
}

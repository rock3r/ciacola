package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CURRENT_DECK_FORMAT_VERSION
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.GraphicsEnvironment
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.Json
import org.junit.Assume.assumeTrue

/**
 * An exit set to "After previous" onto step 0 keeps its bar on its element's timeline row and plays
 * animated in the slide's entrance, after the enter it follows.
 *
 * The test runs [StepZeroExitScenario] in a separate JVM (like [SlideCommandsShowTheirSlideSpectreTest])
 * on a small deck it writes: slide 2 has a `⌘V` text that enters with the slide, exits on a click,
 * enters again and exits again. The scenario starts the real application and uses real input from
 * `java.awt.Robot`: it selects the first exit's bar, sets its Start to After previous in the Animate
 * pane, checks the bar, then plays the slide's arrival and samples the stage while the text fades
 * in and out.
 *
 * ```bash
 * ./gradlew :deck:spectreTest --tests '*StepZeroExitSpectreTest*' -Pciacola.sckRecording=true
 * ```
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to save the timeline row and mid-animation stage frames.
 */
class StepZeroExitSpectreTest {

    @Test
    fun anAfterPreviousExitOnStepZeroStaysOnItsRowAndAnimates(): Unit = runSpectreTest(timeout = 300.seconds) {
        assumeTrue(
            "Needs real input: run with -Pciacola.sckRecording=true",
            System.getProperty("apple.awt.UIElement") == "false" && !GraphicsEnvironment.isHeadless(),
        )
        val root = Files.createTempDirectory("step-zero-exit").toFile()
        File(root, "settings.gradle.kts").writeText("// Marks the workspace root.\n")
        val decks = File(root, "decks").apply { mkdirs() }
        File(decks, "$DECK.deck.json").writeText(Json { encodeDefaults = false; explicitNulls = false }.encodeToString(DeckDocument.serializer(), deck()))
        val output = File(root, "scenario-output.txt")
        val process = ProcessBuilder(command(root, decks)).directory(root).redirectErrorStream(true).redirectOutput(output).start()
        try {
            val finished = process.waitFor(240L, TimeUnit.SECONDS)
            val log = output.readText()
            if (!finished) fail("The scenario did not finish.\n${log.takeLast(LOG_TAIL)}")
            if (process.exitValue() != 0 || StepZeroExitScenario.PASSED !in log) {
                fail("The scenario failed (exit ${process.exitValue()}).\n${log.takeLast(LOG_TAIL)}")
            }
            println(log.lines().filter { it.startsWith("step-zero-exit:") }.joinToString("\n"))
        } finally {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
            process.waitFor(10, TimeUnit.SECONDS)
            root.deleteRecursively()
        }
    }

    private fun command(root: File, decks: File): List<String> {
        val classpath = System.getProperty("ciacola.spectre.childClasspath")?.takeIf { it.isNotBlank() }
            ?: fail("ciacola.spectre.childClasspath is not set: run this test with ./gradlew :deck:spectreTest")
        val java = ProcessHandle.current().info().command().orElseGet { File(System.getProperty("java.home"), "bin/java").path }
        return listOf(
            java, "-Xmx3g", "-Djava.awt.headless=false", "-Dapple.awt.UIElement=false",
            "-Duser.dir=${root.path}", "-Dciacola.home.dir=${File(root, "home").path}",
            "-Dciacola.decks.dir=${decks.path}", "-Dciacola.deck=$DECK",
            "-cp", classpath, StepZeroExitScenario::class.java.name, decks.path,
        )
    }

    private fun text(id: String, value: String, y: Double, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 360.0, y = y, w = 1200.0, h = 300.0),
        text = TextPayload(RichTextValue.Plain(value), size = 220.0),
        builds = builds.toList(),
    )

    private fun deck() = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = DECK,
        title = "Step zero exit",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(id = "s1", nodes = listOf(text("title", "Before", 60.0))),
            SlideSpec(
                id = "s2",
                beats = List(4) { BeatSpec() },
                nodes = listOf(
                    text(
                        StepZeroExitScenario.NODE, "⌘V", 390.0,
                        Build.Enter(beat = 0, effect = "dissolve", durationMs = 800),
                        Build.Exit(beat = 1, effect = "dissolve", durationMs = 1400),
                        Build.Enter(beat = 2, effect = "dissolve", durationMs = 600),
                        Build.Exit(beat = 3, effect = "dissolve", durationMs = 600),
                    ),
                ),
            ),
        ),
    )

    private companion object {
        const val DECK = "step-zero-exit"
        const val LOG_TAIL = 6_000
    }
}

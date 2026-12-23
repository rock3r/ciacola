package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CURRENT_DECK_FORMAT_VERSION
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.Json

/**
 * A whole presenting session in the real application, driven only by the keys a presentation clicker
 * sends (#327): enter Present, step builds both ways across a slide boundary, blank and resume, and
 * exit, from the slides window and then from the Presenter window ([ClickerSessionScenario]). There it
 * also opens the quick slide jump behind a blackout, and steps right after a jump.
 *
 * The scenario runs in a separate JVM on a small deck this test writes. It saves a video and one
 * picture per step in `CIACOLA_SPECTRE_CAPTURE_DIR`, or else in `build/qa/clicker-session`.
 *
 * ```bash
 * ./gradlew :deck:spectreTest --tests '*ClickerSessionSpectreTest*'
 * ```
 */
class ClickerSessionSpectreTest {

    @Test
    fun aClickerAloneRunsAWholePresentingSession(): Unit = runSpectreTest(timeout = 340.seconds) {
        val root = Files.createTempDirectory("clicker-session").toFile()
        File(root, "settings.gradle.kts").writeText("// Marks the workspace root.\n")
        val decks = File(root, "decks").apply { mkdirs() }
        File(decks, "$DECK.deck.json").writeText(
            Json { encodeDefaults = false; explicitNulls = false }.encodeToString(DeckDocument.serializer(), deck()),
        )
        val evidence = (defaultSpectreCaptureDir() ?: File("build/qa/clicker-session")).absoluteFile.apply { mkdirs() }
        val output = File(root, "scenario-output.txt")
        val process = ProcessBuilder(command(root, decks, evidence))
            .directory(root).redirectErrorStream(true).redirectOutput(output).start()
        try {
            val finished = process.waitFor(SCENARIO_WAIT_SECONDS, TimeUnit.SECONDS)
            val log = output.readText()
            // The app log of a run that passed too: it shows what the app did with each held key.
            File(evidence, "clicker-session.log").writeText(log)
            log.lineSequence().filter { it.startsWith("CLICKER ") }.forEach(::println)
            if (!finished) fail("The scenario did not finish in $SCENARIO_WAIT_SECONDS s.\n${log.takeLast(LOG_TAIL)}")
            if (process.exitValue() != 0 || ClickerSessionScenario.PASSED !in log) {
                fail("The scenario failed (exit ${process.exitValue()}).\n${log.takeLast(LOG_TAIL)}")
            }
        } finally {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
            process.waitFor(10, TimeUnit.SECONDS)
            root.deleteRecursively()
        }
    }

    private fun command(root: File, decks: File, evidence: File): List<String> {
        val classpath = System.getProperty("ciacola.spectre.childClasspath")?.takeIf { it.isNotBlank() }
            ?: fail("ciacola.spectre.childClasspath is not set: run this test with ./gradlew :deck:spectreTest")
        val java = ProcessHandle.current().info().command().orElseGet { File(System.getProperty("java.home"), "bin/java").path }
        return listOf(
            java, "-Xmx3g", "-Djava.awt.headless=false", "-Dapple.awt.UIElement=true",
            "-Dciacola.cli.server=false",
            // The scenario reads each step from the app log, and no warm-up notice needs a click.
            "-Dciacola.log.level=DEBUG", "-Dciacola.debug.warmUp=off",
            "-Duser.dir=${root.path}", "-Dciacola.home.dir=${File(root, "home").path}",
            "-Dciacola.decks.dir=${decks.path}", "-Dciacola.deck=$DECK",
            "-cp", classpath, ClickerSessionScenario::class.java.name, evidence.path,
        )
    }

    /** Slide 1 has three build steps, slide 2 has two, and slide 3 has one. */
    private fun deck() = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = DECK,
        title = "Clicker session",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(slide(1, "#1D4ED8", steps = 3), slide(2, "#047857", steps = 2), slide(3, "#B45309", steps = 1)),
    )

    private fun slide(number: Int, background: String, steps: Int) = SlideSpec(
        id = "s$number",
        background = Fill.Solid(background),
        beats = List(steps) { BeatSpec(notes = "Slide $number, build ${it + 1}") },
        nodes = List(steps) { step ->
            NodeSpec(
                id = "s$number-build${step + 1}",
                frame = FrameSpec(x = 160.0, y = 80.0 + 300.0 * step, w = 1600.0, h = 240.0),
                text = TextPayload(RichTextValue.Plain("Slide $number, build ${step + 1}"), size = 150.0),
                builds = if (step == 0) emptyList() else listOf(Build.Enter(beat = step, effect = "dissolve", durationMs = 300)),
            )
        },
    )

    private companion object {
        const val DECK = "clicker-session"
        const val SCENARIO_WAIT_SECONDS = 280L
        const val LOG_TAIL = 8_000
    }
}

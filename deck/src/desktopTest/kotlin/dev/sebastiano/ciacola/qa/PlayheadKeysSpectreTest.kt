package dev.sebastiano.ciacola.qa

import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.GraphicsEnvironment
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assume.assumeTrue

/**
 * The playhead keys work from the stage and from the timeline, and stay away from text fields and
 * popups. The arrows used to move the playhead only while the stage had focus, with nothing to show
 * that it had.
 *
 * The test runs [PlayheadKeysScenario] in a separate JVM, on a copy of the `jewel-talk-2024` deck, once
 * with Studio in its dark theme and once in its light theme. The scenario starts the real application
 * (`main`) and drives it with real keyboard and mouse input from `java.awt.Robot`, reading every key
 * from the app's keymap. See [SlideCommandsShowTheirSlideSpectreTest] for why it needs its own JVM.
 *
 * Real input needs a real, focusable app window, so the test runs only with
 * `-Pciacola.sckRecording=true`, and it takes over the screen while it runs:
 *
 * ```bash
 * ./gradlew :deck:spectreTest --tests '*PlayheadKeysSpectreTest*' -Pciacola.sckRecording=true
 * ```
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to save screenshots of the stage and the timeline, focused and not.
 */
class PlayheadKeysSpectreTest {

    @Test
    fun playheadKeysFollowFocusInTheDarkTheme(): Unit = runScenario(light = false)

    @Test
    fun playheadKeysFollowFocusInTheLightTheme(): Unit = runScenario(light = true)

    private fun runScenario(light: Boolean): Unit = runSpectreTest(timeout = 300.seconds) {
        assumeTrue(
            "Needs real input: run with -Pciacola.sckRecording=true",
            System.getProperty("apple.awt.UIElement") == "false" && !GraphicsEnvironment.isHeadless(),
        )
        val root = Files.createTempDirectory("playhead-keys").toFile()
        val decks = prepareWorkspace(root, light)
        val output = File(root, "scenario-output.txt")
        val process = ProcessBuilder(scenarioCommand(root, decks, light))
            .directory(root)
            .redirectErrorStream(true)
            .redirectOutput(output)
            .start()
        try {
            val finished = process.waitFor(SCENARIO_WAIT_SECONDS, TimeUnit.SECONDS)
            val log = output.readText()
            if (!finished) fail("The scenario did not finish in $SCENARIO_WAIT_SECONDS s.\n${log.takeLast(LOG_TAIL)}")
            if (process.exitValue() != 0 || PlayheadKeysScenario.PASSED !in log) {
                fail("The scenario failed (exit ${process.exitValue()}).\n${log.takeLast(LOG_TAIL)}")
            }
        } finally {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
            process.waitFor(10, TimeUnit.SECONDS)
            root.deleteRecursively()
        }
    }

    /**
     * A workspace with its own copy of the deck, so the test never edits the checked-in one. For the
     * light run, the copy opens on its light theme with a light Studio preset.
     */
    private fun prepareWorkspace(root: File, light: Boolean): File {
        File(root, "settings.gradle.kts").writeText("// Marks the workspace root.\n")
        val decks = File(root, "decks").apply { mkdirs() }
        val source = File("src/desktopMain/resources/decks").absoluteFile
        val deck = File(decks, "$DECK.deck.json")
        File(source, "$DECK.deck.json").copyTo(deck)
        File(source, "$DECK.assets").copyRecursively(File(decks, "$DECK.assets"))
        if (light) deck.writeText(withLightStudioTheme(deck.readText()))
        return decks
    }

    private fun withLightStudioTheme(deckJson: String): String {
        val json = Json { prettyPrint = true }
        val root = Json.parseToJsonElement(deckJson) as JsonObject
        val themes = root.getValue("themes") as JsonObject
        val lightTheme = themes.getValue("light") as JsonObject
        val updated = JsonObject(
            root + mapOf(
                "defaultTheme" to JsonPrimitive("light"),
                "themes" to JsonObject(themes + ("light" to JsonObject(lightTheme + ("preset" to JsonPrimitive("keynoteLight"))))),
            ),
        )
        return json.encodeToString(JsonObject.serializer(), updated)
    }

    private fun scenarioCommand(root: File, decks: File, light: Boolean): List<String> {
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
            PlayheadKeysScenario::class.java.name,
            if (light) "light" else "dark",
        )
    }

    private companion object {
        const val DECK = "jewel-talk-2024"
        const val SCENARIO_WAIT_SECONDS = 240L
        const val LOG_TAIL = 6_000
        const val CHILD_CLASSPATH_PROPERTY = "ciacola.spectre.childClasspath"
    }
}

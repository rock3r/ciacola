package dev.sebastiano.ciacola.qa

import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Real-window checks of a deck that has nothing to show, on throwaway decks made in a temp folder: a
 * deck file cut off in the middle (broken JSON) and a deck with no slides.
 *
 * - Switching to the broken deck keeps the App Bar and the deck switcher, shows the file name and the
 *   error position in place, offers to reopen the previous deck, and does not make the broken deck the
 *   remembered deck. Starting the app on the broken deck shows the same panel. Tracks, Presenter and
 *   Insert are disabled, a click on them changes nothing, and the save state reads "Not loaded".
 * - The empty deck says "No slides", does not start Present, has Tracks and Presenter disabled but keeps
 *   Insert, and Add Slide adds one slide in one undo step.
 * - The Issues dock, the Presenter window and the Deck Theme dialog, open on a usable deck, close when
 *   Studio switches to the broken deck, and their keys cannot open them there. Back on a usable deck
 *   they stay closed until their keys open them again.
 *
 * Each case runs [NoUsableDeckScenario] in its own JVM. Set `CIACOLA_SPECTRE_CAPTURE_DIR` to keep the
 * Story window screenshots.
 */
class NoUsableDeckSpectreTest {

    @Test
    fun switchingToABrokenOrEmptyDeckKeepsAWayOut(): Unit = runSpectreTest(timeout = 300.seconds) {
        runScenario("switch", startDeck = "foundation")
    }

    @Test
    fun startingOnABrokenDeckKeepsTheAppBar(): Unit = runSpectreTest(timeout = 300.seconds) {
        runScenario("launch-broken", startDeck = NoUsableDeckScenario.BROKEN_ID)
    }

    private fun runScenario(mode: String, startDeck: String) {
        val root = Files.createTempDirectory("no-usable-deck").toFile()
        val decks = prepareWorkspace(root)
        val shots = defaultSpectreCaptureDir() ?: File(root, "shots")
        val output = File(root, "scenario-output.txt")
        val process = ProcessBuilder(command(mode, startDeck, root, decks, shots))
            .directory(root)
            .redirectErrorStream(true)
            .redirectOutput(output)
            .start()
        try {
            val finished = process.waitFor(SCENARIO_WAIT_SECONDS, TimeUnit.SECONDS)
            val log = output.readText()
            log.lineSequence().filter { it.startsWith("NO-DECK ") }.forEach(::println)
            if (!finished) fail("The scenario did not finish in $SCENARIO_WAIT_SECONDS s.\n${log.takeLast(LOG_TAIL)}")
            if (process.exitValue() != 0 || NoUsableDeckScenario.PASSED !in log) {
                fail("The scenario failed (exit ${process.exitValue()}).\n${log.takeLast(LOG_TAIL)}")
            }
            val exceptions = log.lines().filter { EXCEPTION.containsMatchIn(it) }
            if (exceptions.isNotEmpty()) fail("The app log shows exceptions:\n${exceptions.joinToString("\n")}")
            val leaks = log.lines().filter { SECRET in it }
            if (leaks.isNotEmpty()) fail("The app log quotes the broken file:\n${leaks.joinToString("\n")}")
        } finally {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
            process.waitFor(10, TimeUnit.SECONDS)
            root.deleteRecursively()
        }
    }

    /** A workspace with a copy of the foundation deck, a broken deck and an empty deck. */
    private fun prepareWorkspace(root: File): File {
        File(root, "settings.gradle.kts").writeText("// Marks the workspace root.\n")
        val decks = File(root, "decks").apply { mkdirs() }
        val source = File("src/desktopMain/resources/decks").absoluteFile
        val foundation = File(source, "foundation.deck.json")
        foundation.copyTo(File(decks, "foundation.deck.json"))
        File(source, "foundation.assets").takeIf { it.isDirectory }?.copyRecursively(File(decks, "foundation.assets"))

        val empty = Json.parseToJsonElement(foundation.readText()).jsonObject.toMutableMap().apply {
            put("id", JsonPrimitive(NoUsableDeckScenario.EMPTY_ID))
            put("title", JsonPrimitive("Audit Empty"))
            put("slides", JsonArray(emptyList()))
            remove("transitions")
        }
        File(decks, "${NoUsableDeckScenario.EMPTY_ID}.deck.json").writeText(Json.encodeToString(JsonObject.serializer(), JsonObject(empty)))

        File(decks, "${NoUsableDeckScenario.BROKEN_ID}.deck.json").writeText(
            """
            {
              "format": 1,
              "id": "${NoUsableDeckScenario.BROKEN_ID}",
              "title": "Audit Broken",
              "slides": [
                { "id": "a", "title": "$SECRET", "nodes": [
            """.trimIndent(),
        )
        return decks
    }

    private fun command(mode: String, startDeck: String, root: File, decks: File, shots: File): List<String> {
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
            "-Dciacola.deck=$startDeck",
            "-cp",
            classpath,
            NoUsableDeckScenario::class.java.name,
            mode,
            decks.path,
            root.path,
            shots.path,
        )
    }

    private companion object {
        const val SECRET = "secret-slide-text"
        val EXCEPTION = Regex("""\b\w+(Exception|Error)\b(:|\s+at\b|$)""")
        const val SCENARIO_WAIT_SECONDS = 240L
        const val LOG_TAIL = 8_000
        const val CHILD_CLASSPATH_PROPERTY = "ciacola.spectre.childClasspath"
    }
}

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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Real-window checks of four Studio details (see [StudioPolishScenario]): the missing-image
 * placeholder, Insert ▸ Text, and the placement and keyboard use of the Keyboard Shortcuts dialog.
 *
 * The scenario runs in a separate JVM on a throwaway deck made from a copy of the bundled
 * `foundation` deck: its first slide gets an image whose file does not exist and a text in a theme
 * role whose font the deck does not declare. Set `CIACOLA_SPECTRE_CAPTURE_DIR` to keep the crops.
 */
class StudioPolishSpectreTest {

    @Test
    fun placeholderInsertTextAndShortcutsDialogBehaveInARealWindow(): Unit = runSpectreTest(timeout = 300.seconds) {
        val root = Files.createTempDirectory("studio-polish").toFile()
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
            log.lineSequence().filter { it.startsWith("POLISH ") }.forEach(::println)
            if (!finished) fail("The scenario did not finish in $SCENARIO_WAIT_SECONDS s.\n${log.takeLast(LOG_TAIL)}")
            if (process.exitValue() != 0 || StudioPolishScenario.PASSED !in log) {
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

    private fun prepareWorkspace(root: File): File {
        File(root, "settings.gradle.kts").writeText("// Marks the workspace root.\n")
        val decks = File(root, "decks").apply { mkdirs() }
        val source = File("src/desktopMain/resources/decks/foundation.deck.json").absoluteFile
        source.copyTo(File(decks, "foundation.deck.json"))
        File(decks, "${StudioPolishScenario.DECK_ID}.deck.json").writeText(throwawayDeck(source.readText()))
        return decks
    }

    /** `foundation` with a first slide that holds a missing image and a text in an undeclared font. */
    private fun throwawayDeck(foundation: String): String {
        val json = Json { prettyPrint = true }
        val deck = json.parseToJsonElement(foundation).jsonObject
        val themes = JsonObject(
            deck.getValue("themes").jsonObject.mapValues { (_, theme) ->
                val typography = theme.jsonObject.getValue("typography").jsonObject
                val caption = JsonObject(typography.getValue("caption").jsonObject + ("font" to JsonPrimitive("Missing Theme Font")))
                JsonObject(theme.jsonObject + ("typography" to JsonObject(typography + ("caption" to caption))))
            },
        )
        val slide = buildJsonObject {
            put("id", "polish-slide")
            put("title", "Missing assets")
            put(
                "nodes",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", StudioPolishScenario.IMAGE_NODE)
                            putJsonObject("frame") { put("x", 128); put("y", 600); put("w", 440); put("h", 330) }
                            putJsonObject("image") { put("src", StudioPolishScenario.MISSING_IMAGE) }
                        },
                        buildJsonObject {
                            put("id", "polish-missing-font")
                            putJsonObject("frame") { put("x", 760); put("y", 600); put("w", 1000) }
                            putJsonObject("text") { put("value", "Missing font text"); put("style", "caption") }
                        },
                    ),
                ),
            )
        }
        val slides = JsonArray(listOf(slide) + deck.getValue("slides").jsonArray)
        val patched = JsonObject(
            deck + mapOf(
                "id" to JsonPrimitive(StudioPolishScenario.DECK_ID),
                "title" to JsonPrimitive("Polish Missing"),
                "themes" to themes,
                "slides" to slides,
            ),
        )
        return json.encodeToString(JsonObject.serializer(), patched)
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
            "-Dapple.awt.UIElement=true",
            "-Dciacola.cli.server=false",
            "-Duser.dir=${root.path}",
            "-Dciacola.home.dir=${File(root, "home").path}",
            "-Dciacola.decks.dir=${decks.path}",
            "-Dciacola.deck=${StudioPolishScenario.DECK_ID}",
            "-cp",
            classpath,
            StudioPolishScenario::class.java.name,
            shots.path,
        )
    }

    private companion object {
        val EXCEPTION = Regex("""\b\w+(Exception|Error)\b(:|\s+at\b|$)""")
        const val SCENARIO_WAIT_SECONDS = 240L
        const val LOG_TAIL = 8_000
        const val CHILD_CLASSPATH_PROPERTY = "ciacola.spectre.childClasspath"
    }
}

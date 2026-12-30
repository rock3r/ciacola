package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** On the command line too, a finding that the author hides is not resolved. */
@OptIn(ExperimentalPathApi::class)
class DeckHiddenFindingTrendCliTest {

    private fun deckJson(first: String, second: String) = """
        {
          "format": 1,
          "id": "hidden-trend",
          "title": "Hidden Trend",
          "defaultTheme": "dark",
          "themes": { "dark": { "preset": "stageDark" } },
          "slides": [
            { "id": "s1", "title": "One", "nodes": [ ${heading(first)} ] },
            { "id": "s2", "title": "Two", "nodes": [ ${heading(second)} ] }
          ]
        }
    """.trimIndent()

    private fun heading(words: String) =
        """{ "id": "h1", "frame": { "x": 120, "y": 120, "w": 900, "h": 110 }, "text": { "value": "$words", "color": "foreground", "size": 64 } }"""

    private fun cli(vararg args: String): JsonObject {
        val original = System.out
        val out = ByteArrayOutputStream()
        System.setOut(PrintStream(out, true, StandardCharsets.UTF_8))
        val exit = try {
            DeckAgentCli.runCli(arrayOf(*args))
        } finally {
            System.setOut(original)
        }
        val text = out.toString(StandardCharsets.UTF_8)
        assertEquals(0, exit, text)
        return Json.parseToJsonElement(text).jsonObject
    }

    @Test
    fun `hiding a finding does not resolve it, and removing one does`() {
        val root = Files.createTempDirectory("ciacola-cli-hidden-trend-")
        val previousHome = System.getProperty(CiacolaAppPaths.HOME_DIR_PROPERTY)
        System.setProperty(CiacolaAppPaths.HOME_DIR_PROPERTY, root.resolve("home").toAbsolutePath().toString())
        try {
            val deckFile = root.resolve("hidden-trend.deck.json")
            val deckArg = "--deck=${deckFile.toAbsolutePath()}"
            fun check() = cli("--lint", deckArg, "--insights=structure", "--json")
            fun JsonObject.trendCount(name: String) = getValue("trend").jsonObject.getValue(name).jsonPrimitive.int

            Files.writeString(deckFile, deckJson("🚀 Ship cleanly", "🚀 Ship again"))
            val findings = check().getValue("insightCount").jsonPrimitive.int

            cli("--insights-ignore-add", deckArg, "--rule=EMOJI_AS_ICON", "--scope=element", "--slide=s1", "--node=h1", "--json")
            val afterHide = check()
            assertEquals(findings - 1, afterHide.getValue("insightCount").jsonPrimitive.int)
            assertEquals(0, afterHide.trendCount("resolvedCount"))
            assertEquals(0, afterHide.trendCount("newCount"))

            Files.writeString(deckFile, deckJson("🚀 Ship cleanly", "Ship again"))
            assertEquals(1, check().trendCount("resolvedCount"))
        } finally {
            if (previousHome == null) {
                System.clearProperty(CiacolaAppPaths.HOME_DIR_PROPERTY)
            } else {
                System.setProperty(CiacolaAppPaths.HOME_DIR_PROPERTY, previousHome)
            }
            root.deleteRecursively()
        }
    }
}

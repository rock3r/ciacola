package dev.sebastiano.ciacola.decks

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** `insights-ignore-add` saves only an ignore that can hide something in the deck. */
@OptIn(ExperimentalPathApi::class)
class InsightsIgnoreAddChecksTest {
    private lateinit var root: Path
    private lateinit var deckFile: Path
    private lateinit var sidecar: Path

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("insights-ignore-add")
        deckFile = root.resolve("talk.deck.json")
        sidecar = root.resolve("talk.insights-ignores.json")
        Files.writeString(
            deckFile,
            """
            {
              "format": 1,
              "id": "talk",
              "title": "Talk",
              "defaultTheme": "dark",
              "themes": { "dark": { "preset": "stageDark" } },
              "slides": [
                { "id": "intro", "nodes": [
                  { "id": "card", "frame": { "x": 0, "y": 0, "w": 400, "h": 200 }, "stack": { "children": [
                    { "id": "label", "text": { "value": "Hello" } }
                  ] } }
                ] },
                { "id": "backup", "skipped": true, "nodes": [] },
                { "id": "outro", "nodes": [
                  { "id": "thanks", "frame": { "x": 0, "y": 0, "w": 400, "h": 200 }, "text": { "value": "Thanks" } }
                ] },
                { "id": "back", "reprise": "intro", "nodes": [] }
              ]
            }
            """.trimIndent(),
        )
    }

    @AfterTest
    fun tearDown() = root.deleteRecursively()

    private class Result(val code: Int, val out: String, val err: String)

    private fun add(vararg args: String): Result = run("insights-ignore-add", *args)

    private fun run(command: String, vararg args: String): Result {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val originalOut = System.out
        val originalErr = System.err
        System.setOut(PrintStream(out, true, StandardCharsets.UTF_8))
        System.setErr(PrintStream(err, true, StandardCharsets.UTF_8))
        val code = try {
            DeckCli.run(arrayOf(command, "--deck=$deckFile", "--rule=EMOJI_AS_ICON", *args))
        } finally {
            System.setOut(originalOut)
            System.setErr(originalErr)
        }
        return Result(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8))
    }

    private fun assertRefused(result: Result, vararg parts: String) {
        assertEquals(1, result.code, result.out)
        for (part in parts) assertTrue(part in result.err, "\"$part\" is not in: ${result.err}")
        assertFalse(Files.exists(sidecar), "a refused ignore writes nothing")
    }

    @Test
    fun `an unknown slide id is refused with the ids of the deck`() {
        assertRefused(add("--slide=s99"), "Unknown slide 's99'", "intro, backup, outro, back")
    }

    @Test
    fun `a ciacola document is refused, because Studio reads no ignores beside it`() {
        val document = root.resolve("talk.ciacola")
        assertEquals(0, DeckDocumentFileCli.run(arrayOf("--pack", "--deck=$deckFile", "--out=$document")))
        deckFile = document

        assertRefused(add("--scope=deck"), "talk.ciacola is a .ciacola document", "Unpack it first")
        assertRefused(run("insights-ignore-restore", "--scope=deck"), "Unpack it first")
    }

    @Test
    fun `a slide number is refused with the id of that slide`() {
        // Studio does not count the skipped slide, so slide 2 is the outro.
        assertRefused(add("--slide=2"), "Unknown slide '2'", "needs the slide id, not its number", "slide 2 is 'outro'")
        assertRefused(add("--slide=40"), "Unknown slide '40'", "needs the slide id, not its number", "intro, backup, outro, back")
    }

    @Test
    fun `an unknown element id is refused with the ids of the slide`() {
        assertRefused(add("--slide=intro", "--node=thanks"), "Unknown element 'thanks' on slide 'intro'", "card, label")
        assertRefused(add("--slide=backup", "--node=1"), "Unknown element '1'", "slide 'backup' has no elements")
    }

    @Test
    fun `an id that the scope would drop is refused with the scope that uses it`() {
        assertRefused(add("--scope=deck", "--slide=intro"), "--scope=slide")
        assertRefused(add("--scope=deck", "--slide=intro", "--node=card"), "--scope=element")
        assertRefused(add("--scope=slide", "--slide=intro", "--node=card"), "--scope=element")
    }

    @Test
    fun `restore refuses an id that the scope would drop and keeps the ignore`() {
        assertEquals(0, add("--scope=deck").code)
        assertEquals(0, add("--scope=slide", "--slide=intro").code)
        val saved = Files.readAllBytes(sidecar)
        val mistakes = mapOf(
            listOf("--scope=deck", "--slide=intro") to "--scope=slide",
            listOf("--scope=slide", "--slide=intro", "--node=card") to "--scope=element",
        )
        for ((args, scope) in mistakes) {
            val result = run("insights-ignore-restore", *args.toTypedArray())
            assertEquals(1, result.code, "$args: ${result.out}")
            assertTrue(scope in result.err, result.err)
            assertContentEquals(saved, Files.readAllBytes(sidecar), "$args")
        }
    }

    @Test
    fun `with json the refusal is a json error`() {
        val result = add("--slide=2", "--json")
        assertEquals(1, result.code, result.out)
        val report = Json.parseToJsonElement(result.out).jsonObject
        assertEquals(false, report["ok"]?.jsonPrimitive?.boolean)
        assertTrue("slide 2 is 'outro'" in report["error"]!!.jsonPrimitive.content, result.out)
        assertFalse(Files.exists(sidecar))
    }

    @Test
    fun `slides and elements of the deck are accepted, also nested, skipped and returned to ones`() {
        val targets = listOf(
            listOf("--slide=intro"),
            listOf("--slide=backup"),
            listOf("--slide=intro", "--node=card"),
            listOf("--slide=intro", "--node=label"),
            listOf("--slide=back", "--node=label"),
            emptyList<String>(),
        )
        for (target in targets) {
            val result = add(*target.toTypedArray())
            assertEquals(0, result.code, "$target: ${result.err}")
            assertTrue(result.out.startsWith("Added ignore"), result.out)
            assertFalse("not checked" in result.out, result.out)
        }
    }

    @Test
    fun `an ignore that exists says so and changes nothing`() {
        assertEquals(0, add("--slide=intro", "--note=On purpose").code)
        val saved = Files.readAllBytes(sidecar)
        for (note in listOf(emptyList<String>(), listOf("--note=On purpose"))) {
            val again = add("--slide=intro", *note.toTypedArray())
            assertEquals(0, again.code, again.err)
            assertTrue("Already ignored" in again.out, again.out)
            assertContentEquals(saved, Files.readAllBytes(sidecar), "with $note")
        }
        val json = Json.parseToJsonElement(add("--slide=intro", "--json").out).jsonObject
        assertEquals(false, json["changed"]?.jsonPrimitive?.boolean)
        assertEquals("On purpose", json["ignores"]!!.jsonArray.single().jsonObject["note"]?.jsonPrimitive?.content)
    }

    @Test
    fun `another note replaces the old one`() {
        add("--slide=intro", "--note=Old")
        val result = add("--slide=intro", "--note=New")
        assertEquals(0, result.code, result.err)
        assertTrue("Changed its note" in result.out, result.out)
        val saved = Files.readString(sidecar)
        assertTrue("New" in saved && "Old" !in saved, saved)
    }

    @Test
    fun `a deck that cannot be read keeps the command working and says the ids were not checked`() {
        Files.writeString(deckFile, "{ not a deck")
        val result = add("--slide=s99", "--node=x")
        assertEquals(0, result.code, result.err)
        assertTrue(result.out.startsWith("Added ignore"), result.out)
        assertTrue("ids were not checked" in result.out, result.out)
        assertTrue(Files.exists(sidecar))

        val json = Json.parseToJsonElement(add("--slide=s98", "--json").out).jsonObject
        assertTrue("ids were not checked" in json["warning"]!!.jsonPrimitive.content)
        // An ignore for the whole deck has no ids to check.
        assertFalse("not checked" in add().out)
    }
}

package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.capture.CaptureJson
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.forExternalFile
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What the author reads about a file that is not UTF-8, and about a moment after the end of the deck. */
class CliInputMessagesTest {
    private val folder = Files.createTempDirectory("ciacola-input-messages-")

    @AfterTest
    fun cleanUp() {
        folder.toFile().deleteRecursively()
    }

    @Test
    fun `a text file that is not UTF-8 is named`() {
        val request = latin1("request.json", """{ "deck": "foundation", "theme": "Perché" }""")
        val text = latin1("before.txt", "Perché no")
        for ((file, args) in listOf(
            request to arrayOf("--capture-request=$request"),
            text to arrayOf("--verify-rewrite", "--before=@$text", "--after=Why not"),
        )) {
            val error = run(*args, exitCode = 1).error
            assertTrue("$file is not saved as UTF-8 text" in error, error)
        }
    }

    @Test
    fun `renders, exports and magic move pairs name the deck that does not load`() {
        val deck = latin1("latin.deck.json", deckJson("Perché"))
        for (args in listOf(
            arrayOf("--render-slides", "--deck=$deck", "--out=${folder.resolve("stills")}"),
            arrayOf("--export-video", "--deck=$deck", "--out=${folder.resolve("deck.mp4")}"),
            arrayOf("--magic-move-pairs", "--deck=$deck"),
        )) {
            val error = run(*args, exitCode = 1).error
            assertTrue("$deck" in error && "UTF-8" in error, error)
        }
    }

    @Test
    fun `a ciacola document given to a command that needs a deck file says to unpack it`() {
        val deck = Files.writeString(folder.resolve("talk.deck.json"), deckJson("Talk"))
        val document = folder.resolve("talk.ciacola")
        run("--pack", "--deck=$deck", "--out=$document")
        for (args in listOf(
            arrayOf("--render-slides", "--deck=$document", "--out=${folder.resolve("stills")}"),
            arrayOf("--export-video", "--deck=$document", "--out=${folder.resolve("deck.mp4")}"),
            arrayOf("--magic-move-pairs", "--deck=$document"),
        )) {
            val error = run(*args, exitCode = 1).error
            assertTrue("$document" in error && "Unpack the document first" in error, error)
            assertFalse("UTF-8" in error, error)
        }
    }

    @Test
    fun `a write-protected deck that is not UTF-8 says so`() {
        val deck = latin1("latin.deck.json", deckJson("Perché"))
        val load = assertIs<DeckLoadState.Invalid>(openReadOnlyFileDeckStore(DeckEntry.forExternalFile(deck), deck).load)
        assertTrue("UTF-8" in load.errors.single().message, "${load.errors}")
    }

    @Test
    fun `a frame after the end of the deck comes with a warning`() {
        val deck = Files.writeString(folder.resolve("short.deck.json"), deckJson("Short"))
        val printed = run("--capture-frames", "--deck=$deck", "--time-ms=10,99999", "--size=160x90", "--out=${folder.resolve("frames")}")
        val result = CaptureJson.decodeResult(printed.output)
        val end = result.timelineDurationMs
        assertEquals(listOf(10, end), result.files.map { it.start.timeMs })
        assertEquals(
            listOf("Warning: Deck time 99999 ms is past the end of the deck ($end ms). The frame shows the last moment."),
            printed.error.lines().filter { "Warning" in it },
        )
    }

    private fun latin1(name: String, text: String): Path =
        Files.write(folder.resolve(name), text.toByteArray(Charsets.ISO_8859_1))

    private fun deckJson(title: String) = """
        {
          "format": 1,
          "id": "messages",
          "title": "$title",
          "defaultTheme": "dark",
          "themes": { "dark": { "preset": "stageDark" } },
          "slides": [ { "id": "s", "beats": [ {} ] } ]
        }
    """.trimIndent()

    private class Printed(val output: String, val error: String)

    private fun run(vararg args: String, exitCode: Int = 0): Printed {
        val oldOut = System.out
        val oldErr = System.err
        val output = ByteArrayOutputStream()
        val error = ByteArrayOutputStream()
        System.setOut(PrintStream(output, true))
        System.setErr(PrintStream(error, true))
        val code = try {
            DeckAgentCli.runCli(arrayOf(*args))
        } finally {
            System.setOut(oldOut)
            System.setErr(oldErr)
        }
        assertEquals(exitCode, code, "$output$error")
        return Printed(output.toString(), error.toString())
    }
}

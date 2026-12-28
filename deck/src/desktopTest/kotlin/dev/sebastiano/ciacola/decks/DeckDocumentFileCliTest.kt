package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.SlideSpec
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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The `pack` and `unpack` commands. */
@OptIn(ExperimentalPathApi::class)
class DeckDocumentFileCliTest {
    private lateinit var root: Path
    private val deckFile: Path get() = root.resolve("talk.deck.json")
    private val document: Path get() = root.resolve("talk.ciacola")

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("deck-document-cli")
        val deck = DeckDocument(
            id = "talk",
            title = "Talk",
            slides = listOf(
                SlideSpec(id = "s0", title = "One", background = Fill.Image(image = ImageFillSpec("photo.png")), beats = listOf(BeatSpec())),
            ),
        )
        Files.writeString(deckFile, CanonicalJson.print(deck))
        Files.createDirectories(root.resolve("talk.assets"))
        Files.writeString(root.resolve("talk.assets/photo.png"), "picture")
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private class Result(val code: Int, val out: String, val err: String)

    private fun run(vararg args: String): Result {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = DeckDocumentFileCli.run(
            arrayOf(*args),
            PrintStream(out, true, StandardCharsets.UTF_8),
            PrintStream(err, true, StandardCharsets.UTF_8),
        )
        return Result(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8))
    }

    @Test
    fun `pack and unpack use names next to the input`() {
        val packed = run("--pack", "--deck=$deckFile")
        assertEquals(0, packed.code, packed.err)
        assertTrue(document.toString() in packed.out, packed.out)

        val unpacked = run("--unpack", "--deck=$document")
        assertEquals(0, unpacked.code, unpacked.err)
        assertContentEquals(Files.readAllBytes(deckFile), Files.readAllBytes(root.resolve("talk/talk.deck.json")))
        assertEquals("picture", Files.readString(root.resolve("talk/talk.assets/photo.png")))
    }

    @Test
    fun `capital letters in the ending change nothing`() {
        val shouted = root.resolve("Talk.CIACOLA")
        val packed = run("--pack", "--deck=$deckFile", "--out=$shouted")
        assertEquals(0, packed.code, packed.err)
        val unpacked = run("--unpack", "--deck=$shouted")
        assertEquals(0, unpacked.code, unpacked.err)
        assertEquals("picture", Files.readString(root.resolve("Talk/talk.assets/photo.png")))

        val again = run("--pack", "--deck=$shouted")
        assertEquals(1, again.code)
        assertTrue("already" in again.err, again.err)
    }

    @Test
    fun `a deck file with capital letters in its ending is packed under its name`() {
        val shouted = Files.move(deckFile, root.resolve("Keynote.DECK.JSON"))
        val packed = run("--pack", "--deck=$shouted")
        assertEquals(0, packed.code, packed.err)
        assertTrue(Files.isRegularFile(root.resolve("Keynote.ciacola")), packed.out)
    }

    @Test
    fun `existing files need --overwrite`() {
        assertEquals(0, run("--pack", "--deck=$deckFile").code)
        assertEquals(0, run("--unpack", "--deck=$document").code)
        for (command in listOf(arrayOf("--pack", "--deck=$deckFile"), arrayOf("--unpack", "--deck=$document"))) {
            val refused = run(*command)
            assertEquals(1, refused.code)
            assertTrue("--overwrite" in refused.err, refused.err)
            assertEquals(0, run(*command, "--overwrite").code)
        }
    }

    @Test
    fun `a missing image stops the pack`() {
        Files.delete(root.resolve("talk.assets/photo.png"))
        val refused = run("--pack", "--deck=$deckFile")
        assertEquals(1, refused.code)
        assertTrue("photo.png" in refused.err && "--allow-missing" in refused.err, refused.err)
        assertFalse(Files.exists(document))

        val packed = run("--pack", "--deck=$deckFile", "--allow-missing")
        assertEquals(0, packed.code, packed.err)
        assertTrue("Warning: missing image \"photo.png\"" in packed.err, packed.err)
    }

    @Test
    fun `a deck with a newer format is not packed`() {
        Files.writeString(deckFile, "{\"format\":9999,\"id\":\"talk\",\"slides\":[]}")
        val refused = run("--pack", "--deck=$deckFile")
        assertEquals(1, refused.code)
        assertTrue("9999" in refused.err, refused.err)
    }

    @Test
    fun `wrong arguments are explained`() {
        fun problem(vararg args: String) = assertNotNull(DeckDocumentFileCli.argumentError(arrayOf(*args)))
        assertTrue("needs --deck" in problem("--pack"))
        assertTrue("needs --deck" in problem("--unpack"))
        assertTrue("not both" in problem("--pack", "--unpack"))
        assertTrue("--allow-missing" in problem("--unpack", "--deck=a.ciacola", "--allow-missing"))
        assertTrue("already" in problem("--pack", "--deck=a.ciacola"))
        assertTrue(".ciacola" in problem("--pack", "--deck=a", "--out=a.zip"))
        val notADocument = run("--unpack", "--deck=$deckFile")
        assertEquals(1, notADocument.code)
        assertTrue("not a Ciacola document" in notADocument.err, notADocument.err)
        assertEquals(1, run("--unpack", "--deck=${root.resolve("none.ciacola")}").code)
    }

    @Test
    fun `each command prints its help`() {
        for (flag in listOf("--pack", "--unpack")) {
            val help = run(flag, "--help")
            assertEquals(0, help.code)
            assertTrue("Usage: scripts/ciacola-cli ${flag.removePrefix("--")} --deck=" in help.out, help.out)
            assertEquals("", help.err)
        }
    }
}

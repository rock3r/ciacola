package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Options that a deck command once dropped without a word, help that failed, and a folder left behind. */
@OptIn(ExperimentalPathApi::class)
class DeckCliIgnoredOptionsTest {
    private lateinit var root: Path
    private val previousDefault = System.getProperty(DEFAULT_DIR_PROPERTY)

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("deck-cli-ignored")
        val decks = Files.createDirectories(root.resolve("decks"))
        val foundation = checkNotNull(javaClass.classLoader.getResourceAsStream("decks/foundation.deck.json")) {
            "The foundation deck is not on the test classpath"
        }.use { it.readBytes() }
        Files.write(decks.resolve("foundation.deck.json"), foundation)
        System.setProperty(DEFAULT_DIR_PROPERTY, decks.toString())
    }

    @AfterTest
    fun tearDown() {
        if (previousDefault == null) System.clearProperty(DEFAULT_DIR_PROPERTY)
        else System.setProperty(DEFAULT_DIR_PROPERTY, previousDefault)
        root.deleteRecursively()
    }

    private class Result(val code: Int, val out: String, val err: String)

    private fun cli(vararg args: String): Result {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val originalOut = System.out
        val originalErr = System.err
        System.setOut(PrintStream(out, true, StandardCharsets.UTF_8))
        System.setErr(PrintStream(err, true, StandardCharsets.UTF_8))
        val code = try {
            DeckCli.run(arrayOf(*args))
        } finally {
            System.setOut(originalOut)
            System.setErr(originalErr)
        }
        return Result(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8))
    }

    /** A request for one small frame of the first slide of [deck], written to `<root>/out`. */
    private fun requestFile(deck: String, extra: String = ""): Path = Files.writeString(
        root.resolve("request.json"),
        """{ "deck": "$deck", $extra "frames": [ { "timeMs": 0 } ], "width": 160, "height": 90, "outDir": "${root.resolve("out")}" }""",
    )

    @Test
    fun `a request file refuses the options it would ignore`() {
        val request = requestFile("foundation")
        val result = cli("capture-request", "$request", "--out=${root.resolve("other")}")
        assertEquals(1, result.code, result.out)
        assertTrue("--out does not work with a request file" in result.err, result.err)
        assertFalse(Files.exists(root.resolve("out")))

        val two = DeckAgentCliCapture.argumentError(arrayOf("--capture-request=$request", "--deck=other", "--loop-seams"))
        assertTrue("--deck and --loop-seams do not work with a request file" in two.orEmpty(), two)
        // A capture always prints JSON, so this one changes nothing.
        assertNull(DeckAgentCliCapture.argumentError(arrayOf("--capture-request=$request", "--json")))
    }

    @Test
    fun `a request file with other Gradle properties says that it ignores them`() {
        fun warnings(vararg properties: String) =
            DeckCli.resolve(listOf("captureFrames", "-Pciacola.request=req.json", *properties)).warnings

        val given = warnings("-Pciacola.slide=2", "-Pciacola.out=x")
        assertEquals(2, given.size, given.toString())
        assertTrue(given.any { "-Pciacola.slide " in it } && given.any { "-Pciacola.out " in it }, given.toString())
        assertEquals(emptyList(), warnings("-Pciacola.decks.dir=/d"))
    }

    @Test
    fun `a request file finds its deck in the decks folder set for the command`() {
        val other = Files.createDirectories(root.resolve("other"))
        val slide = SlideSpec(
            id = "only",
            title = "Only",
            background = Fill.Solid("#000000"),
            beats = listOf(BeatSpec()),
            nodes = emptyList(),
        )
        val deck = DeckDocument(id = "mine", title = "Mine", slides = listOf(slide))
        Files.writeString(other.resolve("mine.deck.json"), CanonicalJson.print(deck))

        val result = cli("capture-request", "${requestFile("mine")}", "-Dciacola.decks.dir=$other")
        assertEquals(0, result.code, result.err)
        assertTrue(Files.isDirectory(root.resolve("out")))

        // The folder in the file still wins.
        val named = requestFile("mine", extra = """"decksDir": "/named",""")
        val previous = System.getProperty(DECKS_DIR_SYSTEM_PROPERTY)
        System.setProperty(DECKS_DIR_SYSTEM_PROPERTY, other.toString())
        try {
            assertEquals("/named", DeckAgentCliCapture.parseRequest(arrayOf("--capture-request=$named")).decksDir)
        } finally {
            if (previous == null) System.clearProperty(DECKS_DIR_SYSTEM_PROPERTY)
            else System.setProperty(DECKS_DIR_SYSTEM_PROPERTY, previous)
        }
    }

    @Test
    fun `an option with an empty value is an error, not a missing option`() {
        val commands = listOf(
            listOf("style-guides", "--import="),
            listOf("lint", "--deck=foundation", "--slides="),
            listOf("lintDeck", "-Pciacola.deck=foundation", "-Pciacola.theme="),
            listOf("capture-frames", "--deck=foundation", "--time-ms=0", "--slide= "),
            listOf("magic-move-pairs", "--deck=foundation", "--dir="),
        )
        val flags = listOf("--import", "--slides", "--theme", "--slide", "--dir")
        for ((command, flag) in commands.zip(flags)) {
            val result = cli(*command.toTypedArray())
            assertEquals(1, result.code, "$command: ${result.out}")
            assertTrue("$flag needs a value: $flag=<value>" in result.err, "$command: ${result.err}")
        }
    }

    @Test
    fun `the font tools print help`() = assertPrintsHelp("font-search", "font-pair", "font-embed")

    @Test
    fun `magic-move-pairs prints help`() = assertPrintsHelp("magic-move-pairs")

    @Test
    fun `capture-request prints help without a request file`() = assertPrintsHelp("capture-request")

    @Test
    fun `review-resolve prints help and does not take -h for a comment id`() = assertPrintsHelp("review-resolve")

    private fun assertPrintsHelp(vararg commands: String) {
        for (command in commands) for (help in listOf("--help", "-h")) {
            val result = cli(command, help)
            assertEquals(0, result.code, "$command $help: ${result.err}")
            assertTrue("Usage: scripts/ciacola-cli" in result.out && command in result.out, result.out)
            assertEquals("", result.err, "$command $help")
        }
    }

    @Test
    fun `a video export with an unknown theme leaves no new folder`() {
        val out = root.resolve("new/video")
        val result = cli("export-video", "--deck=foundation", "--theme=no-such-theme", "--out=$out")
        assertEquals(1, result.code, result.out)
        assertTrue("Unknown theme 'no-such-theme'" in result.err, result.err)
        assertFalse(Files.exists(root.resolve("new")))
    }

    private companion object {
        const val DEFAULT_DIR_PROPERTY = "ciacola.cli.defaultDecksDir"
    }
}

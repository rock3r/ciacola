package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.studio.persistActiveDeck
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
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** What scripts/ciacola-cli does with a mistyped command: it says so, and touches no deck. */
@OptIn(ExperimentalPathApi::class)
class DeckCliMistakesTest {
    private lateinit var root: Path

    /** Stands in for the repository decks folder, which commands use without `--dir`. */
    private lateinit var defaultDecks: Path
    private lateinit var deckFile: Path
    private lateinit var unformatted: ByteArray
    private val previousDefault = System.getProperty(DEFAULT_DIR_PROPERTY)

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("deck-cli-mistakes")
        defaultDecks = Files.createDirectories(root.resolve("decks"))
        deckFile = defaultDecks.resolve("foundation.deck.json")
        unformatted = checkNotNull(javaClass.classLoader.getResourceAsStream("decks/foundation.deck.json")) {
            "The foundation deck is not on the test classpath"
        }.use { it.readBytes() } + "\n\n".toByteArray()
        Files.write(deckFile, unformatted)
        System.setProperty(DEFAULT_DIR_PROPERTY, defaultDecks.toString())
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

    private fun assertDeckUntouched(label: String) =
        assertContentEquals(unformatted, Files.readAllBytes(deckFile), "$label changed the deck")

    @Test
    fun `format with an argument it does not know formats nothing`() {
        val other = Files.createDirectories(root.resolve("other")).toString()
        for (extra in listOf(listOf("--help"), listOf("--dir", other), listOf(other), listOf("--verfy"))) {
            val result = cli("format", *extra.toTypedArray())
            assertDeckUntouched("format $extra")
            assertEquals(2, result.code, "format $extra")
            assertTrue("Unknown argument: ${extra.first()}" in result.err, result.err)
        }
        // The real option still works.
        assertEquals(0, cli("format", "--dir=$defaultDecks").code)
    }

    @Test
    fun `a mistake in a later capture or magic-move-pairs step stops the chain before format runs`() {
        val laterSteps = listOf(
            listOf("capture-frames", "--deck=foundation", "--slidee=1"),
            listOf("capture-request", root.resolve("missing.json").toString()),
            listOf("magic-move-pairs"),
            listOf("magic-move-pairs", "--deck=foundation", "--slides=1"),
        )
        for (step in laterSteps) {
            val result = cli("format", "--then", *step.toTypedArray())
            assertDeckUntouched("format before $step")
            assertEquals(2, result.code, step.toString())
            assertTrue("step 2 (${step.first()})" in result.err, result.err)
        }
    }

    @Test
    fun `magic-move-pairs refuses a flag it does not know`() {
        val result = cli("magic-move-pairs", "--deck=foundation", "--json")
        assertEquals(1, result.code)
        assertEquals("", result.out)
        assertTrue("Unknown flag: --json" in result.err, result.err)
        assertEquals(0, cli("magic-move-pairs", "--deck=foundation").code)
    }

    @Test
    fun `a decks folder that does not exist is an error, not the repository folder`() {
        val missing = root.resolve("no-such-folder")
        val lint = cli("lint", "--deck=foundation", "--dir=$missing", "--insights=off")
        assertEquals(1, lint.code, lint.out)
        assertTrue("Decks folder not found: $missing" in lint.err, lint.err)

        val ignores = cli("insights-ignore-list", "--deck=foundation", "--dir=$missing")
        assertEquals(1, ignores.code, ignores.out)
        assertTrue("Decks folder not found: $missing" in ignores.err, ignores.err)

        // A deck given as a file does not need the folder.
        assertEquals(0, cli("insights-ignore-list", "--deck=$deckFile", "--dir=$missing").code)
    }

    @Test
    fun `an option of another command is refused instead of ignored`() {
        val cases = mapOf(
            listOf("lint", "--deck=nope", "--out=x") to "--out does not work with lint",
            listOf("render-slides", "--deck=nope", "--fps=30", "--json") to "--fps and --json do not work with render-slides",
            listOf("export-video", "--deck=nope", "--beats=0") to "--beats does not work with export-video",
            listOf("insights-ignore-list", "--deck=nope", "--rule=EMOJI_AS_ICON") to
                "--rule does not work with insights-ignore-list",
            listOf("review-export", "--deck=nope", "--timeout=1m") to "--timeout does not work with review-export",
            listOf("review-resolve", "c1", "--deck=nope", "--note=done") to "--note does not work with review-resolve",
        )
        for ((args, expected) in cases) {
            val result = cli(*args.toTypedArray())
            assertEquals(1, result.code, "$args ${result.out}")
            assertTrue(expected in result.err, "$args: ${result.err}")
        }
    }

    @Test
    fun `options that no Gradle property maps to still work with their command`() {
        for (args in listOf(listOf("render-slides", "--beat=0"), listOf("export-video", "--backward"))) {
            val result = cli(*args.toTypedArray(), "--deck=nope", "--dir=$defaultDecks")
            assertTrue("Unknown deck 'nope'" in result.err, "$args: ${result.err}")
        }
    }

    @Test
    fun `both names of the beats option at once are refused instead of the last one winning`() {
        for (beats in listOf(listOf("--beats=0", "--beat=1"), listOf("--beat=1", "--beats=0"))) {
            val result = cli("render-slides", "--deck=nope", *beats.toTypedArray())
            assertEquals(1, result.code, "$beats ${result.out}")
            assertTrue("--beat and --beats are the same option" in result.err, "$beats: ${result.err}")
        }
    }

    @Test
    fun `a video can be asked for at the top of the disk, which has no file name`() {
        // Only the paths: a run could really write there.
        val top = Path.of("/").toAbsolutePath()
        assertEquals(
            top.resolve("talk.mp4") to top.resolve("talk.spans.tsv"),
            DeckAgentCli.defaultVideoOutPaths("talk", "/"),
        )
    }

    @Test
    fun `a lint option that only works with another one is refused without it`() {
        // Some of these are the default values: what counts is that the option was written.
        val cases = mapOf(
            listOf("--fps=60") to "--fps only works with --playback-check",
            listOf("--size=1280x720", "--visual-critique") to "--size only works with --playback-check",
            listOf("--frame-budget-ms=33.3", "--playback-backend=raster") to
                "--frame-budget-ms and --playback-backend only work with --playback-check",
            listOf("--style-guide=seb", "--playback-check") to "--style-guide only works with --visual-critique",
        )
        for ((options, expected) in cases) {
            val result = cli("lint", "--deck=nope", *options.toTypedArray())
            assertEquals(1, result.code, "$options ${result.out}")
            assertTrue(expected in result.err, "$options: ${result.err}")
        }
    }

    @Test
    fun `a playback check with insights off is refused, because it would not run`() {
        val result = cli("lint", "--deck=foundation", "--playback-check", "--insights=off")
        assertEquals(1, result.code, result.out)
        assertEquals("", result.out)
        assertTrue("--playback-check does not run with --insights=off" in result.err, result.err)
    }

    @Test
    fun `a visual critique without every insight is refused before the deck is opened, linted and played`() {
        val result = cli("lint", "--deck=nope", "--playback-check", "--visual-critique", "--insights=structure", "--json")
        assertEquals(1, result.code, result.out)
        assertTrue("VISUAL_CRITIQUE_REQUIRES_ALL" in result.out, result.out)
    }

    @Test
    fun `usage goes to stderr after an error and to stdout when asked for`() {
        val mistake = cli("lint", "--deck=foundation", "--json", "--no-such-flag")
        assertEquals(1, mistake.code)
        assertEquals("", mistake.out)
        assertTrue("Unknown CLI flag: --no-such-flag" in mistake.err, mistake.err)
        assertTrue("Usage: scripts/ciacola-cli agent" in mistake.err, mistake.err)

        val help = cli("help")
        assertEquals(0, help.code)
        assertTrue("Usage: scripts/ciacola-cli" in help.out, help.out)
        assertEquals("", help.err)
    }

    private fun reviewWait(deck: String): Result =
        cli("review-wait", "--deck=$deck", "--storyboard-dir=${root.resolve("storyboard")}", "--timeout=50ms")

    @Test
    fun `review-wait for a deck that does not exist says so at once and leaves no folder`() {
        val missingFile = root.resolve("nope.deck.json")
        val cases = mapOf("nope" to "Error: Unknown deck 'nope'", "$missingFile" to "Error: Deck file not found: $missingFile")
        for ((deck, expected) in cases) {
            val result = reviewWait(deck)
            assertEquals(1, result.code, "$deck: ${result.err}")
            assertTrue(result.err.startsWith(expected), result.err)
            assertTrue(Files.notExists(root.resolve("storyboard")), "$deck left a folder")
        }
    }

    @Test
    fun `review-wait keeps waiting for a deck that has no comments yet`() {
        val elsewhere = Files.createDirectories(root.resolve("elsewhere"))
        val byPath = Files.writeString(elsewhere.resolve("keynote.deck.json"), """{"format":1,"id":"conf-2026","title":"Keynote"}""")
        // Studio's setup prompt names the open deck by its id, also when its file is not in the decks folder.
        persistActiveDeck(root.resolve("storyboard"), DeckEntry("open-talk", "Talk", externalFilePath = "$elsewhere/talk.deck.json"))
        for (deck in listOf("foundation", "$byPath", "open-talk")) {
            val result = reviewWait(deck)
            assertEquals(DeckReviewCli.EXIT_TIMEOUT, result.code, "$deck: ${result.err}")
        }
    }

    @Test
    fun `review-wait still serves a queue whose deck file is gone`() {
        val queue = Files.createDirectories(root.resolve("storyboard/decks/moved-talk"))
        Files.writeString(queue.resolve(DeckReviewCli.COMMENTS_FILE_NAME), "[]")
        assertEquals(DeckReviewCli.EXIT_TIMEOUT, reviewWait("moved-talk").code)
    }

    @Test
    fun `review-export for a deck that does not exist says so, and an open deck without comments has none`() {
        val missingFile = root.resolve("nope.deck.json")
        val storyboard = root.resolve("storyboard")
        for (deck in listOf("nope", "$missingFile")) {
            val command = arrayOf("review-export", "--deck=$deck", "--storyboard-dir=$storyboard")
            val text = cli(*command)
            assertEquals(1, text.code, "$deck: ${text.out}")
            assertEquals("", text.out)
            assertEquals(reviewWait(deck).err, text.err, "the same error as review-wait")

            val json = cli(*command, "--json")
            assertEquals(1, json.code, "$deck: ${json.out}")
            assertEquals("", json.err)
            val report = Json.parseToJsonElement(json.out).jsonObject
            assertEquals(false, report.getValue("ok").jsonPrimitive.boolean)
            assertTrue(deck in report.getValue("error").jsonPrimitive.content, json.out)
            assertTrue(Files.notExists(storyboard), "$deck left a folder")
        }

        persistActiveDeck(storyboard, DeckEntry("open-talk", "Talk", externalFilePath = "$root/talk.deck.json"))
        for (deck in listOf("foundation", "open-talk")) {
            val result = cli("review-export", "--deck=$deck", "--storyboard-dir=$storyboard", "--json")
            assertEquals(0, result.code, "$deck: ${result.err}")
            assertEquals(0, Json.parseToJsonElement(result.out).jsonArray.size, "$deck: ${result.out}")
        }
    }

    @Test
    fun `review-resolve and review-clear-applied for a deck that does not exist say so and leave no folder`() {
        val storyboard = root.resolve("storyboard")
        val commands = listOf(listOf("review-resolve", "rc-1", "--resolution=done"), listOf("review-clear-applied"))
        for (command in commands) {
            for (deck in listOf("nope", "${root.resolve("nope.deck.json")}")) {
                val result = cli(*command.toTypedArray(), "--deck=$deck", "--storyboard-dir=$storyboard")
                assertTrue(Files.notExists(storyboard), "$command left a folder for $deck")
                assertEquals(1, result.code, "$command for $deck: ${result.out}")
                assertEquals("", result.out)
                assertEquals(reviewWait(deck).err, result.err, "the same error as review-wait")
            }
            val known = cli(*command.toTypedArray(), "--deck=foundation", "--storyboard-dir=$storyboard")
            val expected = if (command.first() == "review-resolve") DeckReviewCli.EXIT_NOT_FOUND else DeckReviewCli.EXIT_OK
            assertEquals(expected, known.code, "$command for a deck without comments: ${known.err}")
            storyboard.deleteRecursively()
        }
    }

    @Test
    fun `review-export with --json reports a damaged queue as JSON`() {
        val storyboard = Files.createDirectories(root.resolve("storyboard"))
        val queue = Files.writeString(storyboard.resolve(DeckReviewCli.COMMENTS_FILE_NAME), "{ not json")
        val command = arrayOf("review-export", "--deck=foundation", "--storyboard-dir=$storyboard")

        val json = cli(*command, "--json")
        assertEquals(DeckReviewCli.EXIT_UNREADABLE, json.code)
        assertEquals("", json.err)
        val report = Json.parseToJsonElement(json.out).jsonObject
        assertEquals(false, report.getValue("ok").jsonPrimitive.boolean)
        assertTrue("$queue" in report.getValue("error").jsonPrimitive.content, json.out)

        val text = cli(*command)
        assertEquals("", text.out)
        assertTrue("$queue" in text.err, text.err)
    }

    private fun renderFirstSlide(out: Path, beats: String, size: String = "320x180"): Result =
        cli("render-slides", "--deck=foundation", "--slides=1", "--beats=$beats", "--size=$size", "--out=$out")

    @Test
    fun `slides that cannot be drawn are one error line and no stack trace`() {
        // No bitmap can be this large, so the scene fails before it draws.
        val result = renderFirstSlide(root.resolve("stills"), beats = "0", size = "2000000000x2000000000")
        assertEquals(1, result.code, result.out)
        val errors = result.err.lines().filter { it.startsWith("Error: ") }
        assertEquals(1, errors.size, result.err)
        assertTrue(errors.single().startsWith("Error: The slides could not be rendered: "), result.err)
        assertTrue("\tat " !in result.err, result.err)
    }

    @Test
    fun `render-slides names the beats that no selected slide has`() {
        val out = root.resolve("stills")
        val result = renderFirstSlide(out, beats = "0,9,7")
        assertEquals(0, result.code, result.err)
        assertTrue("Note: no selected slide has a beat for --beats=7,9." in result.err, result.err)
        assertTrue("Note: " !in renderFirstSlide(out, beats = "0").err)
    }

    @Test
    fun `render-slides says that older pictures are still in the folder and keeps them`() {
        val out = root.resolve("stills")
        assertEquals(0, renderFirstSlide(out, beats = "0,1").code)
        Files.writeString(out.resolve("photo.png"), "not a render")
        val before = Files.list(out).use { it.toList() }.toSet()

        val result = renderFirstSlide(out, beats = "0")
        assertEquals(0, result.code, result.err)
        assertTrue("Note: $out also has 1 older PNG file(s) that are not in manifest.json." in result.err, result.err)
        assertEquals(before, Files.list(out).use { it.toList() }.toSet())
    }

    @Test
    fun `a render that stops halfway leaves no manifest from the render before`() {
        val out = root.resolve("stills")
        fun names() = Files.list(out).use { files -> files.map { it.fileName.toString() }.toList() }.toSet()
        assertEquals(0, renderFirstSlide(out, beats = "0,1").code)
        val before = names()
        // The second picture cannot be written over a folder, so the render stops after the first one.
        val second = out.resolve(before.single { it.endsWith("-b01.png") })
        Files.delete(second)
        Files.createDirectory(second)

        val result = renderFirstSlide(out, beats = "0,1")
        assertEquals(1, result.code, result.out)
        assertEquals(before - "manifest.json", names())
    }

    @Test
    fun `an output folder that cannot be written is one clear message in every command that draws`() {
        val taken = Files.writeString(root.resolve("taken.txt"), "keep")
        val locked = Files.createDirectories(root.resolve("locked"))
        locked.toFile().setWritable(false)
        val commands = listOf(
            listOf("render-slides", "--slides=1", "--beats=0"),
            listOf("capture-frames", "--slide=1", "--time-ms=0"),
            listOf("capture-video", "--from-ms=0", "--to-ms=100"),
        )
        val problems = mutableMapOf(
            taken to "$taken is a file, not a folder.",
            taken.resolve("sub") to "$taken is a file, not a folder.",
        )
        // An administrator can write to a read-only folder too.
        if (!Files.isWritable(locked)) {
            problems[locked] = "$locked is not writable."
            problems[locked.resolve("sub")] = "$locked is not writable."
        }
        try {
            for (command in commands) {
                for ((out, problem) in problems) {
                    val result = cli(*command.toTypedArray(), "--deck=foundation", "--size=320x180", "--out=$out")
                    assertEquals(listOf("Error: Cannot write to the output folder: $problem"), result.err.trim().lines(), "$command $out")
                    assertEquals(1, result.code, "$command $out")
                }
            }
        } finally {
            locked.toFile().setWritable(true)
        }
        assertEquals("keep", Files.readString(taken))
    }

    private companion object {
        const val DEFAULT_DIR_PROPERTY = "ciacola.cli.defaultDecksDir"
    }
}

package dev.sebastiano.ciacola.cli

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppCommandServerTest {

    private lateinit var root: Path
    private lateinit var registry: Path
    private lateinit var decksDir: File
    private lateinit var deckFile: File
    private val servers = mutableListOf<AppCommandServer>()
    private val previousDefault = System.getProperty("ciacola.cli.defaultDecksDir")

    @BeforeTest
    fun setUp() {
        // A short path: macOS limits Unix socket paths to 104 bytes.
        root = Files.createTempDirectory(Path.of("/tmp"), "cc")
        registry = root.resolve("r")
        decksDir = root.resolve("decks").toFile().apply { mkdirs() }
        deckFile = File(decksDir, "talk.deck.json").apply { writeText("{}") }
        File(decksDir, "other.deck.json").writeText("{}")
        System.setProperty("ciacola.cli.defaultDecksDir", decksDir.path)
    }

    @AfterTest
    fun tearDown() {
        servers.forEach { it.close() }
        if (previousDefault == null) System.clearProperty("ciacola.cli.defaultDecksDir")
        else System.setProperty("ciacola.cli.defaultDecksDir", previousDefault)
        root.toFile().deleteRecursively()
    }

    private fun server(
        stamp: String = "stamp-1",
        pid: Long = ProcessHandle.current().pid(),
        state: AppCommandAppState = AppCommandAppState(deckPath = canonicalDeckPath(deckFile.path)),
        runStep: (AppCommandStep) -> Int = { step ->
            println("ran ${step.args.first()}")
            System.err.println("a warning")
            print("no newline")
            0
        },
        environment: String = "env-1",
    ): AppCommandServer = AppCommandServer(registry, pid, stamp, runStep, environment).start().also {
        it.state = state
        servers += it
    }

    private class Result(val code: Int, val out: String, val err: String)

    private fun client(
        vararg args: String,
        stamp: String = "stamp-1",
        environment: String = "env-1",
        isAlive: (Long) -> Boolean = { true },
        out: ByteArrayOutputStream = ByteArrayOutputStream(),
    ): Result {
        val err = ByteArrayOutputStream()
        val code = AppCommandClient.run(
            args = args.toList(),
            cwd = root.toFile(),
            out = PrintStream(out, true, StandardCharsets.UTF_8),
            err = PrintStream(err, true, StandardCharsets.UTF_8),
            directory = registry,
            stamp = stamp,
            environment = environment,
            isAlive = isAlive,
        )
        return Result(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8))
    }

    @Test
    fun `protocol round trip streams output and the exit code`() {
        server(runStep = { step ->
            println("ran ${step.args.first()}")
            System.err.println("a warning")
            print("no newline")
            3
        })
        val result = client("lint", "--deck=talk")
        assertEquals(3, result.code)
        assertEquals("ran --lint\nno newline", result.out)
        assertTrue(result.err.startsWith("a warning\n"), result.err)
        assertTrue("from the deck file on disk" in result.err)
    }

    @Test
    fun `a reader that takes nothing until the command ends still gets the whole output`() {
        // Several megabytes, so the socket cannot hold it all.
        val lines = List(20_000) { "$it ${"x".repeat(200)}" }
        val stepDone = CountDownLatch(1)
        server(runStep = {
            lines.forEach(::println)
            stepDone.countDown()
            0
        })
        // As a full pipe does: the first write waits, here until the app has sent everything.
        val out = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                stepDone.await(60, TimeUnit.SECONDS)
                super.write(b, off, len)
            }
        }

        val result = client("lint", "--deck=talk", out = out)

        assertEquals(0, result.code, result.err)
        assertTrue(result.out.lines().dropLast(1) == lines, "Got ${result.out.lines().size - 1} of ${lines.size} lines")
    }

    @Test
    fun `requests and events survive encoding`() {
        val request = AppCommandRequest(
            stamp = "s",
            deckPath = "/d/talk.deck.json",
            steps = listOf(AppCommandStep("agent", listOf("--lint", "--deck=talk"))),
        )
        assertEquals(request, AppCommandProtocol.decodeRequest(AppCommandProtocol.encodeRequest(request)))
        val event = AppCommandEvent(out = "line \"quoted\" ✓", newline = false)
        assertEquals(event, AppCommandProtocol.decodeEvent(AppCommandProtocol.encodeEvent(event)))
    }

    @Test
    fun `stale registry entries are removed and the command falls back`() {
        AppCommandRegistry.write(registry, AppCommandRegistryEntry(pid = 999_999_999L, socket = "/nowhere.sock", stamp = "stamp-1"))
        val result = client("lint", "--deck=talk", isAlive = { false })
        assertEquals(AppCommandClient.FALLBACK, result.code)
        assertTrue(AppCommandRegistry.readAll(registry).isEmpty())
    }

    @Test
    fun `a command for another deck falls back without a message`() {
        server()
        val result = client("lint", "--deck=other")
        assertEquals(AppCommandClient.FALLBACK, result.code)
        assertEquals("", result.err)
    }

    @Test
    fun `a property the command does not read is reported when the app runs the command`() {
        val warning = "lintDeck does not read -Pciacola.typo; ignoring it."
        val server = server()
        val ran = client("lintDeck", "-Pciacola.deck=talk", "-Pciacola.typo=1")
        assertEquals(0, ran.code, ran.err)
        assertTrue(warning in ran.err, ran.err)

        // The direct runner prints it when the command falls back, so the client must not.
        server.state = AppCommandAppState(deckPath = canonicalDeckPath(deckFile.path), presenting = true)
        val fallback = client("lintDeck", "-Pciacola.deck=talk", "-Pciacola.typo=1")
        assertEquals(AppCommandClient.FALLBACK, fallback.code)
        assertFalse(warning in fallback.err, fallback.err)
    }

    @Test
    fun `a different build stamp falls back`() {
        server(stamp = "stamp-2")
        val result = client("lint", "--deck=talk")
        assertEquals(AppCommandClient.FALLBACK, result.code)
        assertTrue("different code" in result.err)
    }

    @Test
    fun `the app refuses every command while it presents`() {
        server(state = AppCommandAppState(deckPath = canonicalDeckPath(deckFile.path), presenting = true))
        val result = client("lint", "--deck=talk")
        assertEquals(AppCommandClient.FALLBACK, result.code)
        assertTrue("presenting" in result.err)
    }

    @Test
    fun `write commands never go to the app`() {
        var ran = false
        server(runStep = { ran = true; 0 })
        assertEquals(AppCommandClient.FALLBACK, client("insights-ignore-add", "--deck=talk", "--rule=X").code)
        assertEquals(AppCommandClient.FALLBACK, client("review-resolve", "c1", "--deck=talk").code)
        assertFalse(ran)
    }

    @Test
    fun `the server checks a request itself`() {
        val server = server()
        val deck = canonicalDeckPath(deckFile.path)
        val state = AppCommandAppState(deckPath = deck)
        fun request(vararg args: String) = AppCommandRequest(
            stamp = "stamp-1",
            deckPath = deck,
            steps = listOf(AppCommandStep("agent", args.toList())),
            environment = "env-1",
        )
        assertNull(server.refusalFor(request("--lint", "--dir=${decksDir.path}", "--deck=talk"), state))
        assertEquals(
            "it only runs read-only deck commands",
            server.refusalFor(request("--insights-ignore-add", "--dir=${decksDir.path}", "--deck=talk"), state),
        )
        assertEquals(
            "it has another deck open",
            server.refusalFor(request("--lint", "--dir=${decksDir.path}", "--deck=other"), state),
        )
        assertEquals(
            "it only runs read-only deck commands",
            server.refusalFor(request("--render-slides", "--dir=${decksDir.path}", "--deck=talk"), state),
        )
    }

    @Test
    fun `commands that render on the event thread or read the environment never go to the app`() {
        var ran = false
        server(runStep = { ran = true; 0 })
        val ownJvm = listOf(
            listOf("render-slides", "--deck=talk"),
            listOf("export-video", "--deck=talk"),
            listOf("capture-frames", "--deck=talk", "--slide=1"),
            listOf("capture-video", "--deck=talk", "--slide=1"),
            listOf("capture-request", "req.json"),
            listOf("lint", "--deck=talk", "--playback-check"),
            listOf("lint", "--deck=talk", "--insights=all", "--visual-critique"),
            listOf("lint", "--deck=talk", "--insights=all"),
            listOf("lint", "--deck=talk", "--insights=off", "--insights=ALL"),
            listOf("lint", "--deck=talk", "--then", "render-slides", "--deck=talk"),
        )
        for (args in ownJvm) {
            assertEquals(AppCommandClient.FALLBACK, client(*args.toTypedArray()).code, args.toString())
        }
        assertFalse(ran)
        assertEquals(0, client("lint", "--deck=talk", "--insights=structure").code)
        assertTrue(ran)
    }

    @Test
    fun `an app started with other environment variables does not run the command`() {
        var ran = false
        server(runStep = { ran = true; 0 }, environment = "env-app")
        val result = client("lint", "--deck=talk", environment = "env-shell")
        assertEquals(AppCommandClient.FALLBACK, result.code)
        assertTrue("other settings" in result.err, result.err)
        assertFalse(ran)
    }

    @Test
    fun `the fingerprint covers the environment, ciacola properties and the resolved app folders`() {
        val env = mapOf("CIACOLA_INSIGHTS_MODEL" to "a", "PATH" to "/bin")
        val props = mapOf("user.home" to "/home/a", "os.name" to "Linux", "java.version" to "25")
        fun print(e: Map<String, String> = env, p: Map<String, String> = props) = AppEnvironment.fingerprint(e, p)
        val base = print()
        // Variables and properties the tools do not read, and launch-only ones, do not count.
        assertEquals(base, print(e = env + ("PATH" to "/usr/bin")))
        assertEquals(base, print(e = env + ("CIACOLA_CLI_AOT" to "0")))
        assertEquals(base, print(p = props + ("java.version" to "26")))
        assertEquals(base, print(p = props + ("ciacola.cli.stage" to "1") + ("ciacola.cli.defaultDecksDir" to "/d")))
        assertEquals(base, print(p = props + ("ciacola.deck" to "talk")))
        // Everything that changes what a command reads or writes does.
        assertNotEquals(base, print(e = env + ("CIACOLA_INSIGHTS_MODEL" to "b")))
        assertNotEquals(base, print(e = env + ("XDG_DATA_HOME" to "/x")))
        assertNotEquals(base, print(p = props + ("ciacola.data.dir" to "/elsewhere")))
        // The renderer reads ciacola.decks.dir for fonts and assets, so it counts too.
        assertNotEquals(base, print(p = props + ("ciacola.decks.dir" to "/d")))
        assertNotEquals(base, print(p = props + ("ciacola.home.dir" to "/elsewhere")))
        assertNotEquals(base, print(p = props + ("ciacola.log.level" to "debug")))
        assertNotEquals(base, print(p = props + ("user.home" to "/home/b")))
        assertNotEquals(
            AppEnvironment.fingerprint(env, props, locales = listOf(java.util.Locale.US)),
            AppEnvironment.fingerprint(env, props, locales = listOf(java.util.Locale.GERMANY)),
        )
    }

    @Test
    fun `an app with only another decks folder property does not run the command`() {
        var ran = false
        val props = mapOf("user.home" to "/home/a", "os.name" to "Mac OS X", "ciacola.decks.dir" to decksDir.path)
        server(
            runStep = { ran = true; 0 },
            environment = AppEnvironment.fingerprint(emptyMap(), props + ("ciacola.decks.dir" to "/studio-decks")),
        )
        val result = client("lint", "--deck=talk", environment = AppEnvironment.fingerprint(emptyMap(), props))
        assertEquals(AppCommandClient.FALLBACK, result.code)
        assertTrue("other settings" in result.err, result.err)
        assertFalse(ran)
        // A step that sets the property itself runs on its own, without asking the app.
        assertEquals(
            AppCommandClient.FALLBACK,
            client("lint", "--deck=talk", "-Dciacola.decks.dir=/studio-decks").code,
        )
        assertFalse(ran)
    }

    @Test
    fun `an app with only another data folder property does not run the command`() {
        var ran = false
        val props = mapOf("user.home" to "/home/a", "os.name" to "Mac OS X")
        server(
            runStep = { ran = true; 0 },
            environment = AppEnvironment.fingerprint(emptyMap(), props + ("ciacola.data.dir" to "/studio-data")),
        )
        val result = client("lint", "--deck=talk", environment = AppEnvironment.fingerprint(emptyMap(), props))
        assertEquals(AppCommandClient.FALLBACK, result.code)
        assertTrue("other settings" in result.err, result.err)
        assertFalse(ran)
    }

    @Test
    fun `format is refused while the app has unsaved changes and runs here otherwise`() {
        val server = server(state = AppCommandAppState(deckPath = canonicalDeckPath(deckFile.path), unsavedChanges = true))
        val refused = client("format")
        assertEquals(1, refused.code)
        assertTrue("unsaved changes" in refused.err)
        server.state = AppCommandAppState(deckPath = canonicalDeckPath(deckFile.path))
        assertEquals(AppCommandClient.FALLBACK, client("format").code)
    }

    @Test
    fun `format with its own decks folder is checked against that folder, as the canonicalizer formats it`() {
        val other = root.resolve("other").toFile().apply { mkdirs() }
        File(other, "x.deck.json").writeText("{}")
        // The app has unsaved changes in the default decks folder.
        server(state = AppCommandAppState(deckPath = canonicalDeckPath(deckFile.path), unsavedChanges = true))
        for (name in listOf("formatDecks", "format", ":deck:formatDecks")) {
            val args = listOf(name, "--dir=${other.path}")
            val invocation = dev.sebastiano.ciacola.decks.DeckCli.resolve(args)
            assertEquals(
                canonicalDeckPath(other.path),
                canonicalDeckPath(dev.sebastiano.ciacola.decks.DeckCanonicalizerCli.decksDir(invocation.args).path),
                name,
            )
            // Another folder: no unsaved changes there, so format runs on its own.
            assertEquals(AppCommandClient.FALLBACK, client(*args.toTypedArray()).code, name)
        }
        // The default folder has the unsaved deck: refused.
        assertEquals(1, client("formatDecks").code)
        assertEquals(1, client("formatDecks", "--dir=${decksDir.path}").code)
        // A repeated --dir is never guessed at: the command line refuses it before anything runs.
        val repeated = client("format", "--dir=${other.path}", "--dir=${decksDir.path}")
        assertEquals(AppCommandClient.INVALID, repeated.code)
        assertEquals(
            2,
            dev.sebastiano.ciacola.decks.DeckCli.run(arrayOf("format", "--dir=${other.path}", "--dir=${decksDir.path}")),
        )
    }

    @Test
    fun `a flag given twice never goes to the app`() {
        var ran = false
        server(runStep = { ran = true; 0 })
        assertEquals(AppCommandClient.FALLBACK, client("lint", "--deck=talk", "--deck=other").code)
        assertEquals(AppCommandClient.FALLBACK, client("lint", "--deck=talk", "--insights=off", "--insights=all").code)
        assertFalse(ran)
        assertFalse(AppCommandRouting.isReadOnly(listOf("--lint", "--deck=talk", "--dir=${decksDir.path}", "--dir=/x")))
        assertTrue(AppCommandRouting.isReadOnly(listOf("--lint", "--deck=talk", "--dir=${decksDir.path}")))
        // Without an explicit --deck and --dir the app's own defaults could fill them in.
        assertFalse(AppCommandRouting.isReadOnly(listOf("--lint", "--deck=talk")))
    }

    @Test
    fun `a format step anywhere in a chain is checked before anything runs`() {
        var ran = false
        server(
            state = AppCommandAppState(deckPath = canonicalDeckPath(deckFile.path), unsavedChanges = true),
            runStep = { ran = true; 0 },
        )
        val chains = listOf(
            listOf("lint", "--deck=talk", "--then", "format"),
            listOf("verify-canonical", "--then", "formatDecks"),
            listOf("lint", "--deck=talk", "--then", "lint", "--deck=talk", "--then", ":deck:formatDecks"),
        )
        for (chain in chains) {
            val result = client(*chain.toTypedArray())
            assertEquals(1, result.code, chain.toString())
            assertTrue("unsaved changes" in result.err, chain.toString())
        }
        assertFalse(ran)
    }

    @Test
    fun `the registry follows the open deck and is removed on close`() {
        val server = server()
        assertEquals(canonicalDeckPath(deckFile.path), AppCommandRegistry.readAll(registry).single().second.deckPath)
        server.state = AppCommandAppState(deckPath = null)
        assertNull(AppCommandRegistry.readAll(registry).single().second.deckPath)
        server.close()
        assertTrue(AppCommandRegistry.readAll(registry).isEmpty())
    }

    @Test
    fun `a real lint over the socket prints what the direct runner prints`() {
        val repoDecks = listOf(File("src/desktopMain/resources/decks"), File("deck/src/desktopMain/resources/decks"))
            .first { it.isDirectory }
        System.setProperty("ciacola.cli.defaultDecksDir", repoDecks.absolutePath)
        val deck = canonicalDeckPath(File(repoDecks, "foundation.deck.json").path)
        // The real runner, as the app uses it. Insights stay off, so no trend history is written.
        servers += AppCommandServer(registry, ProcessHandle.current().pid(), "stamp-1").start().also {
            it.state = AppCommandAppState(deckPath = deck)
        }
        val viaApp = client("lint", "--deck=foundation", "--insights=off", environment = AppEnvironment.current)
        val directOut = ByteArrayOutputStream()
        val originalOut = System.out
        val directCode = try {
            System.setOut(PrintStream(directOut, true, StandardCharsets.UTF_8))
            dev.sebastiano.ciacola.decks.DeckCli.run(arrayOf("lint", "--deck=foundation", "--insights=off"))
        } finally {
            System.setOut(originalOut)
        }
        fun mask(text: String) = text.replace(Regex("""in [0-9]+(\.[0-9]+)? ms"""), "in <time> ms")
        assertEquals(directCode, viaApp.code)
        assertEquals(mask(directOut.toString(StandardCharsets.UTF_8)), mask(viaApp.out))
        assertTrue("ran in the open Ciacola app" in viaApp.err)
    }
}

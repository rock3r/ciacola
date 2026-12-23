package dev.sebastiano.ciacola.cli

import dev.sebastiano.ciacola.decks.DeckCli
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The two rules of the command line's app routing: a chain that formats fails closed, and every
 * wait for an app has a deadline.
 */
class AppCommandFailClosedTest {

    private lateinit var root: Path
    private lateinit var registry: Path
    private lateinit var decksDir: File
    private lateinit var deckFile: File
    private val servers = mutableListOf<AppCommandServer>()
    private val fakes = mutableListOf<ServerSocketChannel>()
    private val held = mutableListOf<AppConnection>()
    private val threads: ExecutorService = Executors.newCachedThreadPool()
    private val previousDefault = System.getProperty("ciacola.cli.defaultDecksDir")

    // Short limits, so a stalled app fails the test within seconds.
    private val timeouts = AppTimeouts(connect = 1.seconds, idle = 1500.milliseconds, total = 10.seconds)

    @BeforeTest
    fun setUp() {
        // A short path: macOS limits Unix socket paths to 104 bytes.
        root = Files.createTempDirectory(Path.of("/tmp"), "cf")
        registry = root.resolve("r")
        decksDir = root.resolve("decks").toFile().apply { mkdirs() }
        deckFile = File(decksDir, "talk.deck.json").apply { writeText("{}") }
        System.setProperty("ciacola.cli.defaultDecksDir", decksDir.path)
    }

    @AfterTest
    fun tearDown() {
        servers.forEach { it.close() }
        fakes.forEach { runCatching { it.close() } }
        synchronized(held) { held.forEach { it.close() } }
        threads.shutdownNow()
        if (previousDefault == null) System.clearProperty("ciacola.cli.defaultDecksDir")
        else System.setProperty("ciacola.cli.defaultDecksDir", previousDefault)
        root.toFile().deleteRecursively()
    }

    private class Result(val code: Int, val out: String, val err: String)

    private fun client(vararg args: String): Result {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = AppCommandClient.run(
            args = args.toList(),
            cwd = root.toFile(),
            out = PrintStream(out, true, StandardCharsets.UTF_8),
            err = PrintStream(err, true, StandardCharsets.UTF_8),
            directory = registry,
            stamp = "stamp-1",
            environment = "env-1",
            isAlive = { true },
            timeouts = timeouts,
        )
        return Result(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8))
    }

    private fun server(
        state: AppCommandAppState = AppCommandAppState(deckPath = canonicalDeckPath(deckFile.path)),
        runStep: (AppCommandStep) -> Int,
    ): AppCommandServer = AppCommandServer(registry, ProcessHandle.current().pid(), "stamp-1", runStep, "env-1")
        .start()
        .also {
            it.state = state
            servers += it
        }

    /** A registered app that answers each connection with [answer], which may never return. */
    private fun fakeApp(answer: (AppConnection) -> Unit) {
        AppCommandRegistry.ensurePrivateDirectory(registry)
        val pid = 4242L
        val socket = AppCommandRegistry.socketFile(registry, pid)
        val channel = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        channel.bind(UnixDomainSocketAddress.of(socket))
        fakes += channel
        AppCommandRegistry.write(
            registry,
            AppCommandRegistryEntry(pid, socket.toString(), "stamp-1", canonicalDeckPath(deckFile.path)),
        )
        threads.execute {
            while (channel.isOpen) {
                val connection = runCatching { channel.accept() }.getOrNull()?.let(::AppConnection) ?: break
                synchronized(held) { held += connection }
                threads.execute { runCatching { answer(connection) } }
            }
        }
    }

    private fun AppConnection.send(event: AppCommandEvent) = writeLine(AppCommandProtocol.encodeEvent(event))

    private fun elapsed(block: () -> Result): Pair<Result, Long> {
        val start = TimeSource.Monotonic.markNow()
        val result = block()
        return result to start.elapsedNow().inWholeMilliseconds
    }

    @Test
    fun `a format chain with an unknown later command is refused before anything runs`() {
        var ran = false
        server(runStep = { ran = true; 0 })
        val result = client("format", "--then", "unknown")
        assertEquals(AppCommandClient.INVALID, result.code)
        assertTrue("Unknown command 'unknown'" in result.err, result.err)
        assertTrue("No step ran" in result.err, result.err)
        assertFalse(ran)
        // The direct runner checks the whole chain first too, so the format step never runs.
        assertEquals(2, DeckCli.run(arrayOf("format", "--then", "unknown")))
        assertEquals("{}", deckFile.readText())
    }

    @Test
    fun `a format chain with a flag given twice in a later step is refused before anything runs`() {
        server(runStep = { 0 })
        val result = client("format", "--then", "lint", "--deck=a", "--deck=b")
        assertEquals(AppCommandClient.INVALID, result.code)
        assertTrue("--deck is given more than once" in result.err, result.err)
        assertEquals(2, DeckCli.run(arrayOf("format", "--then", "lint", "--deck=a", "--deck=b")))
        assertEquals("{}", deckFile.readText())
    }

    @Test
    fun `every step of a chain is checked as its tool parses it before the first one runs`() {
        val error = assertFailsWith<IllegalArgumentException> {
            DeckCli.resolveChain(listOf("format", "--then", "lint", "--deck=talk", "--no-such-flag"))
        }
        assertTrue("step 2 (lint)" in error.message.orEmpty(), error.message)
        assertTrue("Unknown CLI flag: --no-such-flag" in error.message.orEmpty(), error.message)
        server(runStep = { 0 })
        assertEquals(
            AppCommandClient.INVALID,
            client("format", "--then", "lint", "--deck=talk", "--no-such-flag").code,
        )
        // A valid chain resolves; a single step is left to its own tool.
        assertEquals(2, DeckCli.resolveChain(listOf("format", "--then", "lint", "--deck=talk")).size)
        assertEquals(1, DeckCli.resolveChain(listOf("lint", "--deck=talk", "--no-such-flag")).size)
    }

    @Test
    fun `a read-only chain that does not resolve falls back, and the direct runner reports it`() {
        server(runStep = { 0 })
        assertEquals(AppCommandClient.FALLBACK, client("lint", "--deck=talk", "--then", "unknown").code)
    }

    @Test
    fun `an app that accepts the connection but never answers is skipped for lint`() {
        fakeApp { /* never answers */ }
        val (result, ms) = elapsed { client("lint", "--deck=talk") }
        assertEquals(AppCommandClient.FALLBACK, result.code)
        assertTrue("did not answer" in result.err, result.err)
        assertTrue(ms < 5_000, "took $ms ms")
    }

    @Test
    fun `an app that never answers makes format refuse the chain`() {
        fakeApp { /* never answers */ }
        val (result, ms) = elapsed { client("format") }
        assertEquals(AppCommandClient.FAILED, result.code)
        assertTrue("did not answer" in result.err, result.err)
        assertTrue("No step ran" in result.err, result.err)
        assertTrue(ms < 5_000, "took $ms ms")
        // A later format step in a chain is refused the same way.
        assertEquals(AppCommandClient.FAILED, client("lint", "--deck=talk", "--then", "formatDecks").code)
    }

    @Test
    fun `an answer that is not a status makes format refuse the chain`() {
        fakeApp { connection ->
            connection.readLine()
            connection.send(AppCommandEvent(out = "nonsense"))
            connection.close()
        }
        assertEquals(AppCommandClient.FAILED, client("format").code)
    }

    @Test
    fun `a registry entry that cannot be read makes format refuse the chain`() {
        AppCommandRegistry.ensurePrivateDirectory(registry)
        registry.resolve("999.json").toFile().writeText("not json")
        val result = client("format")
        assertEquals(AppCommandClient.FAILED, result.code)
        assertTrue("cannot be read" in result.err, result.err)
        // A read-only command does not care: it runs here.
        assertEquals(AppCommandClient.FALLBACK, client("lint", "--deck=talk").code)
    }

    @Test
    fun `an app that dies after it accepted a command fails without running it again`() {
        fakeApp { connection ->
            connection.readLine()
            connection.send(AppCommandEvent(accepted = true))
            connection.send(AppCommandEvent(out = "partial"))
            connection.close()
        }
        val result = client("lint", "--deck=talk")
        assertEquals(AppCommandClient.FAILED, result.code)
        assertEquals("partial\n", result.out)
        assertTrue("closed the connection before the command finished" in result.err, result.err)
        assertTrue("did not run again" in result.err, result.err)
    }

    @Test
    fun `an app that stalls after it accepted a command fails after the idle limit`() {
        fakeApp { connection ->
            connection.readLine()
            connection.send(AppCommandEvent(accepted = true))
            connection.send(AppCommandEvent(out = "partial"))
            // Then silence, with the connection open.
        }
        val (result, ms) = elapsed { client("lint", "--deck=talk") }
        assertEquals(AppCommandClient.FAILED, result.code)
        assertTrue("stopped answering" in result.err, result.err)
        assertTrue(ms in 1_000..8_000, "took $ms ms")
    }

    @Test
    fun `a silent command that runs longer than the idle limit finishes thanks to the heartbeat`() {
        server(runStep = {
            Thread.sleep(timeouts.idle.inWholeMilliseconds * 2)
            println("done")
            0
        })
        val result = client("lint", "--deck=talk")
        assertEquals(0, result.code, result.err)
        assertEquals("done\n", result.out)
    }

    @Test
    fun `timeouts come from the environment and ignore values that are not positive numbers`() {
        val warnings = mutableListOf<String>()
        val env = mapOf(AppTimeouts.CONNECT_ENV to "0.5", AppTimeouts.IDLE_ENV to "-1", AppTimeouts.TOTAL_ENV to "x")
        val read = AppTimeouts.fromEnvironment(env::get, warnings::add)
        assertEquals(500.milliseconds, read.connect)
        assertEquals(AppTimeouts.DEFAULT.idle, read.idle)
        assertEquals(AppTimeouts.DEFAULT.total, read.total)
        assertEquals(2, warnings.size)
    }

    @Test
    fun `format with an unknown argument is refused while an app runs, and says which one`() {
        server(runStep = { 0 })
        val result = client("format", "--help")
        assertEquals(AppCommandClient.INVALID, result.code)
        assertTrue("Unknown argument: --help" in result.err, result.err)
        assertTrue("No step ran" in result.err, result.err)
    }
}

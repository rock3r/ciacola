package dev.sebastiano.ciacola.cli

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.decks.DeckAgentCli
import java.awt.EventQueue
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.PrintStream
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * What the app shows right now, as the command server needs it. Written from the UI thread. [openFile] is the file that
 * the user opened: for a `.ciacola` document, the document and not the unpacked deck file at [deckPath].
 */
data class AppCommandAppState(
    val deckPath: String? = null,
    val presenting: Boolean = false,
    val unsavedChanges: Boolean = false,
    val openFile: String? = null,
)

/**
 * Runs read-only deck commands for scripts/ciacola-cli inside the running app, so a command for
 * the open deck does not start a new JVM. See [AppCommandProtocol] for the protocol and
 * [AppCommandRouting] for which commands qualify.
 *
 * It also brings the app's window to the front when the user opens the file of the open deck again (see
 * [showInRunningApp]). Nothing else changes what the presenter sees: the commands read the deck file on disk and
 * write only their own output, on a background thread of low priority. It runs one command at a
 * time and refuses everything while the app presents. It logs the command's mode and exit code,
 * never its arguments or output, which can hold slide text, notes or comments.
 */
class AppCommandServer internal constructor(
    private val directory: Path,
    private val pid: Long,
    private val stamp: String,
    private val runStep: (AppCommandStep) -> Int = ::runStepInProcess,
    private val environment: String = AppEnvironment.current,
    private val bringToFront: () -> Boolean = ::bringStoryWindowToFront,
) : AutoCloseable {

    @Volatile
    var state: AppCommandAppState = AppCommandAppState()
        set(value) {
            val deckChanged = field.deckPath != value.deckPath || field.openFile != value.openFile
            field = value
            if (deckChanged && !closed.get()) writeRegistry()
        }

    private val closed = AtomicBoolean(false)
    private val busy = AtomicBoolean(false)
    private val socketPath: Path = AppCommandRegistry.socketFile(directory, pid)
    private var channel: ServerSocketChannel? = null

    // The server owns every thread it starts: close() shuts them down. They are low-priority daemon
    // threads, so a command never competes with the stage for the CPU or keeps the app alive.
    private val threads: ExecutorService = Executors.newCachedThreadPool(
        java.lang.Thread.ofPlatform()
            .name("ciacola-cli-", 0)
            .daemon(true)
            .priority(java.lang.Thread.MIN_PRIORITY)
            .factory(),
    )

    internal fun start(): AppCommandServer {
        AppCommandRegistry.ensurePrivateDirectory(directory)
        Files.deleteIfExists(socketPath)
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        server.bind(UnixDomainSocketAddress.of(socketPath))
        runCatching { Files.setPosixFilePermissions(socketPath, PosixFilePermissions.fromString("rw-------")) }
        channel = server
        AppCommandOutput.install()
        writeRegistry()
        // A quit that skips close() (a signal, a crash) still removes the entry; the command line
        // also removes entries whose process has ended.
        runCatching {
            val cleanup = java.lang.Thread.ofPlatform().name("ciacola-cli-cleanup").unstarted { close() }
            Runtime.getRuntime().addShutdownHook(cleanup)
        }
        threads.execute { acceptLoop(server) }
        return this
    }

    private fun writeRegistry() {
        runCatching {
            AppCommandRegistry.write(
                directory,
                AppCommandRegistryEntry(pid, socketPath.toString(), stamp, state.deckPath, state.openFile),
            )
        }.onFailure { CiacolaLoggers.Deck.warn("Could not write the command line registry entry: {}", it.toString()) }
    }

    private fun acceptLoop(server: ServerSocketChannel) {
        while (!closed.get()) {
            val connection = runCatching { server.accept() }.getOrElse { break }
            runCatching { threads.execute { connection.use(::handle) } }.onFailure { connection.close() }
        }
    }

    internal fun handle(channel: SocketChannel) {
        val connection = AppConnection(channel)
        val writer = EventWriter(connection)
        // A client that connects and sends nothing must not hold a thread: the read has a deadline.
        connection.deadline(REQUEST_TIMEOUT)
        val line = runCatching { connection.readLine() }.getOrNull() ?: return
        connection.clearDeadline()
        val request = runCatching { AppCommandProtocol.decodeRequest(line) }.getOrElse {
            writer.send(AppCommandEvent(refused = "the request could not be read"))
            return
        }
        val current = state
        if (request.type == AppCommandRequest.TYPE_STATUS) {
            writer.send(
                AppCommandEvent(
                    status = AppCommandStatus(
                        pid = pid,
                        stamp = stamp,
                        deckPath = current.deckPath,
                        presenting = current.presenting,
                        unsavedChanges = current.unsavedChanges,
                    ),
                ),
            )
            return
        }
        if (request.type == AppCommandRequest.TYPE_SHOW) {
            writer.send(show(request, current)?.let { AppCommandEvent(refused = it) } ?: AppCommandEvent(accepted = true))
            return
        }
        // Something may have replaced System.out since the server started: route the new streams.
        AppCommandOutput.install()
        val refusal = refusalFor(request, current)
        if (refusal != null) {
            writer.send(AppCommandEvent(refused = refusal))
            return
        }
        if (!busy.compareAndSet(false, true)) {
            writer.send(AppCommandEvent(refused = "the app is running another command"))
            return
        }
        try {
            writer.send(AppCommandEvent(accepted = true))
            writer.send(AppCommandEvent(exit = runSteps(request.steps, writer)))
        } finally {
            busy.set(false)
        }
    }

    /** Brings the window to the front. Returns why it is not there, or null when it is. */
    private fun show(request: AppCommandRequest, current: AppCommandAppState): String? {
        if (request.version != AppCommandProtocol.VERSION) return "it speaks another protocol version"
        if (current.openFile == null || request.openFile != current.openFile) return "it has another deck open"
        val task = FutureTask(bringToFront)
        EventQueue.invokeLater(task)
        val isInFront = runCatching { task.get(SHOW_TIMEOUT.inWholeMilliseconds, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        // Too late: the other process opens the file itself then.
        task.cancel(false)
        CiacolaLoggers.Deck.info("The open deck was opened again, window in front: {}", isInFront)
        return if (isInFront) null else "its window did not come to the front"
    }

    /** Why the app will not run [request], or null when it will. */
    internal fun refusalFor(request: AppCommandRequest, current: AppCommandAppState): String? = when {
        request.version != AppCommandProtocol.VERSION -> "it speaks another protocol version"
        request.type != AppCommandRequest.TYPE_RUN -> "it does not know the request type"
        request.stamp != stamp -> "it was built from different code"
        request.environment != environment -> "it runs with other settings (environment, properties, folders or locale)"
        current.presenting -> "it is presenting"
        current.deckPath == null || request.deckPath != current.deckPath -> "it has another deck open"
        request.steps.isEmpty() -> "the request has no command"
        request.steps.any { it.tool != "agent" || !AppCommandRouting.isReadOnly(it.args) } ->
            "it only runs read-only deck commands"
        request.steps.any { AppCommandRouting.deckPathOf(it.args) != current.deckPath } -> "it has another deck open"
        !AppCommandOutput.isInstalled() -> "its output streams were replaced"
        else -> null
    }

    private fun runSteps(steps: List<AppCommandStep>, writer: EventWriter): Int {
        var code = 0
        val outSink = LineSink { text, newline -> writer.send(AppCommandEvent(out = text, newline = newline)) }
        val errSink = LineSink { text, newline -> writer.send(AppCommandEvent(err = text, newline = newline)) }
        // The command runs on a thread of its own, so that every thread it starts inherits the sinks.
        val worker = threads.submit {
            AppCommandOutput.capture(outSink, errSink) {
                for (step in steps) {
                    val mode = step.args.firstOrNull { it.startsWith("--") && '=' !in it } ?: "--capture-request"
                    val start = System.nanoTime()
                    code = runCatching { runStep(step) }.getOrElse { error ->
                        System.err.println("Error: ${error.message ?: error::class.simpleName}")
                        1
                    }
                    CiacolaLoggers.Deck.info(
                        "Ran {} for the command line in {} ms, exit {}",
                        mode,
                        CiacolaLoggers.elapsedMs(start),
                        code,
                    )
                    if (code != 0) break
                }
            }
        }
        // The heartbeat tells the command line that the app still works while the command is silent.
        while (true) {
            try {
                worker.get(HEARTBEAT.inWholeMilliseconds, TimeUnit.MILLISECONDS)
                break
            } catch (_: TimeoutException) {
                writer.send(AppCommandEvent(alive = true))
            } catch (_: Exception) {
                // The command did not finish normally: never report success for it.
                code = 1
                break
            }
        }
        outSink.flush()
        errSink.flush()
        return code
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { channel?.close() }
        AppCommandRegistry.remove(directory, pid)
        threads.shutdown()
    }

    /**
     * Sends events. A client that stops reading (suspended, for example) must not block the command
     * forever: each write has a deadline, after which the connection closes and the command runs to
     * its end with its output dropped.
     */
    private class EventWriter(private val connection: AppConnection) {
        @Synchronized
        fun send(event: AppCommandEvent) {
            runCatching {
                connection.deadline(WRITE_TIMEOUT)
                connection.writeLine(AppCommandProtocol.encodeEvent(event))
                connection.clearDeadline()
            }
        }
    }

    companion object {
        /** How long the server waits for the request line after a client connects. */
        private val REQUEST_TIMEOUT: Duration = 5.seconds

        /** How long one event may take to write before the server drops the connection. */
        private val WRITE_TIMEOUT: Duration = 10.seconds

        /** How long the UI thread may take to bring the window to the front. Shorter than the client waits. */
        private val SHOW_TIMEOUT: Duration = 1.seconds

        /** How often the server tells the client that a silent command still runs. */
        internal val HEARTBEAT: Duration = 1.seconds

        /** Starts the server, or returns null (and logs why) when it cannot: the app then works as before. */
        fun startOrNull(directory: Path = AppCommandRegistry.directory()): AppCommandServer? {
            if (System.getProperty("ciacola.cli.server")?.equals("false", ignoreCase = true) == true) return null
            val stamp = AppBuildStamp.current ?: return null
            return runCatching {
                AppCommandServer(directory, ProcessHandle.current().pid(), stamp).start()
            }.getOrElse {
                CiacolaLoggers.Deck.warn("The command line server did not start: {}", it.toString())
                null
            }
        }

        private fun runStepInProcess(step: AppCommandStep): Int = DeckAgentCli.runCli(step.args.toTypedArray())
    }
}

/** Collects bytes into lines and sends each complete line; [flush] sends what is left. */
internal class LineSink(private val send: (String, Boolean) -> Unit) {
    private val buffer = ByteArrayOutputStream()

    @Synchronized
    fun write(bytes: ByteArray, offset: Int, length: Int) {
        for (index in offset until offset + length) {
            val byte = bytes[index]
            if (byte == '\n'.code.toByte()) {
                send(buffer.toString(StandardCharsets.UTF_8), true)
                buffer.reset()
            } else {
                buffer.write(byte.toInt())
            }
        }
    }

    @Synchronized
    fun flush() {
        if (buffer.size() > 0) {
            send(buffer.toString(StandardCharsets.UTF_8), false)
            buffer.reset()
        }
    }
}

/**
 * Sends `System.out` and `System.err` of the threads that run a command, and of the threads they
 * start, to that command's sinks. Every other thread keeps writing to the app's own streams.
 */
internal object AppCommandOutput {
    private val sinks = InheritableThreadLocal<Pair<LineSink, LineSink>?>()
    private var installedOut: PrintStream? = null
    private var installedErr: PrintStream? = null

    @Synchronized
    fun install() {
        if (isInstalled()) return
        val originalOut = System.out
        val originalErr = System.err
        installedOut = PrintStream(RoutingStream(originalOut) { sinks.get()?.first }, true, StandardCharsets.UTF_8)
        installedErr = PrintStream(RoutingStream(originalErr) { sinks.get()?.second }, true, StandardCharsets.UTF_8)
        System.setOut(installedOut)
        System.setErr(installedErr)
    }

    fun isInstalled(): Boolean = installedOut != null && System.out === installedOut && System.err === installedErr

    fun capture(out: LineSink, err: LineSink, block: () -> Unit) {
        sinks.set(out to err)
        try {
            block()
        } finally {
            System.out.flush()
            System.err.flush()
            sinks.set(null)
        }
    }

    private class RoutingStream(
        private val fallback: OutputStream,
        private val sink: () -> LineSink?,
    ) : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            val target = sink()
            if (target != null) target.write(b, off, len) else fallback.write(b, off, len)
        }

        override fun flush() {
            if (sink() == null) fallback.flush()
        }
    }
}

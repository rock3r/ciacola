package dev.sebastiano.ciacola.cli

import dev.sebastiano.ciacola.decks.DeckCli
import java.io.File
import java.io.PrintStream
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * The command line side of [AppCommandServer]. scripts/ciacola-cli starts it before the direct
 * runner when a registry entry exists. It sends the command to a running app that has the same
 * deck open and the same build stamp, prints what the app streams back and exits with its exit
 * code. Every wait has a deadline (see [AppTimeouts]).
 *
 * Two rules decide what happens when something goes wrong:
 * - A chain that only reads falls back: the client exits with [FALLBACK] and the script runs the
 *   chain itself, as long as the app has not accepted the command. Once the app accepted it, the
 *   command may have printed part of its output, so a failure is an error and nothing runs again.
 * - A chain that formats decks fails closed: when anything in its check fails (the chain does not
 *   read, an app does not answer, an answer makes no sense), the client refuses the whole chain
 *   with a non-zero exit code and no step runs. It falls back only when every app answered and
 *   none has unsaved changes in a folder the chain formats.
 */
object AppCommandClient {
    /** Exit code that tells scripts/ciacola-cli to run the command itself. */
    const val FALLBACK: Int = 75

    /** Exit code for a refused format chain, and for a command the app accepted but did not finish. */
    const val FAILED: Int = 1

    /** Exit code for a format chain that cannot be read, as the direct runner uses for bad arguments. */
    const val INVALID: Int = 2

    @JvmStatic
    fun main(args: Array<String>) {
        val code = try {
            val timeouts = AppTimeouts.fromEnvironment(warn = System.err::println)
            run(args.toList(), File(System.getProperty("user.dir")), timeouts = timeouts)
        } catch (error: Exception) {
            // Setting up failed (the registry folder or the environment could not be read).
            if (AppCommandRouting.mayFormat(args.toList())) {
                refuse(System.err, "the check for unsaved changes failed (${error::class.simpleName})", FAILED)
            } else {
                FALLBACK
            }
        }
        System.out.flush()
        System.err.flush()
        exitProcess(code)
    }

    fun run(
        args: List<String>,
        cwd: File,
        out: PrintStream = System.out,
        err: PrintStream = System.err,
        directory: Path = AppCommandRegistry.directory(),
        stamp: String? = AppBuildStamp.current,
        environment: String = AppEnvironment.current,
        isAlive: (Long) -> Boolean = { pid -> ProcessHandle.of(pid).map { it.isAlive }.orElse(false) },
        timeouts: AppTimeouts = AppTimeouts.DEFAULT,
    ): Int {
        val writes = AppCommandRouting.mayFormat(args)
        return try {
            route(args, cwd, out, err, directory, stamp, environment, isAlive, timeouts, writes)
        } catch (error: Exception) {
            if (writes) refuse(err, "the check for unsaved changes failed (${error::class.simpleName})", FAILED) else FALLBACK
        }
    }

    @Suppress("LongParameterList")
    private fun route(
        args: List<String>,
        cwd: File,
        out: PrintStream,
        err: PrintStream,
        directory: Path,
        stamp: String?,
        environment: String,
        isAlive: (Long) -> Boolean,
        timeouts: AppTimeouts,
        writes: Boolean,
    ): Int {
        // The same checks as the direct runner, before anything runs. A read-only chain that fails
        // them falls back, and the direct runner reports the problem; a format chain is refused.
        val invocations = runCatching { DeckCli.resolveChain(args) }.getOrElse { error ->
            return if (writes) refuse(err, error.message ?: "the command could not be read", INVALID) else FALLBACK
        }
        if (writes) {
            AppCommandRegistry.unreadable(directory).firstOrNull()?.let { file ->
                return refuse(err, "the registry entry $file cannot be read. If no Ciacola app runs, delete it", FAILED)
            }
        }
        val entries = liveEntries(directory, isAlive)
        if (entries.isEmpty()) return FALLBACK
        return when (val decision = AppCommandRouting.decide(invocations, cwd)) {
            is AppCommandRouting.Decision.Direct -> FALLBACK
            is AppCommandRouting.Decision.Format -> checkFormat(decision, entries, directory, err, timeouts)
            is AppCommandRouting.Decision.App -> {
                val entry = entries.firstOrNull { it.deckPath == decision.deckPath } ?: return FALLBACK
                if (stamp == null || entry.stamp != stamp) {
                    err.println(
                        "ciacola-cli: the open Ciacola app was built from different code, so this command " +
                            "runs here instead.",
                    )
                    return FALLBACK
                }
                val request = AppCommandRequest(
                    stamp = stamp,
                    deckPath = decision.deckPath,
                    steps = decision.steps,
                    environment = environment,
                )
                send(entry, request, invocations.flatMap { it.warnings }, out, err, timeouts)
            }
        }
    }

    /** Entries whose process still runs. Entries of processes that ended are deleted. */
    internal fun liveEntries(directory: Path, isAlive: (Long) -> Boolean): List<AppCommandRegistryEntry> =
        AppCommandRegistry.readAll(directory).mapNotNull { (_, entry) ->
            if (isAlive(entry.pid) && File(entry.socket).exists()) {
                entry
            } else {
                AppCommandRegistry.remove(directory, entry.pid)
                null
            }
        }

    /**
     * `format` rewrites deck files on disk. The open app reloads a deck file that changed on disk
     * when it has no unsaved changes, so formatting is safe then and the whole chain runs here.
     * Every running app is asked what it has open now (the registry entry may be out of date). The
     * chain is refused before any step runs when an app has unsaved changes to a deck in a folder
     * the chain formats, when an app does not answer in time, and when a format step has no
     * decks folder.
     */
    private fun checkFormat(
        decision: AppCommandRouting.Decision.Format,
        entries: List<AppCommandRegistryEntry>,
        directory: Path,
        err: PrintStream,
        timeouts: AppTimeouts,
    ): Int {
        if (decision.decksDirs.isEmpty()) {
            val problem = decision.problem?.trimEnd('.') ?: "a format step has no decks folder (--dir=<folder>)"
            return refuse(err, problem, INVALID)
        }
        for (entry in entries) {
            val status = status(entry, timeouts) ?: return refuse(
                err,
                "the Ciacola app with process ${entry.pid} did not answer within ${timeouts.connect}, so " +
                    "its unsaved changes are unknown. If no Ciacola app runs, delete " +
                    "${AppCommandRegistry.entryFile(directory, entry.pid)}",
                FAILED,
            )
            val deckPath = status.deckPath ?: continue
            val folder = File(deckPath).parentFile?.let { canonicalDeckPath(it.path) }
            if (status.unsavedChanges && folder in decision.decksDirs) {
                return refuse(
                    err,
                    "the open Ciacola app has unsaved changes to ${File(deckPath).name}. Save or undo them " +
                        "in the app, then run the command again",
                    FAILED,
                )
            }
        }
        return FALLBACK
    }

    private fun refuse(err: PrintStream, reason: String, code: Int): Int {
        err.println("ciacola-cli: not formatting: $reason. No step ran.")
        return code
    }

    /** The app's status, or null when it does not answer in time or the answer is not a status. */
    private fun status(entry: AppCommandRegistryEntry, timeouts: AppTimeouts): AppCommandStatus? = runCatching {
        AppConnection.open(entry.socket, timeouts.connect).use { connection ->
            connection.writeLine(
                AppCommandProtocol.encodeRequest(AppCommandRequest(type = AppCommandRequest.TYPE_STATUS, stamp = "")),
            )
            connection.readEvent()?.status
        }
    }.getOrNull()

    private fun send(
        entry: AppCommandRegistryEntry,
        request: AppCommandRequest,
        warnings: List<String>,
        out: PrintStream,
        err: PrintStream,
        timeouts: AppTimeouts,
    ): Int {
        val connection = runCatching { AppConnection.open(entry.socket, timeouts.connect) }.getOrElse {
            err.println("ciacola-cli: the open Ciacola app did not answer, so this command runs here instead.")
            return FALLBACK
        }
        connection.use {
            // Until the app accepts the command nothing has run, so any problem falls back.
            val first = runCatching {
                connection.writeLine(AppCommandProtocol.encodeRequest(request))
                connection.readEvent()
            }.getOrNull()
            if (first?.refused != null) {
                err.println(
                    "ciacola-cli: the open Ciacola app did not run this command (${first.refused}), " +
                        "so it runs here instead.",
                )
                return FALLBACK
            }
            if (first?.accepted != true) {
                err.println(
                    "ciacola-cli: the open Ciacola app did not answer within ${timeouts.connect}, so this " +
                        "command runs here instead.",
                )
                return FALLBACK
            }
            // Only now: when the command falls back, the direct runner prints them.
            warnings.forEach(err::println)
            return stream(connection, entry, out, err, timeouts)
        }
    }

    /**
     * Prints what the app sends for a command it accepted, until its exit code or a deadline.
     *
     * Another thread reads the connection, so a slow reader of this output (a pager, a paused
     * terminal) never looks like a stalled app, and the app never waits for that reader.
     */
    private fun stream(
        connection: AppConnection,
        entry: AppCommandRegistryEntry,
        out: PrintStream,
        err: PrintStream,
        timeouts: AppTimeouts,
    ): Int {
        val received = LinkedBlockingQueue<Received>()
        thread(name = "ciacola-cli-reader", isDaemon = true) { receive(connection, timeouts) { received.add(it) } }
        while (true) {
            val event = when (val next = received.take()) {
                is Received.Lost -> return lost(err, entry, next.reason)
                is Received.Event -> next.event
            }
            when {
                event.out != null -> if (event.newline) out.println(event.out) else out.print(event.out)
                event.err != null -> if (event.newline) err.println(event.err) else err.print(event.err)
                event.exit != null -> {
                    err.println(
                        "ciacola-cli: ran in the open Ciacola app (process ${entry.pid}), from the deck file on disk.",
                    )
                    return event.exit
                }
            }
        }
    }

    /** What [receive] hands over. The last one is an event with the exit code, or [Lost]. */
    private sealed interface Received {
        class Event(val event: AppCommandEvent) : Received

        class Lost(val reason: String) : Received
    }

    /** Reads the app's events and hands them to [send], until the exit code, a deadline or a broken connection. */
    private fun receive(connection: AppConnection, timeouts: AppTimeouts, send: (Received) -> Unit) {
        val start = TimeSource.Monotonic.markNow()
        while (true) {
            val left = timeouts.total - start.elapsedNow()
            if (left <= Duration.ZERO) return send(Received.Lost("did not finish within ${timeouts.total}"))
            connection.deadline(minOf(timeouts.idle, left))
            val event = runCatching { connection.readEvent() }.getOrElse {
                val reason = when {
                    !connection.timedOut -> "sent something unexpected or broke the connection"
                    start.elapsedNow() >= timeouts.total -> "did not finish within ${timeouts.total}"
                    else -> "stopped answering for ${timeouts.idle}"
                }
                return send(Received.Lost(reason))
            } ?: return send(Received.Lost("closed the connection before the command finished"))
            // A heartbeat (alive) only resets the deadline.
            if (event.alive != true) send(Received.Event(event))
            if (event.exit != null) return
        }
    }

    private fun lost(err: PrintStream, entry: AppCommandRegistryEntry, reason: String): Int {
        err.println(
            "ciacola-cli: the open Ciacola app (process ${entry.pid}) accepted this command but $reason. " +
                "Its output may be incomplete. The command did not run again here; use --no-app to run it here.",
        )
        return FAILED
    }
}

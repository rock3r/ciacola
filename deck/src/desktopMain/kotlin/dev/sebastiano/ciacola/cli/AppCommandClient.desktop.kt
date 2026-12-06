package dev.sebastiano.ciacola.cli

import dev.sebastiano.ciacola.decks.DeckCli
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.PrintStream
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * The command line side of [AppCommandServer]. scripts/ciacola-cli starts it before the direct
 * runner when a registry entry exists. It sends the command to a running app that has the same
 * deck open and the same build stamp, prints what the app streams back and exits with its exit
 * code. In every other case it exits with [FALLBACK], and the script runs the command itself.
 */
object AppCommandClient {
    /** Exit code that tells scripts/ciacola-cli to run the command itself. */
    const val FALLBACK: Int = 75

    @JvmStatic
    fun main(args: Array<String>) {
        val code = runCatching { run(args.toList(), File(System.getProperty("user.dir"))) }.getOrDefault(FALLBACK)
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
    ): Int {
        val invocations = runCatching { DeckCli.splitSteps(args).map(DeckCli::resolve) }.getOrNull() ?: return FALLBACK
        val entries = liveEntries(directory, isAlive)
        if (entries.isEmpty()) return FALLBACK
        return when (val decision = AppCommandRouting.decide(invocations, cwd)) {
            is AppCommandRouting.Decision.Direct -> FALLBACK
            is AppCommandRouting.Decision.Format -> checkFormat(decision, entries, err)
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
                send(entry, request, out, err)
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
     * With unsaved changes the rewrite would conflict with them, so the whole chain is refused
     * before any step runs. A format step without a decks folder is refused too, since its folder
     * is unknown.
     */
    private fun checkFormat(
        decision: AppCommandRouting.Decision.Format,
        entries: List<AppCommandRegistryEntry>,
        err: PrintStream,
    ): Int {
        if (decision.decksDirs.isEmpty()) {
            err.println("ciacola-cli: not formatting: a format step has no decks folder (--dir=<folder>).")
            return 1
        }
        for (entry in entries) {
            val deckPath = entry.deckPath ?: continue
            if (File(deckPath).parentFile?.let { canonicalDeckPath(it.path) } !in decision.decksDirs) continue
            val status = exchange(entry, AppCommandRequest(type = AppCommandRequest.TYPE_STATUS, stamp = ""))
                .firstOrNull { it.status != null }?.status ?: continue
            if (status.unsavedChanges) {
                err.println(
                    "ciacola-cli: not formatting: the open Ciacola app has unsaved changes to " +
                        "${File(deckPath).name}. Save or undo them in the app, then run format again.",
                )
                return 1
            }
        }
        return FALLBACK
    }

    private fun send(entry: AppCommandRegistryEntry, request: AppCommandRequest, out: PrintStream, err: PrintStream): Int {
        var printed = false
        var result: Int? = null
        val ok = runCatching {
            connect(entry).use { channel ->
                val reader = BufferedReader(InputStreamReader(Channels.newInputStream(channel), StandardCharsets.UTF_8))
                writeRequest(channel, request)
                while (result == null) {
                    val line = reader.readLine() ?: break
                    val event = AppCommandProtocol.decodeEvent(line)
                    when {
                        event.refused != null -> {
                            err.println(
                                "ciacola-cli: the open Ciacola app did not run this command (${event.refused}), " +
                                    "so it runs here instead.",
                            )
                            return FALLBACK
                        }
                        event.out != null -> {
                            printed = true
                            if (event.newline) out.println(event.out) else out.print(event.out)
                        }
                        event.err != null -> {
                            printed = true
                            if (event.newline) err.println(event.err) else err.print(event.err)
                        }
                        event.exit != null -> result = event.exit
                    }
                }
            }
        }.isSuccess
        val code = result
        if (code != null) {
            err.println(
                "ciacola-cli: ran in the open Ciacola app (process ${entry.pid}), from the deck file on disk.",
            )
            return code
        }
        if (!printed) return FALLBACK
        err.println("ciacola-cli: lost the connection to the open Ciacola app${if (ok) "" else " (error)"}.")
        return 1
    }

    private fun exchange(entry: AppCommandRegistryEntry, request: AppCommandRequest): List<AppCommandEvent> =
        runCatching {
            connect(entry).use { channel ->
                writeRequest(channel, request)
                BufferedReader(InputStreamReader(Channels.newInputStream(channel), StandardCharsets.UTF_8))
                    .lineSequence()
                    .map(AppCommandProtocol::decodeEvent)
                    .toList()
            }
        }.getOrDefault(emptyList())

    private fun connect(entry: AppCommandRegistryEntry): SocketChannel =
        SocketChannel.open(StandardProtocolFamily.UNIX).apply { connect(UnixDomainSocketAddress.of(entry.socket)) }

    private fun writeRequest(channel: SocketChannel, request: AppCommandRequest) {
        val bytes = (AppCommandProtocol.encodeRequest(request) + "\n").toByteArray(StandardCharsets.UTF_8)
        val output = Channels.newOutputStream(channel)
        output.write(bytes)
        output.flush()
    }
}

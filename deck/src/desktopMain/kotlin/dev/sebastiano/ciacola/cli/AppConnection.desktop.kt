package dev.sebastiano.ciacola.cli

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * One end of a command line connection, used by [AppCommandClient] and [AppCommandServer].
 *
 * Every wait on the connection is bounded. [deadline] arms a timer; when it fires before the next
 * [deadline] or [clearDeadline], the timer closes the channel, so the connect, read or write that
 * waits on it fails at once and [timedOut] turns true. A blocking channel ignores socket timeouts,
 * which is why the timer closes the channel instead.
 */
internal class AppConnection(private val channel: SocketChannel) : AutoCloseable {
    @Volatile
    var timedOut: Boolean = false
        private set

    private var timer: ScheduledFuture<*>? = null

    private val reader by lazy {
        BufferedReader(InputStreamReader(Channels.newInputStream(channel), StandardCharsets.UTF_8))
    }
    private val output: OutputStream by lazy { Channels.newOutputStream(channel) }

    /** Closes the connection unless the next [deadline] or [clearDeadline] comes within [timeout]. */
    @Synchronized
    fun deadline(timeout: Duration) {
        timer?.cancel(false)
        timer = watchdog.schedule(
            {
                timedOut = true
                runCatching { channel.close() }
            },
            timeout.inWholeMilliseconds.coerceAtLeast(1),
            TimeUnit.MILLISECONDS,
        )
    }

    @Synchronized
    fun clearDeadline() {
        timer?.cancel(false)
        timer = null
    }

    /** Reads one line, or returns null at the end of the stream. */
    fun readLine(): String? = reader.readLine()

    fun readEvent(): AppCommandEvent? = readLine()?.let(AppCommandProtocol::decodeEvent)

    fun writeLine(line: String) {
        output.write((line + "\n").toByteArray(StandardCharsets.UTF_8))
        output.flush()
    }

    override fun close() {
        clearDeadline()
        runCatching { channel.close() }
    }

    companion object {
        // One daemon thread for every timer: it only closes channels, so it never waits itself.
        private val watchdog = ScheduledThreadPoolExecutor(
            1,
            java.lang.Thread.ofPlatform().name("ciacola-cli-deadline").daemon(true).factory(),
        ).apply { removeOnCancelPolicy = true }

        /** Connects to [socket]; the connect and everything up to the next deadline must end within [timeout]. */
        fun open(socket: String, timeout: Duration): AppConnection {
            val connection = AppConnection(SocketChannel.open(StandardProtocolFamily.UNIX))
            connection.deadline(timeout)
            try {
                connection.channel.connect(UnixDomainSocketAddress.of(socket))
            } catch (error: Exception) {
                connection.close()
                throw error
            }
            return connection
        }
    }
}

/**
 * How long the command line waits for an open app. [connect] bounds connecting, sending the
 * request and the app's first answer (accepted, refused or its status). [idle] bounds the silence
 * while the app runs a command it accepted; the app sends a heartbeat every second, so only a
 * stalled app stays silent that long. [total] bounds the whole command.
 *
 * Each can be set in seconds with an environment variable: [CONNECT_ENV], [IDLE_ENV], [TOTAL_ENV].
 */
data class AppTimeouts(val connect: Duration, val idle: Duration, val total: Duration) {
    companion object {
        const val CONNECT_ENV: String = "CIACOLA_CLI_APP_CONNECT_TIMEOUT"
        const val IDLE_ENV: String = "CIACOLA_CLI_APP_IDLE_TIMEOUT"
        const val TOTAL_ENV: String = "CIACOLA_CLI_APP_TOTAL_TIMEOUT"

        val DEFAULT: AppTimeouts = AppTimeouts(
            connect = 2.seconds,
            idle = 15.seconds,
            total = 30.minutes,
        )

        /** Reads the overrides; a value that is not a positive number of seconds keeps the default. */
        fun fromEnvironment(env: (String) -> String? = System::getenv, warn: (String) -> Unit = {}): AppTimeouts {
            fun read(name: String, default: Duration): Duration {
                val raw = env(name)?.trim()?.takeIf { it.isNotEmpty() } ?: return default
                val seconds = raw.toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }
                if (seconds == null) {
                    warn("ciacola-cli: $name=$raw is not a positive number of seconds; using $default.")
                    return default
                }
                return (seconds * 1000).toLong().coerceAtLeast(1).milliseconds
            }
            return AppTimeouts(
                connect = read(CONNECT_ENV, DEFAULT.connect),
                idle = read(IDLE_ENV, DEFAULT.idle),
                total = read(TOTAL_ENV, DEFAULT.total),
            )
        }
    }
}

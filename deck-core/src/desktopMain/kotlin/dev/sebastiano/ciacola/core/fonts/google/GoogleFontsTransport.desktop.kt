package dev.sebastiano.ciacola.core.fonts.google

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URISyntaxException
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.slf4j.LoggerFactory

/**
 * Downloads one URL. The embedder reaches the network only through this interface, so tests use a
 * fake.
 *
 * An implementation returns the whole body of a successful response. It throws
 * [GoogleFontsHttpStatusException] for an HTTP error status, and [IOException] for a network error,
 * a body larger than `maxBytes`, or a body shorter than its `Content-Length`.
 */
fun interface GoogleFontsTransport {
    fun get(url: String, maxBytes: Long): ByteArray

    /**
     * Prepares the transport for a first request without sending one, so that request does not
     * wait for that work. The default does nothing. It may block: call it off the UI thread.
     */
    fun warmUp() = Unit

    /**
     * Starts opening a connection to the host of [url] in the background and returns at once, so
     * a request to that host that follows soon does not wait for the connection. It may send a
     * `HEAD` request for [url]. It never throws. The default does nothing.
     */
    fun preconnect(url: String) = Unit
}

/** An HTTP response with a status other than 200. */
class GoogleFontsHttpStatusException(val url: String, val status: Int) : IOException("HTTP $status for $url")

/**
 * The real [GoogleFontsTransport]: HTTPS with the JDK HTTP client, no API key, and a generic user
 * agent. It sends nothing but the URL. It does not retry: the embedder tries a second host instead.
 *
 * Creating a transport is cheap: it builds no HTTP client. The client comes from [clients] on the
 * first request or on [warmUp], whichever is first, and only once. By default all transports with
 * the same [connectTimeout] share one client for the whole app, with its connections.
 *
 * Until a host has answered once, only one request to it is sent at a time. The others wait for
 * that answer and then share its HTTP/2 connection. Without this, a list of previews opens one TLS
 * connection per row at the same moment. In a fresh process each of those handshakes loads and
 * runs the TLS code, so they compete for the CPU, and all but one connection is then dropped. On a
 * busy computer the handshakes can then run past the connect timeout, fail, and start again.
 * [preconnect] opens the connection to a host before its first request needs it.
 *
 * [requestTimeout] ends when the response headers arrive: the JDK client never times out the body.
 * So a download that receives no bytes for [stallTimeout] fails. A slow one that still moves goes on.
 */
class HttpGoogleFontsTransport(
    private val connectTimeout: Duration = Duration.ofSeconds(20),
    private val requestTimeout: Duration = Duration.ofMinutes(3),
    private val stallTimeout: Duration = Duration.ofSeconds(30),
    private val clients: (connectTimeout: Duration) -> HttpClient = GoogleFontsHttpClients::forConnectTimeout,
) : GoogleFontsTransport {
    private val client: HttpClient by lazy { clients(connectTimeout) }

    /** The hosts that answered at least once, so their connection is open or can be opened again. */
    private val answeredHosts = ConcurrentHashMap.newKeySet<String>()

    /** For each host that has not answered yet, the request that is opening the first connection. */
    private val firstRequests = ConcurrentHashMap<String, CompletableFuture<Unit>>()

    /** Builds the HTTP client now, if no request did it yet. Blocks for a moment: call it off the UI thread. */
    override fun warmUp() {
        client
    }

    override fun get(url: String, maxBytes: Long): ByteArray {
        val uri = try {
            URI(url)
        } catch (error: URISyntaxException) {
            throw IOException("$url is not a valid address.", error)
        }
        val request = HttpRequest.newBuilder(uri)
            .timeout(requestTimeout)
            .header("User-Agent", USER_AGENT)
            .GET()
            .build()
        val response = try {
            sendOncePerNewHost(originOf(uri), request)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("The download of $url was interrupted.", interrupted)
        }
        response.body().use { body ->
            if (response.statusCode() != 200) throw GoogleFontsHttpStatusException(url, response.statusCode())
            val declared = response.headers().firstValueAsLong("Content-Length").orElse(-1L)
            if (declared > maxBytes) throw IOException("$url is $declared bytes, more than the limit of $maxBytes.")
            val bytes = readUnlessStalled(url, body, maxBytes + 1)
            if (bytes.size > maxBytes) throw IOException("$url is more than the limit of $maxBytes bytes.")
            if (declared >= 0 && bytes.size.toLong() != declared) {
                throw IOException("The download of $url stopped after ${bytes.size} of $declared bytes.")
            }
            return bytes
        }
    }

    /** Reads [body] to its end or to [limit] bytes. Throws when no bytes arrive for [stallTimeout]. */
    private fun readUnlessStalled(url: String, body: InputStream, limit: Long): ByteArray {
        val watch = StallWatch(body, stallTimeout.toNanos())
        try {
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(READ_BUFFER_BYTES)
            while (bytes.size() < limit) {
                val count = body.read(buffer, 0, minOf(buffer.size.toLong(), limit - bytes.size()).toInt())
                if (count < 0) break
                watch.onBytes()
                bytes.write(buffer, 0, count)
            }
            if (!watch.stalled) return bytes.toByteArray()
        } catch (error: IOException) {
            if (!watch.stalled) throw error
        } finally {
            watch.stop()
        }
        throw IOException("The download of $url received no data for ${stallTimeout.toMillis()} ms.")
    }

    /**
     * Closes [body] when [onBytes] is not called for [timeoutNanos]. That wakes a blocked read of
     * the JDK client's body stream, which then throws.
     */
    private class StallWatch(private val body: InputStream, private val timeoutNanos: Long) {
        @Volatile
        var stalled = false
            private set

        @Volatile
        private var stopped = false

        @Volatile
        private var lastBytesAt = System.nanoTime()

        init {
            checkIn(timeoutNanos)
        }

        fun onBytes() {
            lastBytesAt = System.nanoTime()
        }

        fun stop() {
            stopped = true
        }

        private fun checkIn(nanos: Long) =
            CompletableFuture.delayedExecutor(nanos, TimeUnit.NANOSECONDS).execute(::check)

        private fun check() {
            if (stopped) return
            val left = timeoutNanos - (System.nanoTime() - lastBytesAt)
            if (left > 0) {
                checkIn(left)
            } else {
                stalled = true
                runCatching { body.close() }
            }
        }
    }

    /**
     * Sends a `HEAD` request for [url] in the background, unless its host has answered already or
     * a first request to it is in flight. Until the answer comes, requests to that host wait for
     * it, as they wait for any first request, and then share its connection.
     */
    override fun preconnect(url: String) {
        val uri = runCatching { URI(url) }.getOrNull() ?: return
        val origin = originOf(uri)
        if (origin in answeredHosts) return
        val mine = CompletableFuture<Unit>()
        if (firstRequests.putIfAbsent(origin, mine) != null) return
        val request = HttpRequest.newBuilder(uri)
            .timeout(requestTimeout)
            .header("User-Agent", USER_AGENT)
            .method("HEAD", HttpRequest.BodyPublishers.noBody())
            .build()
        val sent = runCatching { client.sendAsync(request, HttpResponse.BodyHandlers.discarding()) }
        sent.getOrNull()?.whenComplete { _, error ->
            if (error == null) answeredHosts += origin
            firstRequests.remove(origin, mine)
            mine.complete(Unit)
        } ?: run {
            firstRequests.remove(origin, mine)
            mine.complete(Unit)
        }
    }

    /**
     * Sends [request]. While no request to [origin] has been answered, the first caller sends and
     * the others wait for its answer or its failure, then send. After a failure, every waiting
     * request tries on its own, so one bad attempt does not hold up the rest for longer.
     */
    private fun sendOncePerNewHost(origin: String, request: HttpRequest): HttpResponse<InputStream> {
        if (origin !in answeredHosts) {
            val mine = CompletableFuture<Unit>()
            val first = firstRequests.putIfAbsent(origin, mine)
            if (first == null) {
                try {
                    return client.send(request, HttpResponse.BodyHandlers.ofInputStream()).also { answeredHosts += origin }
                } finally {
                    firstRequests.remove(origin, mine)
                    mine.complete(Unit)
                }
            }
            first.get()
        }
        return client.send(request, HttpResponse.BodyHandlers.ofInputStream()).also { answeredHosts += origin }
    }

    private companion object {
        const val USER_AGENT = "Ciacola-font-embedder"
        const val READ_BUFFER_BYTES = 16 * 1024

        /** The scheme, host and port of [uri]: requests with the same origin can share a connection. */
        fun originOf(uri: URI): String = "${uri.scheme}://${uri.host}:${uri.port}"
    }
}

/**
 * The HTTP clients of the app's Google Fonts transports: one for each connect timeout, built the
 * first time it is asked for. Building a JDK HTTP client in a fresh process sets up TLS and a
 * selector thread, which takes tens of milliseconds, so it never happens again for a new transport.
 */
internal object GoogleFontsHttpClients {
    private val clients = ConcurrentHashMap<Duration, HttpClient>()

    fun forConnectTimeout(connectTimeout: Duration): HttpClient = clients.computeIfAbsent(connectTimeout) {
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(it)
            .build()
    }
}

/**
 * Runs [warmUp] the first time [run] is called, and never again. A failure is logged at debug
 * level and not thrown: a warm-up only saves time, so the first real request reports any error.
 * [what] names the downloads in that log line. [run] blocks: call it off the UI thread.
 */
internal class GoogleFontsWarmUp(private val what: String, private val warmUp: () -> Unit) {
    private val done = AtomicBoolean(false)

    fun run() {
        if (!done.compareAndSet(false, true)) return
        runCatching(warmUp).onFailure { logger.debug("Could not prepare {}: {}", what, it.message) }
    }

    private companion object {
        val logger = LoggerFactory.getLogger(GoogleFontsWarmUp::class.java)
    }
}

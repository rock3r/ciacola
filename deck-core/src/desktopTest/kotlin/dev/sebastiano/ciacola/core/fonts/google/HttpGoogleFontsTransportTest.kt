package dev.sebastiano.ciacola.core.fonts.google

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.Authenticator
import java.net.CookieHandler
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The JDK HTTP client of the real transport is built late, once, and shared. No test sends a request. */
class HttpGoogleFontsTransportTest {
    private val pool = Executors.newCachedThreadPool()

    @AfterTest
    fun stopPool() {
        pool.shutdownNow()
    }

    /**
     * An [HttpClient] with no network. A request to a URL in [held] waits until that latch opens;
     * a URL in [failing] throws a connection error. Every other request answers 200, with the
     * stream in [bodies] or else its URL.
     */
    private class FakeHttpClient : HttpClient() {
        val held = ConcurrentHashMap<String, CountDownLatch>()
        val failing: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val bodies = ConcurrentHashMap<String, InputStream>()
        val sent: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

        @Suppress("UNCHECKED_CAST")
        override fun <T> send(request: HttpRequest, handler: HttpResponse.BodyHandler<T>): HttpResponse<T> {
            val url = request.uri().toString()
            sent += url
            held[url]?.await(10, TimeUnit.SECONDS)
            if (url in failing) throw IOException("Connection refused")
            val body = bodies[url] ?: return FakeResponse(request, url.toByteArray()) as HttpResponse<T>
            return FakeResponse(request, ByteArray(BODY_BYTES), body) as HttpResponse<T>
        }

        /** Records a `HEAD` request as `HEAD <url>` and answers it on another thread, after its latch in [held]. */
        override fun <T> sendAsync(request: HttpRequest, handler: HttpResponse.BodyHandler<T>): CompletableFuture<HttpResponse<T>> {
            val url = request.uri().toString()
            sent += "${request.method()} $url"
            return CompletableFuture.supplyAsync {
                held[url]?.await(10, TimeUnit.SECONDS)
                if (url in failing) throw IOException("Connection refused")
                @Suppress("UNCHECKED_CAST")
                FakeResponse(request, ByteArray(0)) as HttpResponse<T>
            }
        }

        override fun <T> sendAsync(
            request: HttpRequest,
            handler: HttpResponse.BodyHandler<T>,
            push: HttpResponse.PushPromiseHandler<T>?,
        ): CompletableFuture<HttpResponse<T>> = throw UnsupportedOperationException()

        override fun cookieHandler(): Optional<CookieHandler> = Optional.empty()
        override fun connectTimeout(): Optional<Duration> = Optional.empty()
        override fun followRedirects(): Redirect = Redirect.NORMAL
        override fun proxy(): Optional<ProxySelector> = Optional.empty()
        override fun sslContext(): SSLContext = SSLContext.getDefault()
        override fun sslParameters(): SSLParameters = SSLParameters()
        override fun authenticator(): Optional<Authenticator> = Optional.empty()
        override fun version(): Version = Version.HTTP_2
        override fun executor(): Optional<Executor> = Optional.empty()
    }

    /** Declares the size of [bytes] and sends [body]. */
    private class FakeResponse(
        private val request: HttpRequest,
        private val bytes: ByteArray,
        private val body: InputStream = ByteArrayInputStream(bytes),
    ) : HttpResponse<InputStream> {
        override fun statusCode() = 200
        override fun request() = request
        override fun previousResponse(): Optional<HttpResponse<InputStream>> = Optional.empty()
        override fun headers(): HttpHeaders = HttpHeaders.of(mapOf("Content-Length" to listOf(bytes.size.toString()))) { _, _ -> true }
        override fun body(): InputStream = body
        override fun sslSession(): Optional<SSLSession> = Optional.empty()
        override fun uri(): URI = request.uri()
        override fun version(): HttpClient.Version = HttpClient.Version.HTTP_2
    }

    /**
     * Sends [BODY_BYTES] zeros, one for each read, and waits [pauseMillis] before each. After
     * [stallAfter] bytes a read blocks until [close] and then throws, as the JDK client's stream does.
     */
    private class SlowBody(private val pauseMillis: Long = 0, private val stallAfter: Int = BODY_BYTES) : InputStream() {
        private val closed = CountDownLatch(1)
        private var sent = 0

        override fun read(): Int = throw UnsupportedOperationException()

        override fun read(target: ByteArray, offset: Int, length: Int): Int {
            if (closed.await(pauseMillis, TimeUnit.MILLISECONDS)) throw IOException("closed")
            if (sent == BODY_BYTES) return -1
            if (sent == stallAfter) {
                closed.await()
                throw IOException("closed")
            }
            target[offset] = 0
            sent++
            return 1
        }

        override fun close() = closed.countDown()
    }

    private fun HttpGoogleFontsTransport.getAsync(url: String): Future<ByteArray> = pool.submit<ByteArray> { get(url, 1024) }

    /** Whether [future] is still waiting after a short while. */
    private fun waits(future: Future<*>): Boolean = try {
        future.get(300, TimeUnit.MILLISECONDS)
        false
    } catch (_: TimeoutException) {
        true
    }

    @Test
    fun `until a host answers, its other requests wait for the first one`() {
        val fake = FakeHttpClient()
        val transport = HttpGoogleFontsTransport(clients = { fake })
        val first = "https://fonts.googleapis.com/css2?family=A"
        val gate = CountDownLatch(1).also { fake.held[first] = it }

        val opening = transport.getAsync(first)
        while (first !in fake.sent) Thread.sleep(5)
        val second = transport.getAsync("https://fonts.googleapis.com/css2?family=B")
        val otherHost = transport.getAsync("https://fonts.gstatic.com/l/font?kit=c")

        assertContentEquals("https://fonts.gstatic.com/l/font?kit=c".toByteArray(), otherHost.get(5, TimeUnit.SECONDS), "Another host does not wait.")
        assertTrue(waits(second), "A second request to a host that has not answered yet waits.")
        assertEquals(listOf(first, "https://fonts.gstatic.com/l/font?kit=c"), fake.sent.toList())

        gate.countDown()
        assertContentEquals(first.toByteArray(), opening.get(5, TimeUnit.SECONDS))
        assertContentEquals("https://fonts.googleapis.com/css2?family=B".toByteArray(), second.get(5, TimeUnit.SECONDS))
    }

    @Test
    fun `after a host has answered, its requests no longer wait for each other`() {
        val fake = FakeHttpClient()
        val transport = HttpGoogleFontsTransport(clients = { fake })
        transport.get("https://fonts.googleapis.com/css2?family=A", 1024)
        val slow = "https://fonts.googleapis.com/css2?family=Slow"
        val gate = CountDownLatch(1).also { fake.held[slow] = it }

        val held = transport.getAsync(slow)
        while (slow !in fake.sent) Thread.sleep(5)
        val next = transport.getAsync("https://fonts.googleapis.com/css2?family=B")

        assertContentEquals("https://fonts.googleapis.com/css2?family=B".toByteArray(), next.get(5, TimeUnit.SECONDS))
        assertFalse(held.isDone)
        gate.countDown()
        held.get(5, TimeUnit.SECONDS)
    }

    @Test
    fun `when the first request fails, the waiting requests are still sent`() {
        val fake = FakeHttpClient()
        val transport = HttpGoogleFontsTransport(clients = { fake })
        val first = "https://fonts.googleapis.com/css2?family=A"
        fake.failing += first
        val gate = CountDownLatch(1).also { fake.held[first] = it }

        val opening = transport.getAsync(first)
        while (first !in fake.sent) Thread.sleep(5)
        val waiting = (1..3).map { transport.getAsync("https://fonts.googleapis.com/css2?family=W$it") }
        assertTrue(waits(waiting.first()))

        gate.countDown()
        val error = assertFailsWith<java.util.concurrent.ExecutionException> { opening.get(5, TimeUnit.SECONDS) }
        assertTrue(error.cause is IOException)
        waiting.forEachIndexed { index, future ->
            assertContentEquals("https://fonts.googleapis.com/css2?family=W${index + 1}".toByteArray(), future.get(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `a download that stops receiving data fails instead of waiting for ever`() {
        val fake = FakeHttpClient()
        val transport = HttpGoogleFontsTransport(stallTimeout = Duration.ofMillis(200), clients = { fake })
        val url = "https://cdn.jsdelivr.net/a.ttf"
        fake.bodies[url] = SlowBody(stallAfter = 2)

        val error = assertFailsWith<ExecutionException> { transport.getAsync(url).get(10, TimeUnit.SECONDS) }

        assertTrue(error.cause is IOException, "The embedder tries the second host after an IOException: ${error.cause}")
        assertTrue("received no data" in error.cause?.message.orEmpty(), error.cause?.message)
    }

    @Test
    fun `a slow download that still moves can take longer than the stall timeout`() {
        val fake = FakeHttpClient()
        val transport = HttpGoogleFontsTransport(stallTimeout = Duration.ofSeconds(2), clients = { fake })
        val url = "https://cdn.jsdelivr.net/a.ttf"
        fake.bodies[url] = SlowBody(pauseMillis = 500)

        assertContentEquals(ByteArray(BODY_BYTES), transport.getAsync(url).get(20, TimeUnit.SECONDS))
    }

    @Test
    fun `creating a transport builds no HTTP client`() {
        val built = AtomicInteger()
        HttpGoogleFontsTransport(clients = { built.incrementAndGet(); HttpClient.newHttpClient() })

        assertEquals(0, built.get(), "A transport made on the UI thread must not build a client there.")
    }

    @Test
    fun `warm up builds the client once, with the transport's connect timeout`() {
        val timeouts = mutableListOf<Duration>()
        val transport = HttpGoogleFontsTransport(
            connectTimeout = Duration.ofSeconds(5),
            clients = { timeout -> synchronized(timeouts) { timeouts += timeout }; HttpClient.newHttpClient() },
        )
        val pool = Executors.newFixedThreadPool(4)
        try {
            val start = CountDownLatch(1)
            repeat(8) { pool.execute { start.await(); transport.warmUp() } }
            start.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        transport.warmUp()

        assertEquals(listOf(Duration.ofSeconds(5)), timeouts, "Concurrent and repeated warm-ups build one client.")
    }

    @Test
    fun `transports with the same connect timeout share one client`() {
        val timeout = Duration.ofMillis(4321)

        assertSame(GoogleFontsHttpClients.forConnectTimeout(timeout), GoogleFontsHttpClients.forConnectTimeout(timeout))
        assertNotSame(GoogleFontsHttpClients.forConnectTimeout(timeout), GoogleFontsHttpClients.forConnectTimeout(timeout.plusMillis(1)))
        assertEquals(timeout, GoogleFontsHttpClients.forConnectTimeout(timeout).connectTimeout().orElseThrow())
        assertEquals(HttpClient.Redirect.NORMAL, GoogleFontsHttpClients.forConnectTimeout(timeout).followRedirects())
    }

    @Test
    fun `a preconnect returns at once and the first request to its host then shares its connection`() {
        val fake = FakeHttpClient()
        val transport = HttpGoogleFontsTransport(clients = { fake })
        val root = "https://fonts.gstatic.com/"
        val gate = CountDownLatch(1).also { fake.held[root] = it }

        transport.preconnect(root)
        val font = transport.getAsync("https://fonts.gstatic.com/l/font?kit=a")

        assertTrue(waits(font), "A request waits for the connection the preconnect is opening.")
        assertEquals(listOf("HEAD $root"), fake.sent.toList())
        gate.countDown()
        assertContentEquals("https://fonts.gstatic.com/l/font?kit=a".toByteArray(), font.get(5, TimeUnit.SECONDS))
    }

    @Test
    fun `a preconnect to a host that answered, or that is being opened, sends nothing`() {
        val fake = FakeHttpClient()
        val transport = HttpGoogleFontsTransport(clients = { fake })
        transport.get("https://fonts.gstatic.com/l/font?kit=a", 1024)

        transport.preconnect("https://fonts.gstatic.com/")
        val root = "https://fonts.googleapis.com/"
        fake.held[root] = CountDownLatch(1)
        transport.preconnect(root)
        transport.preconnect(root)

        assertEquals(listOf("https://fonts.gstatic.com/l/font?kit=a", "HEAD $root"), fake.sent.toList())
        fake.held.getValue(root).countDown()
    }

    @Test
    fun `a failed preconnect is quiet and the waiting request is still sent`() {
        val fake = FakeHttpClient()
        val transport = HttpGoogleFontsTransport(clients = { fake })
        val root = "https://fonts.gstatic.com/"
        fake.failing += root

        transport.preconnect(root)
        transport.preconnect("not a url")

        assertContentEquals("https://fonts.gstatic.com/l/font?kit=a".toByteArray(), transport.get("https://fonts.gstatic.com/l/font?kit=a", 1024))
    }

    private companion object {
        /** The size of a [SlowBody]. */
        const val BODY_BYTES = 5
    }
}

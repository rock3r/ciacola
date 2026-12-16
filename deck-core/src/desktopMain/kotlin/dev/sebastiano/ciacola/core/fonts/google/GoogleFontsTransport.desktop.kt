package dev.sebastiano.ciacola.core.fonts.google

import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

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
}

/** An HTTP response with a status other than 200. */
class GoogleFontsHttpStatusException(val url: String, val status: Int) : IOException("HTTP $status for $url")

/**
 * The real [GoogleFontsTransport]: HTTPS with the JDK HTTP client, no API key, and a generic user
 * agent. It sends nothing but the URL. It does not retry: the embedder tries a second host instead.
 */
class HttpGoogleFontsTransport(
    private val connectTimeout: Duration = Duration.ofSeconds(20),
    private val requestTimeout: Duration = Duration.ofMinutes(3),
) : GoogleFontsTransport {
    private val client: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(connectTimeout)
        .build()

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
            client.send(request, HttpResponse.BodyHandlers.ofInputStream())
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("The download of $url was interrupted.", interrupted)
        }
        response.body().use { body ->
            if (response.statusCode() != 200) throw GoogleFontsHttpStatusException(url, response.statusCode())
            val declared = response.headers().firstValueAsLong("Content-Length").orElse(-1L)
            if (declared > maxBytes) throw IOException("$url is $declared bytes, more than the limit of $maxBytes.")
            val bytes = body.readNBytes((maxBytes + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            if (bytes.size > maxBytes) throw IOException("$url is more than the limit of $maxBytes bytes.")
            if (declared >= 0 && bytes.size.toLong() != declared) {
                throw IOException("The download of $url stopped after ${bytes.size} of $declared bytes.")
            }
            return bytes
        }
    }

    private companion object {
        const val USER_AGENT = "Ciacola-font-embedder"
    }
}

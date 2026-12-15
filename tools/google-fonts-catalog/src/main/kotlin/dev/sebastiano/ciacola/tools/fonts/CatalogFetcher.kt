package dev.sebastiano.ciacola.tools.fonts

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** Downloads one URL. Throws [IOException] when the download fails. Tests replace it with a fake. */
fun interface CatalogFetcher {
    fun get(url: String): ByteArray
}

/**
 * Fetches over HTTPS with a generic user agent, retrying network errors, HTTP 429, and server
 * errors with exponential back-off. Other HTTP errors fail at once.
 */
class HttpCatalogFetcher(private val maxAttempts: Int = 4) : CatalogFetcher {
    private val client: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(30))
        .build()

    override fun get(url: String): ByteArray {
        var lastError: IOException? = null
        for (attempt in 0 until maxAttempts) {
            if (attempt > 0) Thread.sleep(1_000L shl (attempt - 1))
            val response = try {
                val request = HttpRequest.newBuilder(URI(url))
                    .timeout(Duration.ofMinutes(3))
                    .header("User-Agent", "font-catalog-generator")
                    .GET()
                    .build()
                client.send(request, HttpResponse.BodyHandlers.ofByteArray())
            } catch (error: IOException) {
                lastError = error
                continue
            }
            val status = response.statusCode()
            when {
                status == 200 -> return response.body()
                status == 429 || status >= 500 -> lastError = IOException("HTTP $status for $url")
                else -> throw IOException("HTTP $status for $url")
            }
        }
        throw IOException("Giving up on $url after $maxAttempts attempts", lastError)
    }
}

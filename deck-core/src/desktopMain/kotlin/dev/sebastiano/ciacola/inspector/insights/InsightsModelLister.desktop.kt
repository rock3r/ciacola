package dev.sebastiano.ciacola.inspector.insights

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Status code and body text of one HTTP response. */
data class InsightsHttpTextResponse(val status: Int, val body: String)

/** Sends the `GET` request that lists models. Tests replace it with a fake. */
fun interface InsightsModelListTransport {
    suspend fun get(url: String, bearerToken: String?, timeoutMs: Long): InsightsHttpTextResponse
}

/**
 * Asks the configured provider which models it offers, so Studio can suggest model names.
 *
 * Listing is best effort: [listModels] returns `null` when the provider has no listing endpoint,
 * the credentials do not resolve, or the request fails. Callers then keep a plain text field.
 * The API key is only sent as a bearer header and is never logged.
 */
class InsightsModelLister(
    private val credentialResolver: InsightsCredentialResolver = InsightsCredentialResolver(),
    private val transport: InsightsModelListTransport = KtorModelListTransport(),
    private val timeoutMs: Long = DEFAULT_MODEL_LIST_TIMEOUT_MS,
) : AutoCloseable {

    suspend fun listModels(config: InsightsConfig): List<String>? {
        val normalized = config.normalized()
        val url = modelListUrlFor(normalized) ?: return null
        // Resolving an `op://` or `!command` reference runs a blocking process.
        val credential = withContext(Dispatchers.IO) { credentialResolver.resolve(normalized) }
        val token = when (credential) {
            is CredentialResolution.BearerToken -> credential.token
            CredentialResolution.Keyless -> null
            is CredentialResolution.MissingOrInvalid,
            is CredentialResolution.Deferred,
            -> return null
        }
        val response = try {
            transport.get(url, token, timeoutMs)
        } catch (ex: CancellationException) {
            throw ex
        } catch (_: Exception) {
            return null
        }
        if (response.status !in 200..299) return null
        return parseModelList(response.body, normalized.provider).takeIf { it.isNotEmpty() }
    }

    override fun close() {
        (transport as? AutoCloseable)?.close()
    }

    companion object {
        const val DEFAULT_MODEL_LIST_TIMEOUT_MS: Long = 5_000L

        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Returns the model list URL for [config], or `null` when the provider has no known one.
         *
         * - `/v1/systemone` servers (local, TypeSafe Jev, custom): the OpenAI-compatible
         *   `GET {base}/models` next to `systemone`, for example `https://host/v1/models`.
         * - Cloudflare Workers AI: `GET …/accounts/{id}/ai/models/search?search=clef`.
         */
        fun modelListUrlFor(config: InsightsConfig): String? {
            val endpoint = runCatching { config.resolvedEndpointUrl() }.getOrNull() ?: return null
            val uri = runCatching { URI(endpoint) }.getOrNull() ?: return null
            val path = uri.rawPath.orEmpty().trimEnd('/')
            val listPath = when (config.provider) {
                InsightsProviderKind.CloudflareWorkersAi -> {
                    val aiIndex = path.indexOf("/ai/run")
                    if (aiIndex < 0) return null
                    path.substring(0, aiIndex) + "/ai/models/search"
                }
                InsightsProviderKind.Local,
                InsightsProviderKind.TypeSafeJev,
                InsightsProviderKind.Custom,
                -> {
                    if (!path.endsWith("/systemone")) return null
                    path.removeSuffix("/systemone") + "/models"
                }
            }
            val query = if (config.provider == InsightsProviderKind.CloudflareWorkersAi) "?search=clef" else ""
            return "${uri.scheme}://${uri.rawAuthority}$listPath$query"
        }

        /**
         * Reads model names from the common list shapes: OpenAI `{"data":[{"id":…}]}`, Ollama-style
         * `{"models":[{"name":…}]}`, Cloudflare `{"result":[{"name":…}]}`, or a plain array.
         * Returns names sorted case-insensitively without duplicates; unknown shapes give an
         * empty list.
         *
         * For [InsightsProviderKind.CloudflareWorkersAi], only `name` is used: Cloudflare's `id` is
         * an internal UUID, while `name` (`@cf/…`) is what inference calls need. For other
         * providers, `id` comes first because OpenAI-style lists put the callable name there.
         */
        fun parseModelList(body: String, provider: InsightsProviderKind? = null): List<String> {
            val root = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return emptyList()
            val array = when (root) {
                is JsonArray -> root
                is JsonObject -> (root["data"] ?: root["models"] ?: root["result"]) as? JsonArray
                else -> null
            } ?: return emptyList()
            val nameKeys = if (provider == InsightsProviderKind.CloudflareWorkersAi) {
                listOf("name")
            } else {
                listOf("id", "name", "model")
            }
            return array.mapNotNull { modelName(it, nameKeys) }
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sortedWith(String.CASE_INSENSITIVE_ORDER)
        }

        private fun modelName(element: JsonElement, nameKeys: List<String>): String? = when (element) {
            is JsonPrimitive -> element.contentOrNull?.takeIf { element.isString }
            is JsonObject -> nameKeys.firstNotNullOfOrNull { key ->
                (element[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            }
            else -> null
        }
    }
}

/** Default [InsightsModelListTransport], backed by a lazily created OkHttp client. */
class KtorModelListTransport : InsightsModelListTransport, AutoCloseable {
    private val lazyClient: Lazy<HttpClient> = lazy { HttpClient(OkHttp) { install(HttpTimeout) } }
    private val client: HttpClient by lazyClient

    override suspend fun get(url: String, bearerToken: String?, timeoutMs: Long): InsightsHttpTextResponse {
        val response = client.get(url) {
            header(HttpHeaders.Accept, ContentType.Application.Json.toString())
            if (bearerToken != null) header(HttpHeaders.Authorization, "Bearer $bearerToken")
            timeout {
                requestTimeoutMillis = timeoutMs
                connectTimeoutMillis = timeoutMs
                socketTimeoutMillis = timeoutMs
            }
        }
        return InsightsHttpTextResponse(response.status.value, response.bodyAsText())
    }

    override fun close() {
        // Only close a client that was created; touching `client` would create one.
        if (lazyClient.isInitialized()) client.close()
    }
}

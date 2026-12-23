package dev.sebastiano.ciacola.inspector.insights

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Ktor client for `/v1/systemone` decision models supporting local loopback servers (`clef-flash`,
 * Ollama, MLX, `laya-serve`), TypeSafe Jev, Cloudflare Workers AI, and custom endpoints.
 */
class SystemOneClient private constructor(
    private val httpClient: HttpClient,
    private val ownsClient: Boolean,
    private val credentialResolver: InsightsCredentialResolver,
    private val logger: InsightsLogger?,
    private val defaultTimeoutMs: Long,
) : SystemOneDecisionClient {

    constructor(
        credentialResolver: InsightsCredentialResolver = InsightsCredentialResolver(),
        logger: InsightsLogger? = null,
        defaultTimeoutMs: Long = DEFAULT_INSIGHTS_TIMEOUT_MS,
    ) : this(
        httpClient = createDefaultHttpClient(defaultTimeoutMs),
        ownsClient = true,
        credentialResolver = credentialResolver,
        logger = logger,
        defaultTimeoutMs = defaultTimeoutMs,
    )

    internal constructor(
        engine: HttpClientEngine,
        credentialResolver: InsightsCredentialResolver = InsightsCredentialResolver(),
        logger: InsightsLogger? = null,
        defaultTimeoutMs: Long = DEFAULT_INSIGHTS_TIMEOUT_MS,
    ) : this(
        httpClient = createHttpClient(engine, defaultTimeoutMs),
        ownsClient = true,
        credentialResolver = credentialResolver,
        logger = logger,
        defaultTimeoutMs = defaultTimeoutMs,
    )

    override suspend fun ask(
        config: InsightsConfig,
        request: SystemOneRequest,
    ): SystemOneResponse {
        currentCoroutineContext().ensureActive()
        val normalizedConfig = config.normalized()
        val endpointUrl = try {
            normalizedConfig.resolvedEndpointUrl()
        } catch (err: IllegalArgumentException) {
            throw SystemOneConfigurationException(err.message ?: "Invalid endpoint URL.", err)
        }
        val credential = credentialResolver.resolve(normalizedConfig)
        if (credential is CredentialResolution.MissingOrInvalid) {
            throw SystemOneCredentialException(credential.message)
        }
        if (credential is CredentialResolution.Deferred) {
            throw SystemOneCredentialDeferredException(credential.message)
        }

        val effectiveModel = request.model?.trim()?.takeIf { it.isNotEmpty() }
            ?: normalizedConfig.resolvedRequestModel()
        val wireRequest = request.copy(model = effectiveModel)
        val timeoutMs = normalizedConfig.requestTimeoutMs.coerceAtLeast(500L)

        val response = try {
            httpClient.post(endpointUrl) {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                if (credential is CredentialResolution.BearerToken) {
                    header(HttpHeaders.Authorization, "Bearer ${credential.token}")
                }
                timeout {
                    requestTimeoutMillis = timeoutMs
                    connectTimeoutMillis = minOf(timeoutMs, DEFAULT_CONNECT_TIMEOUT_MS)
                    socketTimeoutMillis = timeoutMs
                }
                setBody(wireRequest)
            }
        } catch (ex: HttpRequestTimeoutException) {
            val msg = "SystemOne request to $endpointUrl timed out after ${timeoutMs}ms"
            logger?.warn(msg)
            throw SystemOneTimeoutException(msg, ex)
        } catch (ex: ConnectTimeoutException) {
            val msg = "SystemOne connection to $endpointUrl timed out"
            logger?.warn(msg)
            throw SystemOneTimeoutException(msg, ex)
        } catch (ex: SocketTimeoutException) {
            val msg = "SystemOne socket timed out talking to $endpointUrl after ${timeoutMs}ms"
            logger?.warn(msg)
            throw SystemOneTimeoutException(msg, ex)
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            currentCoroutineContext().ensureActive()
            val msg = "SystemOne request to $endpointUrl failed: ${ex.message ?: ex::class.simpleName}"
            logger?.warn(msg)
            throw SystemOneProtocolException(msg, ex)
        }

        currentCoroutineContext().ensureActive()
        val rawBody = try {
            response.bodyAsText()
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            val msg = "Failed reading SystemOne response body from $endpointUrl: ${ex.message ?: ex::class.simpleName}"
            logger?.warn(msg)
            throw SystemOneProtocolException(msg, ex)
        }

        if (!response.status.isSuccess()) {
            val detail = extractErrorMessage(rawBody)
            val outcome = "SystemOne HTTP ${response.status.value} from $endpointUrl"
            val msg = outcome + if (detail != null) ": $detail" else ""
            // Not the detail: a server can quote the request in it, and the request holds slide text.
            logger?.warn(outcome)
            throw SystemOneHttpException(response.status.value, msg)
        }

        return decodeResponse(
            rawBody = rawBody,
            provider = normalizedConfig.provider,
            expectedQuestionIds = wireRequest.questions.keys,
        )
    }

    override suspend fun askAveraged(
        config: InsightsConfig,
        state: JsonElement,
        questionId: String,
        question: SystemOneQuestion,
        samples: Int,
    ): AveragedAnswer {
        require(samples in 1..16) { "Sample count must be in 1..16, got $samples." }
        val request = SystemOneRequest(
            model = config.resolvedRequestModel(),
            state = state,
            questions = mapOf(questionId to question),
        )
        val responses = ArrayList<SystemOneResponse>(samples)
        for (i in 0 until samples) {
            currentCoroutineContext().ensureActive()
            responses += ask(config, request)
        }
        return averageAnswers(questionId, question, responses)
    }

    override fun close() {
        if (ownsClient) {
            httpClient.close()
        }
    }

    companion object {
        private const val DEFAULT_CONNECT_TIMEOUT_MS: Long = 5_000L

        @OptIn(ExperimentalSerializationApi::class)
        internal val wireJson: Json = Json {
            ignoreUnknownKeys = true
            isLenient = false
            encodeDefaults = false
            explicitNulls = false
        }

        private fun createDefaultHttpClient(defaultTimeoutMs: Long): HttpClient {
            val bounded = defaultTimeoutMs.coerceAtLeast(500L)
            return HttpClient(OkHttp) {
                engine {
                    config {
                        connectTimeout(minOf(bounded, DEFAULT_CONNECT_TIMEOUT_MS), TimeUnit.MILLISECONDS)
                        readTimeout(bounded, TimeUnit.MILLISECONDS)
                        writeTimeout(bounded, TimeUnit.MILLISECONDS)
                        // Leave OkHttp callTimeout unbounded so per-request Ktor HttpTimeout
                        // deadlines (which can exceed defaultTimeoutMs) govern completion.
                        callTimeout(0L, TimeUnit.MILLISECONDS)
                    }
                }
                configureCommonClient(bounded)
            }
        }

        private fun createHttpClient(engine: HttpClientEngine, defaultTimeoutMs: Long): HttpClient =
            HttpClient(engine) {
                configureCommonClient(defaultTimeoutMs.coerceAtLeast(500L))
            }

        private fun io.ktor.client.HttpClientConfig<*>.configureCommonClient(defaultTimeoutMs: Long) {
            install(ContentNegotiation) {
                json(wireJson)
            }
            install(HttpTimeout) {
                requestTimeoutMillis = defaultTimeoutMs
                connectTimeoutMillis = minOf(defaultTimeoutMs, DEFAULT_CONNECT_TIMEOUT_MS)
                socketTimeoutMillis = defaultTimeoutMs
            }
        }

        /**
         * Parses a `/v1/systemone` payload, transparently unwrapping Cloudflare Workers AI's
         * `{ "result": { "answers": ... }, "success": true, "errors": [] }` envelope when present.
         */
        internal fun decodeResponse(
            rawBody: String,
            provider: InsightsProviderKind,
            expectedQuestionIds: Set<String> = emptySet(),
        ): SystemOneResponse {
            if (rawBody.isBlank()) {
                throw SystemOneProtocolException("SystemOne response body was empty.")
            }
            val parsed = try {
                wireJson.parseToJsonElement(rawBody)
            } catch (ex: Exception) {
                throw SystemOneProtocolException(
                    "Malformed SystemOne JSON response: ${ex.message ?: ex::class.simpleName}",
                    ex,
                )
            }
            val rootObj = parsed as? JsonObject
                ?: throw SystemOneProtocolException("SystemOne response root must be a JSON object.")

            val isCloudflareEnvelope = shouldUnwrapCloudflareEnvelope(provider, rootObj)
            val payloadObj: JsonObject = if (isCloudflareEnvelope) {
                unwrapCloudflareEnvelope(rootObj)
            } else {
                rootObj
            }

            val decoded = try {
                wireJson.decodeFromJsonElement(SystemOneResponse.serializer(), payloadObj)
            } catch (ex: SerializationException) {
                throw SystemOneProtocolException(
                    "Invalid SystemOne response schema: ${ex.message ?: ex::class.simpleName}",
                    ex,
                )
            } catch (ex: IllegalArgumentException) {
                throw SystemOneProtocolException(
                    "Invalid SystemOne response schema: ${ex.message ?: ex::class.simpleName}",
                    ex,
                )
            }

            for (qid in expectedQuestionIds) {
                if (qid !in decoded.answers) {
                    throw SystemOneProtocolException("SystemOne response omitted answer for question '$qid'.")
                }
            }
            return decoded
        }

        private fun shouldUnwrapCloudflareEnvelope(
            provider: InsightsProviderKind,
            rootObj: JsonObject,
        ): Boolean {
            if (provider == InsightsProviderKind.CloudflareWorkersAi) {
                return "result" in rootObj || "success" in rootObj
            }
            return rootObj["answers"] == null && rootObj["result"] is JsonObject
        }

        private fun unwrapCloudflareEnvelope(rootObj: JsonObject): JsonObject {
            val success = (rootObj["success"] as? JsonPrimitive)?.booleanOrNull
            val errors = rootObj["errors"] as? JsonArray
            if (success == false || (errors != null && errors.isNotEmpty())) {
                val errorSummary = errors?.let(::summarizeCloudflareErrors) ?: "Cloudflare API reported failure."
                throw SystemOneProtocolException("Cloudflare Workers AI error: $errorSummary")
            }
            val resultElement = rootObj["result"]
            if (resultElement == null || resultElement is JsonNull) {
                throw SystemOneProtocolException("Cloudflare Workers AI response did not include a 'result' object.")
            }
            return resultElement as? JsonObject
                ?: throw SystemOneProtocolException("Cloudflare Workers AI 'result' field must be a JSON object.")
        }

        private fun summarizeCloudflareErrors(errors: JsonArray): String {
            val parts = errors.mapNotNull { el ->
                when (el) {
                    is JsonObject -> (el["message"] as? JsonPrimitive)?.contentOrNull
                        ?: (el["error"] as? JsonPrimitive)?.contentOrNull
                    is JsonPrimitive -> el.contentOrNull
                    else -> null
                }?.trim()?.takeIf { it.isNotEmpty() }
            }
            return if (parts.isEmpty()) "Cloudflare request failed." else parts.joinToString("; ").take(240)
        }

        private fun extractErrorMessage(rawBody: String): String? {
            if (rawBody.isBlank()) return null
            val parsed = runCatching { wireJson.parseToJsonElement(rawBody) }.getOrNull()
            val obj = parsed as? JsonObject ?: return rawBody.trim().take(200)
            (obj["error"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it.take(200) }
            (obj["detail"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it.take(200) }
            (obj["message"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it.take(200) }
            (obj["errors"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.let {
                return summarizeCloudflareErrors(it)
            }
            return rawBody.trim().take(200)
        }

        internal fun averageAnswers(
            questionId: String,
            question: SystemOneQuestion,
            responses: List<SystemOneResponse>,
        ): AveragedAnswer {
            require(responses.isNotEmpty()) { "Cannot average zero SystemOne responses." }
            val reportedModels = responses.mapNotNull { it.model?.trim()?.takeIf { m -> m.isNotEmpty() } }.distinct()
            val totalInputTokens = responses.sumOf { it.usage?.inputTokens ?: 0 }
            val answers = responses.map { response ->
                response.answers[questionId]
                    ?: throw SystemOneProtocolException("Missing answer for '$questionId'.")
            }

            return when (question) {
                is SystemOneQuestion.Noul -> {
                    val values = answers.map { ans ->
                        val noul = ans as? SystemOneAnswer.Noul
                            ?: throw SystemOneProtocolException(
                                "Expected 'noul' answer for '$questionId', got ${ans::class.simpleName}.",
                            )
                        val p = noul.noul
                        if (!p.isFinite() || p < -1e-6 || p > 1.0 + 1e-6) {
                            throw SystemOneProtocolException("Out-of-range noul probability $p for '$questionId'.")
                        }
                        p.coerceIn(0.0, 1.0)
                    }
                    AveragedAnswer.Noul(
                        questionId = questionId,
                        probability = values.average(),
                        samples = values,
                        reportedModels = reportedModels,
                        totalInputTokens = totalInputTokens,
                    )
                }

                is SystemOneQuestion.Choice -> {
                    val choiceAnswers = answers.map { ans ->
                        ans as? SystemOneAnswer.Choice
                            ?: throw SystemOneProtocolException(
                                "Expected 'choice' answer for '$questionId', got ${ans::class.simpleName}.",
                            )
                    }
                    val allKeys = linkedSetOf<String>()
                    choiceAnswers.forEach { allKeys.addAll(it.probabilities.keys) }
                    val averagedProbs = if (allKeys.isNotEmpty()) {
                        allKeys.associateWith { key ->
                            choiceAnswers.map { it.probabilities[key] ?: 0.0 }.average()
                        }
                    } else {
                        emptyMap()
                    }
                    val winningChoice = averagedProbs.maxByOrNull { it.value }?.key
                        ?: choiceAnswers.groupingBy { it.choice }.eachCount().maxByOrNull { it.value }?.key
                        ?: choiceAnswers.first().choice
                    val confidences = choiceAnswers.mapNotNull { it.confidence }
                    AveragedAnswer.Choice(
                        questionId = questionId,
                        choice = winningChoice,
                        probabilities = averagedProbs,
                        confidence = confidences.takeIf { it.isNotEmpty() }?.average(),
                        sampleCount = choiceAnswers.size,
                        reportedModels = reportedModels,
                        totalInputTokens = totalInputTokens,
                    )
                }

                is SystemOneQuestion.Score -> {
                    val scoreAnswers = answers.map { ans ->
                        ans as? SystemOneAnswer.Score
                            ?: throw SystemOneProtocolException(
                                "Expected 'score' answer for '$questionId', got ${ans::class.simpleName}.",
                            )
                    }
                    val allLevels = linkedSetOf<String>()
                    scoreAnswers.forEach { allLevels.addAll(it.probabilities.keys) }
                    val averagedProbs = allLevels.associateWith { level ->
                        scoreAnswers.map { it.probabilities[level] ?: 0.0 }.average()
                    }
                    val confidences = scoreAnswers.mapNotNull { it.confidence }
                    AveragedAnswer.Score(
                        questionId = questionId,
                        score = scoreAnswers.map { it.score }.average(),
                        probabilities = averagedProbs,
                        confidence = confidences.takeIf { it.isNotEmpty() }?.average(),
                        sampleCount = scoreAnswers.size,
                        reportedModels = reportedModels,
                        totalInputTokens = totalInputTokens,
                    )
                }
            }
        }
    }
}

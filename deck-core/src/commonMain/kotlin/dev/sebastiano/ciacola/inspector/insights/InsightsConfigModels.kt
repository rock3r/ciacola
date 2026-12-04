package dev.sebastiano.ciacola.inspector.insights

import androidx.compose.runtime.Immutable
import java.net.URI
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Current supported `insights.json` schema format version. */
const val CURRENT_INSIGHTS_CONFIG_FORMAT_VERSION: Int = 1

const val INSIGHTS_CONFIG_FILE_NAME: String = "insights.json"
const val INSIGHTS_LOG_FILE_NAME: String = "insights.log"
const val INSIGHTS_VERDICT_CACHE_DIR_NAME: String = "insights-verdicts"

const val DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT: String = "http://localhost:11434/v1/systemone"
const val DEFAULT_TYPESAFE_JEV_ENDPOINT: String = "https://api.typesafe.ai/v1/systemone"
/**
 * Default Cloudflare Workers AI decision model. Measured against Ciacola's calibration battery,
 * `clef-flash` (9B) swung between 83% and 93% across identical runs and `clef-omni` missed the
 * fail-recall gate, while the 27B `clef` scored 100% with no abstains, so the default is `clef`.
 */
const val DEFAULT_CLOUDFLARE_CLEF_MODEL: String = "@cf/cloudflare/clef"

/** Short `"model"` selector sent in the request body for [DEFAULT_CLOUDFLARE_CLEF_MODEL]. */
const val DEFAULT_CLOUDFLARE_CLEF_SELECTOR: String = "clef"

const val DEFAULT_INSIGHTS_SAMPLES: Int = 3
const val DEFAULT_INSIGHTS_TIMEOUT_MS: Long = 15_000L
const val DEFAULT_ABSTAIN_LOW: Double = 0.30
const val DEFAULT_ABSTAIN_HIGH: Double = 0.70
const val DEFAULT_CALIBRATION_MIN_ACCURACY: Double = 0.90
const val DEFAULT_CALIBRATION_MIN_SIDE_ACCURACY: Double = 0.80

/**
 * Inspection scope level controlled by Studio's Hector button and CLI flags.
 */
@Serializable
enum class InsightsLevel {
    @SerialName("off")
    Off,

    @SerialName("structure")
    Structure,

    @SerialName("all")
    All,
}

/**
 * Supported `/v1/systemone` inference providers.
 */
@Serializable
enum class InsightsProviderKind(
    val displayName: String,
    val defaultEndpoint: String,
    val defaultModel: String,
) {
    @SerialName("local")
    Local(
        displayName = "Local server",
        defaultEndpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
        defaultModel = "clef-flash",
    ),

    @SerialName("typesafe")
    TypeSafeJev(
        displayName = "TypeSafe Jev",
        defaultEndpoint = DEFAULT_TYPESAFE_JEV_ENDPOINT,
        defaultModel = "",
    ),

    @SerialName("cloudflare")
    CloudflareWorkersAi(
        displayName = "Cloudflare Workers AI",
        defaultEndpoint = "",
        defaultModel = DEFAULT_CLOUDFLARE_CLEF_MODEL,
    ),

    @SerialName("custom")
    Custom(
        displayName = "Custom endpoint",
        defaultEndpoint = "",
        defaultModel = "",
    ),
}

/**
 * App-scoped Insights settings persisted in `CiacolaAppPaths.configDir/insights.json`.
 *
 * [apiKey] may hold a credential reference (`op://...`, file path, `!command`, `$ENV_VAR`,
 * `env:ENV_VAR`) or blank/null for loopback keyless servers and environment-variable fallback.
 */
@OptIn(ExperimentalSerializationApi::class)
@Immutable
@Serializable
data class InsightsConfig(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val format: Int = CURRENT_INSIGHTS_CONFIG_FORMAT_VERSION,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val level: InsightsLevel = InsightsLevel.Off,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val provider: InsightsProviderKind = InsightsProviderKind.Local,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val endpoint: String = provider.defaultEndpoint,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val model: String = provider.defaultModel,
    val apiKey: String? = null,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val samples: Int = DEFAULT_INSIGHTS_SAMPLES,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val requestTimeoutMs: Long = DEFAULT_INSIGHTS_TIMEOUT_MS,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val abstainLow: Double = DEFAULT_ABSTAIN_LOW,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val abstainHigh: Double = DEFAULT_ABSTAIN_HIGH,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val calibrationMinAccuracy: Double = DEFAULT_CALIBRATION_MIN_ACCURACY,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val backendConfigured: Boolean = false,
) {
    /**
     * Returns a sanitized copy with normalized numeric bounds. Text fields are cleaned with
     * [normalizeInsightsFieldInput], so pasted quotes and backticks around a value are removed.
     */
    fun normalized(): InsightsConfig {
        val cleanEndpoint = normalizeInsightsFieldInput(endpoint).ifEmpty { provider.defaultEndpoint }
        val cleanModel = normalizeInsightsFieldInput(model)
        val cleanApiKey = apiKey?.let(::normalizeInsightsFieldInput)?.takeIf { it.isNotEmpty() }
        val cleanSamples = samples.coerceIn(1, 16)
        val cleanTimeout = requestTimeoutMs.coerceIn(500L, 120_000L)
        val cleanLow = abstainLow.takeIf { it.isFinite() }?.coerceIn(0.0, 0.49) ?: DEFAULT_ABSTAIN_LOW
        val cleanHigh = abstainHigh.takeIf { it.isFinite() }?.coerceIn(0.51, 1.0) ?: DEFAULT_ABSTAIN_HIGH
        val cleanFloor = calibrationMinAccuracy.takeIf { it.isFinite() }?.coerceIn(0.5, 1.0)
            ?: DEFAULT_CALIBRATION_MIN_ACCURACY
        return InsightsConfig(
            format = CURRENT_INSIGHTS_CONFIG_FORMAT_VERSION,
            level = level,
            provider = provider,
            endpoint = cleanEndpoint,
            model = cleanModel,
            apiKey = cleanApiKey,
            samples = cleanSamples,
            requestTimeoutMs = cleanTimeout,
            abstainLow = cleanLow,
            abstainHigh = cleanHigh,
            calibrationMinAccuracy = cleanFloor,
            backendConfigured = backendConfigured ||
                provider != InsightsProviderKind.Local ||
                cleanEndpoint != provider.defaultEndpoint ||
                cleanModel != provider.defaultModel ||
                cleanApiKey != null,
        )
    }

    /**
     * `true` when this configuration either carries non-default backend fields or was explicitly
     * confirmed/saved by the user (e.g. selecting/testing a keyless local default server).
     */
    fun hasExplicitBackendConfiguration(): Boolean =
        backendConfigured ||
            provider != InsightsProviderKind.Local ||
            endpoint.trim().ifEmpty { provider.defaultEndpoint } != InsightsProviderKind.Local.defaultEndpoint ||
            model.trim() != InsightsProviderKind.Local.defaultModel ||
            !apiKey.isNullOrBlank()

    /** Resolves the effective request URL for [provider], appending `/v1/systemone` when omitted. */
    fun resolvedEndpointUrl(): String = normalizeEndpointUrl(provider, endpoint, model)

    /** Resolves the effective `model` string sent in the JSON body, or `null` when omitted. */
    fun resolvedRequestModel(): String? = resolveRequestModel(provider, model)

    /** Stable provider-, endpoint-, and model-scoped key used for verdict caching and calibration tracking. */
    fun effectiveModelCacheKey(): String {
        val modelIdentity = resolvedRequestModel()
            ?: model.trim().takeIf { it.isNotEmpty() }
            ?: "<default>"
        return "${provider.name.lowercase()}|${resolvedEndpointUrl()}|$modelIdentity"
    }

    /** Returns `true` when [endpoint] (or provider default) parses as a valid HTTP(S) URL. */
    fun hasValidEndpoint(): Boolean = runCatching { resolvedEndpointUrl() }.isSuccess

    /** Redacts [apiKey] so accidental stringification never leaks credentials into logs. */
    override fun toString(): String =
        "InsightsConfig(format=$format, level=$level, provider=$provider, " +
            "endpoint='$endpoint', model='$model', " +
            "apiKey=${if (apiKey.isNullOrBlank()) "<none>" else "<redacted>"}, " +
            "samples=$samples, requestTimeoutMs=$requestTimeoutMs, " +
            "abstainLow=$abstainLow, abstainHigh=$abstainHigh, " +
            "calibrationMinAccuracy=$calibrationMinAccuracy)"

    companion object {
        val Default: InsightsConfig = InsightsConfig()

        /**
         * Normalizes [rawEndpoint] for [provider], ensuring HTTP/HTTPS scheme and appending the
         * expected path suffix when callers supply a bare host or Cloudflare `/ai/run` prefix,
         * while preserving any pre-encoded path or query escape sequences without double-encoding.
         */
        fun normalizeEndpointUrl(
            provider: InsightsProviderKind,
            rawEndpoint: String,
            model: String = "",
        ): String {
            val candidate = normalizeInsightsFieldInput(rawEndpoint).ifEmpty { provider.defaultEndpoint }
            require(candidate.isNotEmpty()) {
                "No endpoint configured for ${provider.displayName}."
            }
            val uri = runCatching { URI(candidate) }.getOrElse { err ->
                throw IllegalArgumentException("Invalid SystemOne endpoint URL '$candidate': ${err.message}", err)
            }
            val scheme = uri.scheme?.lowercase()
            require(scheme == "http" || scheme == "https") {
                "SystemOne endpoint must use http or https scheme, got '${uri.scheme ?: "<none>"}'."
            }
            require(!uri.host.isNullOrBlank()) {
                "SystemOne endpoint URL '$candidate' is missing a host."
            }

            val rawPath = uri.rawPath.orEmpty()
            val normalizedPath = when (provider) {
                InsightsProviderKind.CloudflareWorkersAi -> {
                    val trimmedPath = rawPath.trimEnd('/')
                    when {
                        trimmedPath.endsWith("/ai/run") -> {
                            val cfModelPath = resolveCloudflareUrlModelPath(model)
                            "$trimmedPath/$cfModelPath"
                        }
                        trimmedPath.isEmpty() -> "/client/v4/ai/run/${resolveCloudflareUrlModelPath(model)}"
                        else -> rawPath
                    }
                }
                InsightsProviderKind.Local,
                InsightsProviderKind.TypeSafeJev,
                InsightsProviderKind.Custom,
                -> when {
                    rawPath.isEmpty() || rawPath == "/" -> "/v1/systemone"
                    rawPath.trimEnd('/') == "/v1" -> "/v1/systemone"
                    else -> rawPath
                }
            }

            val authority = uri.rawAuthority?.takeIf { it.isNotEmpty() }
                ?: error("SystemOne endpoint URL '$candidate' is missing authority.")
            val rebuilt = buildString {
                append(scheme)
                append("://")
                append(authority)
                append(normalizedPath)
                uri.rawQuery?.let { query ->
                    append('?')
                    append(query)
                }
            }
            return URI(rebuilt).toASCIIString()
        }

        /**
         * Resolves the JSON `"model"` field sent in the `/v1/systemone` request body.
         *
         * Cloudflare Workers AI REST endpoints require the short model selector (`"clef"`,
         * `"clef-flash"` or `"clef-omni"`) inside the JSON body even when the URL includes the full
         * `@cf/cloudflare/<model>` path.
         */
        fun resolveRequestModel(provider: InsightsProviderKind, rawModel: String): String? {
            val trimmed = normalizeInsightsFieldInput(rawModel)
            return when (provider) {
                InsightsProviderKind.CloudflareWorkersAi -> when {
                    trimmed.isEmpty() -> DEFAULT_CLOUDFLARE_CLEF_SELECTOR
                    trimmed.startsWith("@cf/cloudflare/") -> trimmed.removePrefix("@cf/cloudflare/")
                    trimmed.startsWith("cloudflare/") -> trimmed.removePrefix("cloudflare/")
                    else -> trimmed
                }
                InsightsProviderKind.Local,
                InsightsProviderKind.TypeSafeJev,
                InsightsProviderKind.Custom,
                -> trimmed.takeIf { it.isNotEmpty() }
            }
        }

        /**
         * Returns `true` when [endpointUrl] targets a loopback host (`localhost`, `127.0.0.1`/loopback
         * IPv4 block, or `::1` / `0:0:0:0:0:0:0:1`) without performing blocking DNS lookups.
         */
        fun isLoopbackEndpoint(endpointUrl: String): Boolean {
            val uri = runCatching { URI(endpointUrl.trim()) }.getOrNull() ?: return false
            val host = uri.host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return false
            if (host == "localhost" || host == "localhost.localdomain" || host == "::1" || host == "0:0:0:0:0:0:0:1") {
                return true
            }
            return isLoopbackIpv4(host)
        }

        private fun resolveCloudflareUrlModelPath(rawModel: String): String {
            val clean = rawModel.trim()
            return when {
                clean.isEmpty() -> DEFAULT_CLOUDFLARE_CLEF_MODEL
                clean.startsWith("@cf/") -> clean
                '/' in clean -> clean
                else -> "@cf/cloudflare/$clean"
            }
        }

        private fun isLoopbackIpv4(host: String): Boolean {
            val parts = host.split('.')
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            return octets[0] == 127
        }
    }
}

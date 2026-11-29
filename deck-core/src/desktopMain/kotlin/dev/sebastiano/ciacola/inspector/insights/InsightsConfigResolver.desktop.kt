package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.file.Files

/**
 * Resolves the effective [InsightsConfig] for headless CLI execution by combining app-scoped
 * `<configDir>/insights.json` settings with environment variable overrides.
 *
 * Supported environment variables (highest precedence first per setting):
 * - Provider: `CIACOLA_INSIGHTS_PROVIDER`, `SYSTEMONE_PROVIDER` (`local`, `typesafe`, `cloudflare`, `custom`)
 * - Endpoint: `CIACOLA_INSIGHTS_ENDPOINT`, `SYSTEMONE_ENDPOINT`
 * - Model: `CIACOLA_INSIGHTS_MODEL`, `SYSTEMONE_MODEL`
 * - API key override: `CIACOLA_INSIGHTS_API_KEY` (stored as `env:CIACOLA_INSIGHTS_API_KEY` so no
 *   plaintext secret enters [InsightsConfig]); `SYSTEMONE_API_KEY` and provider-specific fallbacks
 *   are also resolved automatically by [InsightsCredentialResolver] when `apiKey` is unset.
 * - Samples: `CIACOLA_INSIGHTS_SAMPLES`, `SYSTEMONE_SAMPLES` (`1..16`)
 * - Request timeout: `CIACOLA_INSIGHTS_TIMEOUT_MS`, `SYSTEMONE_TIMEOUT_MS` (`500..120000`)
 * - Abstain band: `CIACOLA_INSIGHTS_ABSTAIN_LOW`, `CIACOLA_INSIGHTS_ABSTAIN_HIGH`
 * - Calibration floor: `CIACOLA_INSIGHTS_CALIBRATION_MIN_ACCURACY` (`0.5..1.0`)
 */
fun resolveInsightsConfig(
    appPaths: CiacolaAppPaths = CiacolaAppPaths.current(),
    env: (String) -> String? = System::getenv,
): InsightsConfig {
    val store = InsightsConfigStore(appPaths)
    val hasDiskConfig = Files.isRegularFile(store.configFile)
    val baseConfig = when (val loaded = store.loadWithResult()) {
        is InsightsConfigDecodeResult.Loaded -> loaded.config
        is InsightsConfigDecodeResult.FallbackDefault -> {
            throw SystemOneConfigurationException(
                "Failed to load Insights config from ${store.configFile}: ${loaded.reason}",
            )
        }
    }

    fun firstEnv(vararg names: String): String? =
        names.firstNotNullOfOrNull { name -> env(name)?.trim()?.takeIf { it.isNotEmpty() } }

    val envProviderRaw = firstEnv("CIACOLA_INSIGHTS_PROVIDER", "SYSTEMONE_PROVIDER")
    val envEndpoint = firstEnv("CIACOLA_INSIGHTS_ENDPOINT", "SYSTEMONE_ENDPOINT")
    val envModel = firstEnv("CIACOLA_INSIGHTS_MODEL", "SYSTEMONE_MODEL")
    val envCiacolaApiKey = env("CIACOLA_INSIGHTS_API_KEY")?.trim()?.takeIf { it.isNotEmpty() }
    val envSystemOneApiKey = env("SYSTEMONE_API_KEY")?.trim()?.takeIf { it.isNotEmpty() }
    val envSamplesRaw = firstEnv("CIACOLA_INSIGHTS_SAMPLES", "SYSTEMONE_SAMPLES")
    val envTimeoutRaw = firstEnv("CIACOLA_INSIGHTS_TIMEOUT_MS", "SYSTEMONE_TIMEOUT_MS")
    val envAbstainLowRaw = firstEnv("CIACOLA_INSIGHTS_ABSTAIN_LOW")
    val envAbstainHighRaw = firstEnv("CIACOLA_INSIGHTS_ABSTAIN_HIGH")
    val envMinAccRaw = firstEnv("CIACOLA_INSIGHTS_CALIBRATION_MIN_ACCURACY")

    val provider = when {
        envProviderRaw != null -> parseInsightsProviderKind(envProviderRaw)
        envEndpoint != null && !hasDiskConfig -> inferProviderKindFromEndpoint(envEndpoint)
        else -> baseConfig.provider
    }

    val providerChanged = provider != baseConfig.provider
    val endpointChanged = envEndpoint != null && envEndpoint != baseConfig.endpoint

    val endpoint = when {
        envEndpoint != null -> envEndpoint
        providerChanged -> provider.defaultEndpoint
        else -> baseConfig.endpoint
    }

    val model = when {
        envModel != null -> envModel
        providerChanged -> provider.defaultModel
        else -> baseConfig.model
    }

    val apiKey = when {
        envCiacolaApiKey != null -> "env:CIACOLA_INSIGHTS_API_KEY"
        envSystemOneApiKey != null && (providerChanged || endpointChanged) -> "env:SYSTEMONE_API_KEY"
        providerChanged || endpointChanged -> null
        else -> baseConfig.apiKey
    }

    val samples = if (envSamplesRaw != null) {
        val parsed = envSamplesRaw.toIntOrNull()
            ?: throw SystemOneConfigurationException("Invalid Insights sample count '$envSamplesRaw' (expected 1..16).")
        if (parsed !in 1..16) {
            throw SystemOneConfigurationException("Insights sample count must be in 1..16, got $parsed.")
        }
        parsed
    } else {
        baseConfig.samples
    }

    val timeoutMs = if (envTimeoutRaw != null) {
        val parsed = envTimeoutRaw.toLongOrNull()
            ?: throw SystemOneConfigurationException(
                "Invalid Insights timeout '$envTimeoutRaw' (expected 500..120000 ms).",
            )
        if (parsed !in 500L..120_000L) {
            throw SystemOneConfigurationException("Insights timeout must be in 500..120000 ms, got $parsed.")
        }
        parsed
    } else {
        baseConfig.requestTimeoutMs
    }

    val abstainLow = if (envAbstainLowRaw != null) {
        val parsed = envAbstainLowRaw.toDoubleOrNull()
            ?: throw SystemOneConfigurationException("Invalid CIACOLA_INSIGHTS_ABSTAIN_LOW '$envAbstainLowRaw'.")
        if (!parsed.isFinite() || parsed !in 0.0..0.49) {
            throw SystemOneConfigurationException(
                "CIACOLA_INSIGHTS_ABSTAIN_LOW must be finite in [0.0, 0.49], got $parsed.",
            )
        }
        parsed
    } else {
        baseConfig.abstainLow
    }

    val abstainHigh = if (envAbstainHighRaw != null) {
        val parsed = envAbstainHighRaw.toDoubleOrNull()
            ?: throw SystemOneConfigurationException("Invalid CIACOLA_INSIGHTS_ABSTAIN_HIGH '$envAbstainHighRaw'.")
        if (!parsed.isFinite() || parsed !in 0.51..1.0) {
            throw SystemOneConfigurationException(
                "CIACOLA_INSIGHTS_ABSTAIN_HIGH must be finite in [0.51, 1.0], got $parsed.",
            )
        }
        parsed
    } else {
        baseConfig.abstainHigh
    }

    if (abstainLow >= abstainHigh) {
        throw SystemOneConfigurationException(
            "Insights abstain band requires abstainLow < abstainHigh, got [$abstainLow, $abstainHigh].",
        )
    }

    val calibrationMinAccuracy = if (envMinAccRaw != null) {
        val parsed = envMinAccRaw.toDoubleOrNull()
            ?: throw SystemOneConfigurationException(
                "Invalid CIACOLA_INSIGHTS_CALIBRATION_MIN_ACCURACY '$envMinAccRaw'.",
            )
        if (!parsed.isFinite() || parsed !in 0.5..1.0) {
            throw SystemOneConfigurationException(
                "CIACOLA_INSIGHTS_CALIBRATION_MIN_ACCURACY must be in [0.5, 1.0], got $parsed.",
            )
        }
        parsed
    } else {
        baseConfig.calibrationMinAccuracy
    }

    val resolved = InsightsConfig(
        level = baseConfig.level,
        provider = provider,
        endpoint = endpoint,
        model = model,
        apiKey = apiKey,
        samples = samples,
        requestTimeoutMs = timeoutMs,
        abstainLow = abstainLow,
        abstainHigh = abstainHigh,
        calibrationMinAccuracy = calibrationMinAccuracy,
    ).normalized()

    try {
        resolved.resolvedEndpointUrl()
    } catch (err: IllegalArgumentException) {
        throw SystemOneConfigurationException(err.message ?: "Invalid SystemOne endpoint URL.", err)
    }
    return resolved
}

internal fun parseInsightsProviderKind(raw: String): InsightsProviderKind =
    when (raw.trim().lowercase()) {
        "local", "local_server", "local-server" -> InsightsProviderKind.Local
        "typesafe", "typesafe_jev", "typesafe-jev", "jev" -> InsightsProviderKind.TypeSafeJev
        "cloudflare", "cloudflare_workers_ai", "cloudflare-workers-ai", "workers_ai" ->
            InsightsProviderKind.CloudflareWorkersAi
        "custom", "custom_endpoint", "custom-endpoint" -> InsightsProviderKind.Custom
        else -> throw SystemOneConfigurationException(
            "Unknown Insights provider '$raw' (expected local, typesafe, cloudflare, or custom).",
        )
    }

private fun inferProviderKindFromEndpoint(endpoint: String): InsightsProviderKind {
    val trimmed = endpoint.trim()
    val lower = trimmed.lowercase()
    return when {
        InsightsConfig.isLoopbackEndpoint(trimmed) -> InsightsProviderKind.Local
        "api.cloudflare.com" in lower -> InsightsProviderKind.CloudflareWorkersAi
        "api.typesafe.ai" in lower -> InsightsProviderKind.TypeSafeJev
        else -> InsightsProviderKind.Custom
    }
}

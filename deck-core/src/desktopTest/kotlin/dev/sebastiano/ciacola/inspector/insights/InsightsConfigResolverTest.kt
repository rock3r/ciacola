@file:OptIn(ExperimentalPathApi::class)

package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InsightsConfigResolverTest {

    private fun testPaths(root: java.nio.file.Path): CiacolaAppPaths = CiacolaAppPaths(
        configDir = root.resolve("config"),
        cacheDir = root.resolve("cache"),
        logDir = root.resolve("logs"),
        dataDir = root.resolve("data"),
    )

    @Test
    fun `resolveInsightsConfig merges saved insights json with env overrides cleanly`() {
        val tmp = Files.createTempDirectory("ciacola-cfg-resolver-")
        try {
            val paths = testPaths(tmp)
            val store = InsightsConfigStore(paths)
            store.save(
                InsightsConfig(
                    provider = InsightsProviderKind.TypeSafeJev,
                    endpoint = DEFAULT_TYPESAFE_JEV_ENDPOINT,
                    model = "jev-1",
                    apiKey = "op://Vault/Jev/key",
                    samples = 4,
                    requestTimeoutMs = 9_000L,
                ),
            )

            // No env overrides -> returns saved disk config verbatim.
            val diskOnly = resolveInsightsConfig(appPaths = paths, env = { null })
            assertEquals(InsightsProviderKind.TypeSafeJev, diskOnly.provider)
            assertEquals("jev-1", diskOnly.model)
            assertEquals("op://Vault/Jev/key", diskOnly.apiKey)
            assertEquals(4, diskOnly.samples)
            assertEquals(9_000L, diskOnly.requestTimeoutMs)

            // Partial override on same provider preserves saved apiKey and updates model/samples.
            val modelOverride = resolveInsightsConfig(
                appPaths = paths,
                env = { key ->
                    when (key) {
                        "SYSTEMONE_MODEL" -> "jev-2"
                        "CIACOLA_INSIGHTS_SAMPLES" -> "2"
                        else -> null
                    }
                },
            )
            assertEquals(InsightsProviderKind.TypeSafeJev, modelOverride.provider)
            assertEquals("jev-2", modelOverride.model)
            assertEquals("op://Vault/Jev/key", modelOverride.apiKey)
            assertEquals(2, modelOverride.samples)

            // Switching provider via env resets stale saved endpoint/apiKey so local loopback works keyless.
            val switchedToLocal = resolveInsightsConfig(
                appPaths = paths,
                env = { key ->
                    when (key) {
                        "CIACOLA_INSIGHTS_PROVIDER" -> "local"
                        "CIACOLA_INSIGHTS_ENDPOINT" -> "http://127.0.0.1:18080/v1/systemone"
                        else -> null
                    }
                },
            )
            assertEquals(InsightsProviderKind.Local, switchedToLocal.provider)
            assertEquals("http://127.0.0.1:18080/v1/systemone", switchedToLocal.endpoint)
            assertEquals("clef-flash", switchedToLocal.model)
            assertNull(switchedToLocal.apiKey)

            // CIACOLA_INSIGHTS_API_KEY produces env reference instead of persisting plaintext token.
            val withEnvApiKey = resolveInsightsConfig(
                appPaths = paths,
                env = { key ->
                    when (key) {
                        "CIACOLA_INSIGHTS_PROVIDER" -> "custom"
                        "CIACOLA_INSIGHTS_ENDPOINT" -> "https://eval.example.org/v1/systemone"
                        "CIACOLA_INSIGHTS_MODEL" -> "clef-1"
                        "CIACOLA_INSIGHTS_API_KEY" -> "secret_value_not_embedded"
                        else -> null
                    }
                },
            )
            assertEquals(InsightsProviderKind.Custom, withEnvApiKey.provider)
            assertEquals("env:CIACOLA_INSIGHTS_API_KEY", withEnvApiKey.apiKey)
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `resolveInsightsConfig infers provider from endpoint without disk config and rejects invalid inputs`() {
        val tmp = Files.createTempDirectory("ciacola-cfg-resolver-err-")
        try {
            val paths = testPaths(tmp)
            val inferredCf = resolveInsightsConfig(
                appPaths = paths,
                env = { key ->
                    when (key) {
                        "SYSTEMONE_ENDPOINT" -> "https://api.cloudflare.com/client/v4/accounts/acct/ai/run"
                        else -> null
                    }
                },
            )
            assertEquals(InsightsProviderKind.CloudflareWorkersAi, inferredCf.provider)

            assertFailsWith<SystemOneConfigurationException> {
                resolveInsightsConfig(appPaths = paths, env = { if (it == "CIACOLA_INSIGHTS_SAMPLES") "99" else null })
            }
            assertFailsWith<SystemOneConfigurationException> {
                resolveInsightsConfig(appPaths = paths, env = { if (it == "CIACOLA_INSIGHTS_PROVIDER") "bogus" else null })
            }

            Files.createDirectories(paths.configDir)
            Files.writeString(paths.configDir.resolve(INSIGHTS_CONFIG_FILE_NAME), "{corrupt", StandardCharsets.UTF_8)
            val corruptErr = assertFailsWith<SystemOneConfigurationException> {
                resolveInsightsConfig(appPaths = paths, env = { null })
            }
            assertTrue(corruptErr.message.orEmpty().contains("insights.json"))
        } finally {
            tmp.deleteRecursively()
        }
    }
}

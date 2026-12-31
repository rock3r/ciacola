@file:OptIn(ExperimentalPathApi::class)

package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InsightsConfigStoreAndCredentialsTest {

    @Test
    fun `config store persists and reloads under CiacolaAppPaths configDir without corrupting missing or invalid files`() {
        val tempRoot = Files.createTempDirectory("ciacola-insights-cfg-")
        try {
            val paths = CiacolaAppPaths(
                configDir = tempRoot.resolve("config"),
                cacheDir = tempRoot.resolve("cache"),
                logDir = tempRoot.resolve("logs"),
                dataDir = tempRoot.resolve("data"),
            )
            val warnings = mutableListOf<String>()
            val store = InsightsConfigStore(paths, warn = warnings::add)

            assertEquals(InsightsConfig.Default, store.load())
            assertFalse(Files.exists(store.configFile))

            val saved = InsightsConfig(
                level = InsightsLevel.All,
                provider = InsightsProviderKind.TypeSafeJev,
                endpoint = "https://api.typesafe.ai/v1/systemone",
                model = "jev-1",
                apiKey = "op://Engineering/TypeSafe/api-key",
                samples = 5,
                requestTimeoutMs = 9_000L,
            )
            assertTrue(store.save(saved))
            assertTrue(Files.isRegularFile(store.configFile))
            assertEquals(saved.normalized(), store.load())

            val updated = store.update { it.copy(samples = 4) }
            assertEquals(4, updated.samples)
            assertEquals(updated, store.load())

            Files.writeString(store.configFile, "{ not valid json", StandardCharsets.UTF_8)
            val fallback = store.loadWithResult()
            assertIs<InsightsConfigDecodeResult.FallbackDefault>(fallback)
            assertEquals(InsightsConfig.Default, store.load())
            assertTrue(warnings.isNotEmpty())
            assertNull(InsightsConfigStore(paths.copy(configDir = tempRoot.resolve("other"))).lastLoadWarning)

            val explicitDefaultLocal = InsightsConfig.Default.copy(
                level = InsightsLevel.All,
                backendConfigured = true,
            )
            assertTrue(store.save(explicitDefaultLocal))
            val reloadedDefault = store.load()
            assertTrue(reloadedDefault.hasExplicitBackendConfiguration())
            assertTrue(reloadedDefault.backendConfigured)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `credential resolver supports loopback keyless mode for 127_0_0_1 localhost and ipv6 loopback`() {
        val resolver = InsightsCredentialResolver(env = { null })
        for (url in listOf(
            "http://127.0.0.1:11434/v1/systemone",
            "http://localhost:8000/v1/systemone",
            "http://[::1]:30000/v1/systemone",
        )) {
            val cfg = InsightsConfig(
                provider = InsightsProviderKind.Local,
                endpoint = url,
                apiKey = null,
            )
            assertEquals(CredentialResolution.Keyless, resolver.resolve(cfg), "Expected keyless for $url")
        }

        val remoteLocal = InsightsConfig(
            provider = InsightsProviderKind.Local,
            endpoint = "https://remote-llm.example.com/v1/systemone",
            apiKey = null,
        )
        assertIs<CredentialResolution.MissingOrInvalid>(resolver.resolve(remoteLocal))
    }

    @Test
    fun `credential resolver handles op_uri file_path command and env fallback without leaking secrets`() {
        val tempHome = Files.createTempDirectory("ciacola-cred-home-")
        try {
            val keyDir = tempHome.resolve(".config/typesafe")
            Files.createDirectories(keyDir)
            Files.writeString(keyDir.resolve("key"), "  file_secret_abc123 \n", StandardCharsets.UTF_8)

            val recordedCmds = mutableListOf<List<String>>()
            val resolver = InsightsCredentialResolver(
                env = { name ->
                    when (name) {
                        "TYPESAFE_API_KEY" -> "env_secret_jev_456"
                        "CLOUDFLARE_API_TOKEN" -> "cf_token_789"
                        else -> null
                    }
                },
                userHome = tempHome,
                commandRunner = InsightsCommandRunner { cmd, _ ->
                    recordedCmds += cmd
                    when {
                        cmd == listOf("op", "read", "op://Private/Jev/credential") ->
                            InsightsCommandOutput(0, "op_secret_xyz\n", "")
                        cmd.size >= 3 && cmd[0] == "sh" && cmd[1] == "-c" && cmd[2] == "echo cmd_secret_999" ->
                            InsightsCommandOutput(0, "cmd_secret_999\n", "")
                        else ->
                            InsightsCommandOutput(1, "", "secret lookup failed")
                    }
                },
                osName = "Linux",
            )

            val fromOp = resolver.resolve(
                InsightsConfig(
                    provider = InsightsProviderKind.TypeSafeJev,
                    apiKey = "op://Private/Jev/credential",
                ),
            )
            val opBearer = assertIs<CredentialResolution.BearerToken>(fromOp)
            assertEquals("op_secret_xyz", opBearer.token)
            assertFalse("op_secret_xyz" in opBearer.toString())

            val fromFile = resolver.resolve(
                InsightsConfig(
                    provider = InsightsProviderKind.TypeSafeJev,
                    apiKey = "~/.config/typesafe/key",
                ),
            )
            assertEquals("file_secret_abc123", assertIs<CredentialResolution.BearerToken>(fromFile).token)

            val fromCmd = resolver.resolve(
                InsightsConfig(
                    provider = InsightsProviderKind.TypeSafeJev,
                    apiKey = "!echo cmd_secret_999",
                ),
            )
            assertEquals("cmd_secret_999", assertIs<CredentialResolution.BearerToken>(fromCmd).token)

            val fromEnvFallbackJev = resolver.resolve(
                InsightsConfig(
                    provider = InsightsProviderKind.TypeSafeJev,
                    apiKey = null,
                ),
            )
            assertEquals("env_secret_jev_456", assertIs<CredentialResolution.BearerToken>(fromEnvFallbackJev).token)

            val fromEnvFallbackCf = resolver.resolve(
                InsightsConfig(
                    provider = InsightsProviderKind.CloudflareWorkersAi,
                    endpoint = "https://api.cloudflare.com/client/v4/accounts/acct1/ai/run/@cf/cloudflare/clef-flash",
                    apiKey = null,
                ),
            )
            assertEquals("cf_token_789", assertIs<CredentialResolution.BearerToken>(fromEnvFallbackCf).token)

            val failedOp = resolver.resolve(
                InsightsConfig(
                    provider = InsightsProviderKind.TypeSafeJev,
                    apiKey = "op://Missing/Vault/item",
                ),
            )
            assertIs<CredentialResolution.MissingOrInvalid>(failedOp)

            val missingFile = resolver.resolve(
                InsightsConfig(
                    provider = InsightsProviderKind.TypeSafeJev,
                    apiKey = "~/does-not-exist/key",
                ),
            )
            assertIs<CredentialResolution.MissingOrInvalid>(missingFile)

            assertTrue(recordedCmds.any { it == listOf("op", "read", "op://Private/Jev/credential") })
        } finally {
            tempHome.deleteRecursively()
        }
    }

    @Test
    fun `credential resolver rejects empty command or missing env var`() {
        val resolver = InsightsCredentialResolver(env = { null }, osName = "Linux")
        assertIs<CredentialResolution.MissingOrInvalid>(
            resolver.resolve(InsightsConfig(provider = InsightsProviderKind.TypeSafeJev, apiKey = "!")),
        )
        assertIs<CredentialResolution.MissingOrInvalid>(
            resolver.resolve(InsightsConfig(provider = InsightsProviderKind.TypeSafeJev, apiKey = "\$MISSING_VAR")),
        )
        assertIs<CredentialResolution.MissingOrInvalid>(
            resolver.resolve(InsightsConfig(provider = InsightsProviderKind.TypeSafeJev, apiKey = "env:1INVALID")),
        )
    }

    @Test
    fun `a key of more than one line is refused without quoting it`() {
        val twoLines = "placeholder-secret\nsecond line"
        val resolver = InsightsCredentialResolver(
            env = { twoLines },
            commandRunner = InsightsCommandRunner { _, _ -> InsightsCommandOutput(0, twoLines, "") },
            isRegularFile = { true },
            readFile = { twoLines },
            osName = "Linux",
        )
        for (reference in listOf(null, "env:MY_KEY", "op://Vault/Item/field", "!print-key", "/keys/key", twoLines)) {
            val result = resolver.resolve(InsightsConfig(provider = InsightsProviderKind.TypeSafeJev, apiKey = reference))
            val refused = assertIs<CredentialResolution.MissingOrInvalid>(result, "source: ${reference?.take(4)}")
            assertFalse("placeholder-secret" in refused.message, "The message must not quote the key")
        }
    }

    @Test
    fun `credential resolver supports file URI env syntax and windows paths`() {
        val tempDir = Files.createTempDirectory("ciacola-cred-uri-")
        try {
            val keyFile = tempDir.resolve("api.key")
            Files.writeString(keyFile, "uri_file_secret\n", StandardCharsets.UTF_8)

            val recordedWindowsCmds = mutableListOf<List<String>>()
            val resolver = InsightsCredentialResolver(
                env = { name ->
                    when (name) {
                        "MY_CUSTOM_KEY" -> "custom_env_token"
                        "BRACED_KEY" -> "braced_env_token"
                        else -> null
                    }
                },
                isRegularFile = { p -> Files.isRegularFile(p) || p.toString().contains("typesafe.key") },
                readFile = { p -> if (p.toString().contains("typesafe.key")) "win_file_secret" else Files.readString(p, StandardCharsets.UTF_8) },
                commandRunner = InsightsCommandRunner { cmd, _ ->
                    recordedWindowsCmds += cmd
                    InsightsCommandOutput(0, "win_cmd_secret\n", "")
                },
                osName = "Windows 11",
            )

            assertEquals(
                "uri_file_secret",
                assertIs<CredentialResolution.BearerToken>(
                    resolver.resolve(
                        InsightsConfig(
                            provider = InsightsProviderKind.TypeSafeJev,
                            apiKey = keyFile.toUri().toString(),
                        ),
                    ),
                ).token,
            )
            assertEquals(
                "custom_env_token",
                assertIs<CredentialResolution.BearerToken>(
                    resolver.resolve(
                        InsightsConfig(
                            provider = InsightsProviderKind.TypeSafeJev,
                            apiKey = "env:MY_CUSTOM_KEY",
                        ),
                    ),
                ).token,
            )
            assertEquals(
                "braced_env_token",
                assertIs<CredentialResolution.BearerToken>(
                    resolver.resolve(
                        InsightsConfig(
                            provider = InsightsProviderKind.TypeSafeJev,
                            apiKey = "\${BRACED_KEY}",
                        ),
                    ),
                ).token,
            )
            assertEquals(
                "win_file_secret",
                assertIs<CredentialResolution.BearerToken>(
                    resolver.resolve(
                        InsightsConfig(
                            provider = InsightsProviderKind.TypeSafeJev,
                            apiKey = "C:\\secrets\\typesafe.key",
                        ),
                    ),
                ).token,
            )
            assertEquals(
                "win_cmd_secret",
                assertIs<CredentialResolution.BearerToken>(
                    resolver.resolve(
                        InsightsConfig(
                            provider = InsightsProviderKind.TypeSafeJev,
                            apiKey = "!type secret.txt",
                        ),
                    ),
                ).token,
            )
            assertEquals(listOf("cmd.exe", "/c", "type secret.txt"), recordedWindowsCmds.single())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `a key file path can start with a variable`() {
        val home = Files.createTempDirectory("ciacola-cred-variable-")
        try {
            Files.writeString(home.resolve("api.key"), "file_secret\n", StandardCharsets.UTF_8)
            val resolver = InsightsCredentialResolver(env = { name -> if (name == "HOME") home.toString() else null })
            fun resolve(reference: String) =
                resolver.resolve(InsightsConfig(provider = InsightsProviderKind.TypeSafeJev, apiKey = reference))

            for (reference in listOf("\$HOME/api.key", "\${HOME}/api.key")) {
                assertEquals("file_secret", assertIs<CredentialResolution.BearerToken>(resolve(reference)).token, reference)
            }
            val missing = assertIs<CredentialResolution.MissingOrInvalid>(resolve("\$HOME/none.key"))
            assertTrue("none.key" in missing.message, missing.message)
            val unset = assertIs<CredentialResolution.MissingOrInvalid>(resolve("\$KEYS/api.key"))
            assertTrue("'KEYS'" in unset.message, unset.message)
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun `Windows forms of a key reference are never sent as the key`() {
        val files = mutableListOf<String>()
        val resolver = InsightsCredentialResolver(
            env = { name -> mapOf("KEYS" to "C:\\keys", "API_KEY" to "variable_secret")[name] },
            readFile = { "file_secret\n" },
            isRegularFile = { path -> files.add(path.toString()) && "missing" !in path.toString() },
            osName = "Windows 11",
        )
        fun resolve(reference: String) =
            resolver.resolve(InsightsConfig(provider = InsightsProviderKind.TypeSafeJev, apiKey = reference))
        fun token(reference: String) = assertIs<CredentialResolution.BearerToken>(resolve(reference), reference).token

        assertEquals("variable_secret", token("%API_KEY%"))
        assertEquals("file_secret", token("%KEYS%\\api.key"))
        assertTrue(files.last().endsWith("C:\\keys\\api.key"), files.last())
        assertEquals("file_secret", token("\\\\server\\share\\api.key"))

        for (reference in listOf("%UNSET%", "%UNSET%\\api.key", "\\\\server\\missing\\api.key")) {
            assertIs<CredentialResolution.MissingOrInvalid>(resolve(reference), reference)
        }
        // A key can have these characters in it.
        for (key in listOf("sk-100%ab%cd", "sk-ab\\\\cd")) assertEquals(key, token(key))
    }

    @Test
    fun `a command that reads its input does not wait for the timeout`() {
        val resolver = InsightsCredentialResolver(env = { null }, osName = "Linux", commandTimeoutMs = 5_000L)
        val result = resolver.resolve(
            InsightsConfig(provider = InsightsProviderKind.TypeSafeJev, apiKey = "!cat >/dev/null; echo command_secret"),
        )
        assertEquals("command_secret", assertIs<CredentialResolution.BearerToken>(result, "$result").token)
    }

    @Test
    fun `default command runner executes commands and enforces timeouts`() {
        val ok = DefaultInsightsCommandRunner.run(listOf("sh", "-c", "printf 'runner_ok\\n'"), timeoutMs = 5_000L)
        assertEquals(0, ok.exitCode)
        assertEquals("runner_ok\n", ok.stdout)

        val timedOut = DefaultInsightsCommandRunner.run(listOf("sh", "-c", "sleep 5"), timeoutMs = 150L)
        assertEquals(-1, timedOut.exitCode)
        assertTrue("timed out" in timedOut.stderr.lowercase())

        // The shell cannot replace itself with `sleep` here, so `sleep` is its child. Stopping the
        // child first would make the shell write "Killed" to stderr and hide the timeout message.
        val timedOutWithChild = DefaultInsightsCommandRunner.run(listOf("sh", "-c", "sleep 5; true"), timeoutMs = 150L)
        assertEquals(-1, timedOutWithChild.exitCode)
        assertTrue("timed out" in timedOutWithChild.stderr.lowercase(), timedOutWithChild.stderr)
    }

    @Test
    fun `config codec rejects non-object json and future format versions`() {
        assertIs<InsightsConfigDecodeResult.FallbackDefault>(InsightsConfigCodec.decode("[]"))
        assertIs<InsightsConfigDecodeResult.FallbackDefault>(InsightsConfigCodec.decode("""{"format": 99}"""))
        assertIs<InsightsConfigDecodeResult.FallbackDefault>(InsightsConfigCodec.decode("""{"format": 0}"""))
    }

    @Test
    fun `settings that cannot be read are kept when the next change replaces them`() {
        val tempRoot = Files.createTempDirectory("ciacola-insights-damaged-")
        try {
            for ((name, unreadable) in mapOf(
                "damaged" to """{"apiKey": "op://Vault/Item/field", "samples": """,
                "newer" to """{"format": 99, "apiKey": "op://Vault/Item/field"}""",
            )) {
                val file = tempRoot.resolve(name).resolve("insights.json")
                Files.createDirectories(file.parent)
                Files.writeString(file, unreadable)
                val store = InsightsConfigStore(file, warn = {})
                assertEquals(InsightsConfig.Default, store.load())

                assertTrue(store.save(InsightsConfig.Default.copy(samples = 4)))

                val copy = file.resolveSibling("insights.corrupt.json")
                assertTrue(Files.isRegularFile(copy), "The $name file must survive")
                assertEquals(unreadable, Files.readString(copy))
                assertEquals(4, store.load().samples)
                assertNull(store.lastLoadWarning, "The new file is readable")
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `a settings file that cannot be read is never quoted in the warning`() {
        for (unreadable in listOf(
            """{"apiKey": "placeholder-secret" "samples": 3}""",
            """{"apiKey": "placeholder-secret", "samples": "placeholder-secret"}""",
        )) {
            val result = assertIs<InsightsConfigDecodeResult.FallbackDefault>(InsightsConfigCodec.decode(unreadable))
            assertFalse("placeholder-secret" in result.reason, "The warning must not quote the file")
        }
    }

    @Test
    fun `two open Studios keep each other's settings`() {
        val tempRoot = Files.createTempDirectory("ciacola-insights-two-studios-")
        try {
            val file = tempRoot.resolve("insights.json")
            val first = InsightsConfigStore(file, warn = {})
            val second = InsightsConfigStore(file, warn = {})
            val start = InsightsConfig.Default.copy(samples = 4)
            assertTrue(first.save(start))
            assertEquals(start, second.load())

            assertTrue(first.save(start.copy(model = "model-1", apiKey = "op://Vault/Item/field")))
            assertTrue(second.save(start.copy(level = InsightsLevel.All)))

            val merged = InsightsConfigStore(file, warn = {}).load()
            assertEquals(InsightsLevel.All, merged.level)
            assertEquals("model-1", merged.model)
            assertEquals("op://Vault/Item/field", merged.apiKey, "the key saved by the other Studio is still there")

            // The backend is one unit: the key of one provider is never sent to another one.
            assertTrue(second.save(start.copy(level = InsightsLevel.All, provider = InsightsProviderKind.TypeSafeJev)))
            val switched = InsightsConfigStore(file, warn = {}).load()
            assertEquals(InsightsProviderKind.TypeSafeJev, switched.provider)
            assertNull(switched.apiKey)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}

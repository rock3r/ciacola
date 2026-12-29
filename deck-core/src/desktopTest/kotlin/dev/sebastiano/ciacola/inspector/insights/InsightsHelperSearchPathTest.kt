@file:OptIn(ExperimentalPathApi::class)

package dev.sebastiano.ciacola.inspector.insights

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** API key helpers in an app opened from Finder, whose `PATH` does not have Homebrew's folders. */
class InsightsHelperSearchPathTest {
    private val root = Files.createTempDirectory("ciacola-helper-path-")

    /** Stands in for `/opt/homebrew/bin`. */
    private val homebrew = Files.createDirectories(root.resolve("homebrew"))

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun `an op reference finds the 1Password CLI that Homebrew installed`() {
        script(homebrew, "echo \"key for \$1 \$2\"")
        assertEquals("key for read op://Vault/Item/field", token("op://Vault/Item/field"))
    }

    @Test
    fun `a command finds a helper that Homebrew installed`() {
        script(homebrew, "echo \"key for \$1\"")
        assertEquals("key for ciacola", token("!$HELPER ciacola"))
    }

    @Test
    fun `a helper on the PATH comes before the one that Homebrew installed`() {
        val first = Files.createDirectories(root.resolve("first"))
        script(first, "echo first")
        script(homebrew, "echo homebrew")
        assertEquals("first", token("!$HELPER", searchPath = "$first:$FINDER_PATH"))
    }

    private fun script(dir: Path, body: String) {
        val file = Files.writeString(dir.resolve(HELPER), "#!/bin/sh\n$body\n")
        assertTrue(file.toFile().setExecutable(true))
    }

    private fun token(reference: String, searchPath: String = FINDER_PATH): String {
        val resolver = InsightsCredentialResolver(
            env = { null },
            commandRunner = InsightsCommandRunner { command, timeoutMs ->
                // The script has another name than `op`, so no test can start the real one and its prompt.
                val program = if (command.first() == "op") HELPER else command.first()
                DefaultInsightsCommandRunner.run(
                    command = listOf(program) + command.drop(1),
                    timeoutMs = timeoutMs,
                    searchPath = searchPath,
                    fallbackDirs = listOf(homebrew.toString()),
                    shouldAbort = { false },
                )
            },
            osName = "Linux",
        )
        val result = resolver.resolve(InsightsConfig(provider = InsightsProviderKind.TypeSafeJev, apiKey = reference))
        return assertIs<CredentialResolution.BearerToken>(result, "$result").token
    }

    private companion object {
        /** The `PATH` that macOS gives an app opened from Finder. */
        const val FINDER_PATH = "/usr/bin:/bin:/usr/sbin:/sbin"
        const val HELPER = "ciacola-test-key-helper"
    }
}

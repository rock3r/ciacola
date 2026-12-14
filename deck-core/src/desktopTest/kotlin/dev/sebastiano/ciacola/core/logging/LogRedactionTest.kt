package dev.sebastiano.ciacola.core.logging

import ch.qos.logback.classic.Level
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LogRedactionTest {
    private val tempDir: Path = Files.createTempDirectory("ciacola-log-redaction-test")

    @AfterTest
    fun restoreFallbackConfiguration() {
        CiacolaLogging.resetToFallback()
        tempDir.toFile().deleteRecursively()
    }

    @Test
    fun `masks bearer tokens, key assignments and known key shapes`() {
        val openAiStyle = "sk-" + "a1B2c3D4e5F6g7H8i9J0"
        val gitHubStyle = "ghp_" + "abcdefghijklmnopqrstuvwxyz0123"
        val cases = mapOf(
            "Authorization: Bearer abc.def-123" to "Authorization: Bearer <redacted>",
            "call failed (bearer xyz)" to "call failed (bearer <redacted>)",
            "url?api_key=s3cr3t&x=1" to "url?api_key=<redacted>&x=1",
            "\"apiKey\": \"s3cr3t\"" to "\"apiKey\": \"<redacted>\"",
            "x-api-key=abc password: hunter2" to "x-api-key=<redacted> password: <redacted>",
            "key $openAiStyle in use" to "key <redacted> in use",
            "token $gitHubStyle" to "token <redacted>",
        )
        for ((input, expected) in cases) {
            assertEquals(expected, LogRedaction.redact(input), input)
        }
    }

    @Test
    fun `leaves ordinary log lines alone`() {
        val lines = listOf(
            "Loaded deck foundation (12 slides, writable) from /tmp/a.deck.json in 40 ms",
            "Sending 2 review requests to the agent conversation: [rc-1, rc-2]",
            "Insights calibration PASS for model m: accuracy 90.0% (9/10)",
            "Frame budget missed on slide s3 beat 2: 3 tokens, worst 40 ms",
        )
        for (line in lines) assertEquals(line, LogRedaction.redact(line))
    }

    @Test
    fun `the app log file masks secrets in messages and stack traces`() {
        val appPaths = CiacolaAppPaths.resolve(
            property = mapOf(CiacolaAppPaths.LOG_DIR_PROPERTY to tempDir.resolve("logs").toString())::get,
            env = { null },
            hostOs = CiacolaAppPaths.HostOs.MacOs,
            userHome = tempDir.resolve("user-home"),
        )
        val logFile = assertNotNull(CiacolaLogging.install(appPaths, console = false, level = Level.TRACE))
        val secret = "sk-" + "privacyGuardSecret0123456789"

        CiacolaLoggers.Insights.info("Request sent with Authorization: Bearer {}", "tokenMarker42")
        CiacolaLogging.logUncaught(
            "Uncaught exception in thread 'worker'",
            IOException("HTTP 401 for api_key=keyMarker42", IllegalStateException("key $secret rejected")),
        )
        CiacolaLogging.shutdown()

        val text = logFile.readText()
        assertTrue("Authorization: Bearer <redacted>" in text, text)
        assertTrue("java.io.IOException: HTTP 401 for api_key=<redacted>" in text, text)
        assertTrue("at dev.sebastiano.ciacola.core.logging.LogRedactionTest" in text, text)
        for (leak in listOf("tokenMarker42", "keyMarker42", secret)) {
            assertFalse(leak in text, "the log contains $leak:\n$text")
        }
    }
}

package dev.sebastiano.ciacola.inspector.insights

import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * Covers the presenting gate and the session cache for credential helpers that can show an
 * authorization prompt. Every test uses a fake command runner; no real helper ever runs.
 */
class InsightsCredentialGateTest {

    private val remoteConfig = InsightsConfig(
        provider = InsightsProviderKind.TypeSafeJev,
        endpoint = DEFAULT_TYPESAFE_JEV_ENDPOINT,
        apiKey = "op://Test/Item/field",
    )

    private class CountingRunner(
        private val output: () -> InsightsCommandOutput = { InsightsCommandOutput(0, "fake-token\n", "") },
    ) : InsightsCommandRunner {
        val calls = AtomicInteger(0)
        override fun run(command: List<String>, timeoutMs: Long): InsightsCommandOutput {
            calls.incrementAndGet()
            return output()
        }
    }

    private fun resolver(runner: InsightsCommandRunner, gate: InsightsCredentialGate = InsightsCredentialGate()) =
        InsightsCredentialResolver(env = { null }, commandRunner = runner, gate = gate)

    @Test
    fun `no helper runs while presenting, for op and command references`() {
        val runner = CountingRunner()
        val gate = InsightsCredentialGate()
        val resolver = resolver(runner, gate)
        gate.setPresenting(true)

        assertIs<CredentialResolution.Deferred>(resolver.resolve(remoteConfig))
        assertIs<CredentialResolution.Deferred>(resolver.resolve(remoteConfig.copy(apiKey = "!print-token")))
        assertEquals(0, runner.calls.get())

        gate.setPresenting(false)
        assertIs<CredentialResolution.BearerToken>(resolver.resolve(remoteConfig))
        assertEquals(1, runner.calls.get())
    }

    @Test
    fun `live presenting signal blocks helpers and a throwing signal fails closed`() {
        val runner = CountingRunner()
        val gate = InsightsCredentialGate()
        val resolver = resolver(runner, gate)
        val presenting = AtomicBoolean(true)
        gate.bindPresentingSignal { presenting.get() }

        assertIs<CredentialResolution.Deferred>(resolver.resolve(remoteConfig))
        gate.bindPresentingSignal { error("state not readable") }
        assertIs<CredentialResolution.Deferred>(resolver.resolve(remoteConfig))
        assertEquals(0, runner.calls.get())

        gate.unbindPresentingSignal()
        assertIs<CredentialResolution.BearerToken>(resolver.resolve(remoteConfig))
        assertEquals(1, runner.calls.get())
    }

    @Test
    fun `a resolved credential is reused for the session, also while presenting`() {
        val runner = CountingRunner()
        val gate = InsightsCredentialGate()
        val resolver = resolver(runner, gate)

        repeat(5) {
            val token = assertIs<CredentialResolution.BearerToken>(resolver.resolve(remoteConfig))
            assertEquals("fake-token", token.token)
        }
        gate.setPresenting(true)
        assertIs<CredentialResolution.BearerToken>(resolver.resolve(remoteConfig))
        assertEquals(1, runner.calls.get())
        // Explicit actions keep a remembered success, so they do not prompt again.
        resolver.forgetRememberedFailure(remoteConfig)
        gate.setPresenting(false)
        resolver.resolve(remoteConfig)
        assertEquals(1, runner.calls.get())
    }

    @Test
    fun `concurrent lookups for one reference run the helper once`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val runner = CountingRunner {
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
            InsightsCommandOutput(0, "fake-token", "")
        }
        val resolver = resolver(runner)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futures = List(4) { pool.submit<CredentialResolution> { resolver.resolve(remoteConfig) } }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            release.countDown()
            futures.forEach { assertIs<CredentialResolution.BearerToken>(it.get(5, TimeUnit.SECONDS)) }
            assertEquals(1, runner.calls.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a failure is reused during the backoff, then retried`() {
        val now = AtomicLong(0L)
        val runner = CountingRunner { InsightsCommandOutput(1, "", "not signed in") }
        val gate = InsightsCredentialGate(failureBackoffMs = 60_000L, nowMillis = { now.get() })
        val resolver = resolver(runner, gate)

        repeat(10) { assertIs<CredentialResolution.MissingOrInvalid>(resolver.resolve(remoteConfig)) }
        assertEquals(1, runner.calls.get())

        now.set(59_999L)
        resolver.resolve(remoteConfig)
        assertEquals(1, runner.calls.get())

        now.set(60_000L)
        resolver.resolve(remoteConfig)
        assertEquals(2, runner.calls.get())

        // An explicit action such as Test connection does not wait for the backoff.
        resolver.forgetRememberedFailure(remoteConfig)
        resolver.resolve(remoteConfig)
        assertEquals(3, runner.calls.get())
    }

    @Test
    fun `by default a failure is kept for the session until a manual retry`() {
        val now = AtomicLong(0L)
        val runner = CountingRunner { InsightsCommandOutput(1, "", "not signed in") }
        val gate = InsightsCredentialGate(nowMillis = { now.get() })
        val resolver = resolver(runner, gate)

        resolver.resolve(remoteConfig)
        now.set(24L * 60 * 60 * 1000)
        repeat(10) { assertIs<CredentialResolution.MissingOrInvalid>(resolver.resolve(remoteConfig)) }
        assertEquals(1, runner.calls.get())

        resolver.forgetRememberedFailure(remoteConfig)
        resolver.resolve(remoteConfig)
        assertEquals(2, runner.calls.get())
    }

    @Test
    fun `background lookups never prompt but reuse a remembered result`() {
        val runner = CountingRunner()
        val resolver = resolver(runner)

        assertIs<CredentialResolution.Deferred>(resolver.resolve(remoteConfig, allowPrompt = false))
        assertEquals(0, runner.calls.get())

        resolver.resolve(remoteConfig)
        assertIs<CredentialResolution.BearerToken>(resolver.resolve(remoteConfig, allowPrompt = false))
        assertEquals(1, runner.calls.get())
    }

    @Test
    fun `a failure that arrives after presenting started is dropped`() {
        val gate = InsightsCredentialGate()
        val runner = CountingRunner {
            gate.setPresenting(true)
            InsightsCommandOutput(-1, "", "Command stopped before it finished.")
        }
        val resolver = resolver(runner, gate)

        assertIs<CredentialResolution.Deferred>(resolver.resolve(remoteConfig))
        assertNull(gate.remembered("op://Test/Item/field"))
    }

    @Test
    fun `non-prompting references are not gated`() {
        val gate = InsightsCredentialGate().apply { setPresenting(true) }
        val resolver = InsightsCredentialResolver(
            env = { name -> if (name == "FAKE_INSIGHTS_KEY") "env-token" else null },
            commandRunner = { _, _ -> error("no helper expected") },
            gate = gate,
        )
        val token = resolver.resolve(remoteConfig.copy(apiKey = "env:FAKE_INSIGHTS_KEY"))
        assertEquals("env-token", assertIs<CredentialResolution.BearerToken>(token).token)
    }

    @Test
    fun `the default runner stops a helper once presenting starts`() {
        val pidFile = Files.createTempFile("ciacola-helper-", ".pid")
        try {
            // The helper would run for a minute, well inside the two-minute timeout. Only stopping it
            // ends the run early: a runner that waited for it would return its exit code 0, and one
            // that waited for the timeout would report a timeout. Neither outcome depends on how
            // fast the machine starts or stops processes.
            val script = "echo \$\$ > '$pidFile'; exec sleep 60"
            val checks = AtomicInteger(0)
            val output = DefaultInsightsCommandRunner.run(listOf("sh", "-c", script), 120_000L) {
                // Presenting starts while the helper runs, after the runner has already polled once.
                checks.incrementAndGet() >= 2 && Files.size(pidFile) > 0L
            }
            assertEquals(-1, output.exitCode)
            assertEquals("Command stopped before it finished.", output.stderr)
            val helperPid = Files.readString(pidFile).trim().toLong()
            ProcessHandle.of(helperPid).ifPresent { helper ->
                runCatching { helper.onExit().get(10, TimeUnit.SECONDS) }
            }
            assertFalse(ProcessHandle.of(helperPid).map { it.isAlive }.orElse(false), "The helper must not survive")
        } finally {
            Files.deleteIfExists(pidFile)
        }
    }

    @Test
    fun `stopping a helper also stops the processes it started`() {
        val pidFile = Files.createTempFile("ciacola-helper-child-", ".pid")
        try {
            // The shell starts a long-lived child, like a real helper behind a `!command` wrapper.
            val script = "sleep 30 & echo \$! > '$pidFile'; wait"
            val output = DefaultInsightsCommandRunner.run(listOf("sh", "-c", script), 10_000L) {
                Files.size(pidFile) > 0L
            }
            assertEquals(-1, output.exitCode)
            val childPid = Files.readString(pidFile).trim().toLong()
            val child = ProcessHandle.of(childPid)
            if (child.isPresent) {
                runCatching { child.get().onExit().get(2, TimeUnit.SECONDS) }
            }
            assertFalse(ProcessHandle.of(childPid).map { it.isAlive }.orElse(false), "The helper's child must not survive")
        } finally {
            Files.deleteIfExists(pidFile)
        }
    }

    @Test
    fun `systemone client skips the request while presenting`() = runBlocking {
        val runner = CountingRunner()
        val gate = InsightsCredentialGate().apply { setPresenting(true) }
        SystemOneClient(credentialResolver = resolver(runner, gate)).use { client ->
            assertFailsWith<SystemOneCredentialDeferredException> {
                client.ask(
                    remoteConfig,
                    SystemOneRequest.forText("text", mapOf("q" to SystemOneQuestion.Noul("Is this filler?"))),
                )
            }
        }
        assertEquals(0, runner.calls.get())
    }
}

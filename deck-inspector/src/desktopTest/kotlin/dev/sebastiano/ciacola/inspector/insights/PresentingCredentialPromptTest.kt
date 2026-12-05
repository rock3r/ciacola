package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement

/**
 * Studio-level checks that a credential helper (here a fake `op read`) never runs while presenting,
 * never runs at startup or deck open, and runs at most once per session otherwise.
 */
@OptIn(ExperimentalPathApi::class)
class PresentingCredentialPromptTest {

    private val savedConfig = InsightsConfig(
        level = InsightsLevel.All,
        provider = InsightsProviderKind.TypeSafeJev,
        endpoint = DEFAULT_TYPESAFE_JEV_ENDPOINT,
        model = "",
        apiKey = "op://Test/Item/field",
    )

    private fun testPaths(root: Path) = CiacolaAppPaths(
        configDir = root.resolve("config"),
        cacheDir = root.resolve("cache"),
        logDir = root.resolve("logs"),
        dataDir = root.resolve("data"),
    )

    private fun deck(id: String = "presenting-credential-test") = DeckDocument(
        id = id,
        title = "Presenting credential test",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Slide 1",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "n-body",
                        frame = FrameSpec(x = 80.0, y = 140.0, w = 900.0, h = 120.0),
                        text = TextPayload(value = RichTextValue.Plain("Direct technical point"), style = "body"),
                    ),
                ),
            ),
        ),
    )

    /** Counts helper runs; it never starts a process. */
    private class FakeHelper(
        private val output: InsightsCommandOutput = InsightsCommandOutput(0, "fake-token\n", ""),
    ) : InsightsCommandRunner {
        val calls = AtomicInteger(0)
        override fun run(command: List<String>, timeoutMs: Long): InsightsCommandOutput {
            calls.incrementAndGet()
            return output
        }
    }

    /**
     * Resolves the credential the same way the real client does, then answers the calibration
     * battery correctly. [beforeResolve] lets a test hold the request until presenting starts.
     */
    private class CredentialCheckingClient(
        private val resolver: InsightsCredentialResolver,
        private val beforeResolve: CompletableDeferred<Unit>? = null,
    ) : SystemOneDecisionClient {
        private val battery = SlideCalibrationBatteryLoader.loadBundled()

        override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse =
            error("Not called directly by the evaluator")

        override suspend fun askAveraged(
            config: InsightsConfig,
            state: JsonElement,
            questionId: String,
            question: SystemOneQuestion,
            samples: Int,
        ): AveragedAnswer {
            beforeResolve?.await()
            when (val credential = resolver.resolve(config.normalized())) {
                is CredentialResolution.Deferred -> throw SystemOneCredentialDeferredException(credential.message)
                is CredentialResolution.MissingOrInvalid -> throw SystemOneCredentialException(credential.message)
                else -> Unit
            }
            val check = battery.checkById(questionId)
            val item = check?.let { c ->
                battery.items.firstOrNull { it.checkId == questionId && it.toInput().toStateJson(c.inputKind) == state }
            }
            val probability = if (item != null && check != null) {
                if ((item.expected == Verdict.Fail) == check.problemWhenTrue) 0.92 else 0.08
            } else {
                0.10
            }
            return AveragedAnswer.Noul(questionId, probability, List(samples) { probability }, listOf("fake"))
        }

        override fun close() = Unit
    }

    private fun withController(
        beforeResolve: CompletableDeferred<Unit>? = null,
        modelListCalls: AtomicInteger = AtomicInteger(0),
        apiKey: String? = savedConfig.apiKey,
        helper: FakeHelper = FakeHelper(),
        block: suspend CoroutineScope.(StudioInsightsController, FakeHelper, DocumentDeckLintController) -> Unit,
    ) = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-presenting-credential-")
        try {
            val paths = testPaths(tmp)
            InsightsConfigStore(paths).save(savedConfig.copy(apiKey = apiKey))
            val resolver = InsightsCredentialResolver(env = { null }, commandRunner = helper)
            val lint = DocumentDeckLintController(DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded))
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                credentialResolver = resolver,
                evaluatorFactory = { p, r ->
                    SystemOneInsightsEvaluator(
                        client = CredentialCheckingClient(r, beforeResolve),
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
                backgroundDispatcher = Dispatchers.Default,
                // Model listing shares the controller's resolver, so it shares the remembered credential.
                modelLister = InsightsModelLister(
                    credentialResolver = resolver,
                    transport = { _, _, _ ->
                        modelListCalls.incrementAndGet()
                        InsightsHttpTextResponse(200, """{"data":[{"id":"m"}]}""")
                    },
                ),
            )
            try {
                block(controller, helper, lint)
            } finally {
                controller.close()
                lint.close()
            }
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `startup and deck open never run the credential helper`() = withController { controller, helper, _ ->
        controller.awaitCredentialRefreshForTest()
        assertEquals(0, helper.calls.get())
        // The saved helper reference counts as configured; the first Insights action resolves it.
        assertTrue(controller.isModelConfigured)

        val nextDeck = DocumentDeckLintController(DeckDocumentStore(deck("other"), initialLoad = DeckLoadState.Loaded))
        controller.bindLintController(nextDeck)
        controller.awaitCredentialRefreshForTest()
        assertEquals(0, helper.calls.get())
        nextDeck.close()
    }

    @Test
    fun `checks outside Present prompt at most once per session`() = withController { controller, helper, _ ->
        controller.checkSlide(this, 0)
        controller.awaitCopyCheckForTest()
        assertEquals(1, helper.calls.get())
        assertNull(controller.copyInsightsError)

        controller.checkDeck(this)
        controller.awaitCopyCheckForTest()
        controller.testConnection(this).join()
        assertIs<InsightsTestConnectionState.Success>(controller.testConnectionState)
        controller.checkSlide(this, 0)
        controller.awaitCopyCheckForTest()
        assertEquals(1, helper.calls.get())
    }

    @Test
    fun `checks and model listing share one helper run`() {
        val modelListCalls = AtomicInteger(0)
        withController(modelListCalls = modelListCalls) { controller, helper, _ ->
            repeat(3) {
                controller.checkSlide(this, 0)
                controller.awaitCopyCheckForTest()
            }
            repeat(3) {
                controller.modelCatalog.request(controller.config, force = true)
                controller.modelCatalog.awaitForTest()
            }
            assertEquals(3, modelListCalls.get())
            assertEquals(1, helper.calls.get())
        }
    }

    @Test
    fun `editing the reference in settings invalidates the remembered credential`() =
        withController { controller, helper, _ ->
            controller.checkSlide(this, 0)
            controller.awaitCopyCheckForTest()
            assertEquals(1, helper.calls.get())

            controller.updateApiKey("op://Test/Other/field")
            controller.awaitCredentialRefreshForTest()
            assertEquals(2, helper.calls.get())

            // Setting the first reference again looks it up again instead of reusing the old result.
            controller.updateApiKey("op://Test/Item/field")
            controller.awaitCredentialRefreshForTest()
            assertEquals(3, helper.calls.get())

            controller.checkSlide(this, 0)
            controller.awaitCopyCheckForTest()
            assertEquals(3, helper.calls.get())
        }

    @Test
    fun `a key file that is briefly unreadable does not stop later checks`() {
        val keyFile = Files.createTempFile("ciacola-test-key-", ".txt")
        try {
            Files.writeString(keyFile, "")
            withController(apiKey = keyFile.toString()) { controller, _, _ ->
                controller.awaitCredentialRefreshForTest()
                // The check still runs and says why it failed, instead of skipping silently.
                controller.checkSlide(this, 0)
                controller.awaitCopyCheckForTest()
                assertNotNull(controller.copyInsightsError)

                Files.writeString(keyFile, "file-token\n")
                controller.checkSlide(this, 0)
                controller.awaitCopyCheckForTest()
                assertNull(controller.copyInsightsError)
                assertTrue(controller.isModelConfigured)
            }
        } finally {
            Files.deleteIfExists(keyFile)
        }
    }

    @Test
    fun `a failed prompting helper is not run again, and the skipped check says why`() =
        withController(helper = FakeHelper(InsightsCommandOutput(1, "", "denied"))) { controller, helper, _ ->
            controller.checkSlide(this, 0)
            controller.awaitCopyCheckForTest()
            assertEquals(1, helper.calls.get())
            assertNotNull(controller.copyInsightsError)

            controller.checkSlide(this, 0)
            controller.awaitCopyCheckForTest()
            assertEquals(1, helper.calls.get())
            assertNotNull(controller.copyInsightsError, "A skipped check must not be silent")
        }

    @Test
    fun `a check started while presenting waits for Present to end`() = withController { controller, helper, _ ->
        controller.pauseForPresenting()
        controller.checkSlide(this, 0)
        controller.checkDeck(this)
        controller.awaitCopyCheckForTest()
        assertEquals(0, helper.calls.get())
        assertNull(controller.copyInsightsError)

        controller.resumeAfterPresenting(this)
        controller.awaitCopyCheckForTest()
        assertEquals(1, helper.calls.get())
        assertNull(controller.copyInsightsError)
    }

    @Test
    fun `a check queued before Present that fires during it runs no helper and shows no error`() {
        val release = CompletableDeferred<Unit>()
        withController(beforeResolve = release) { controller, helper, _ ->
            val presenting = AtomicBoolean(false)
            controller.credentialGate.bindPresentingSignal { presenting.get() }

            controller.checkSlide(this, 0)
            assertTrue(controller.isRunningCopyInsights)
            // Presenting starts (the live signal flips before the pause hook runs), then the queued
            // request reaches credential resolution.
            presenting.set(true)
            release.complete(Unit)
            controller.awaitCopyCheckForTest()
            assertEquals(0, helper.calls.get())
            assertNull(controller.copyInsightsError)

            // The pause hook runs, presenting ends, and the parked check runs once.
            controller.pauseForPresenting()
            presenting.set(false)
            controller.resumeAfterPresenting(this)
            controller.awaitCopyCheckForTest()
            assertEquals(1, helper.calls.get())
            assertNull(controller.copyInsightsError)
        }
    }

    @Test
    fun `a model list queued before Present runs no helper when it fires during Present`() = runBlocking {
        val helper = FakeHelper()
        val gate = InsightsCredentialGate()
        val transportCalls = AtomicInteger(0)
        val lister = InsightsModelLister(
            credentialResolver = InsightsCredentialResolver(env = { null }, commandRunner = helper, gate = gate),
            transport = { _, _, _ ->
                transportCalls.incrementAndGet()
                InsightsHttpTextResponse(200, """{"data":[{"id":"m"}]}""")
            },
        )
        val scope = CoroutineScope(SupervisorJob())
        try {
            val catalog = InsightsModelCatalog(scope = scope, debounceMs = 50L) { lister.listModels(it) }
            catalog.request(savedConfig)
            gate.setPresenting(true)
            catalog.awaitForTest()
            assertEquals(0, helper.calls.get())
            assertEquals(0, transportCalls.get())
        } finally {
            scope.cancel()
        }
    }
}

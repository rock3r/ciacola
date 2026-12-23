package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import dev.sebastiano.ciacola.inspector.lint.LintAuditScope
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule

class StudioInsightsControllerTest {
    @get:Rule
    val folders = TestFoldersRule()

    private fun testPaths(root: java.nio.file.Path) = CiacolaAppPaths(
        configDir = root.resolve("config"),
        cacheDir = root.resolve("cache"),
        logDir = root.resolve("logs"),
        dataDir = root.resolve("data"),
    )

    private fun sampleDeck(
        slideText: String = "Direct concrete technical point",
        notes: String? = null,
    ): DeckDocument = DeckDocument(
        id = "insights-controller-test",
        title = "Insights Controller Test",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Slide 1",
                beats = listOf(BeatSpec(notes = notes)),
                nodes = listOf(
                    NodeSpec(
                        id = "n-eyebrow",
                        frame = FrameSpec(x = 80.0, y = 40.0, w = 400.0, h = 40.0),
                        text = TextPayload(
                            value = RichTextValue.Plain("01 / STEP 1"),
                            style = "eyebrow",
                        ),
                    ),
                    NodeSpec(
                        id = "n-body",
                        frame = FrameSpec(x = 80.0, y = 140.0, w = 900.0, h = 120.0),
                        text = TextPayload(
                            value = RichTextValue.Plain(slideText),
                            style = "body",
                        ),
                    ),
                ),
            ),
        ),
    )

    private class FakeDecisionClient(
        private val failCalibration: Boolean = false,
        private val errorToThrow: Throwable? = null,
        private val gateDeferred: CompletableDeferred<Unit>? = null,
        private val failCheckIds: Set<String> = emptySet(),
        private val failWhenStateContains: Map<String, String> = emptyMap(),
    ) : SystemOneDecisionClient {
        val calls = AtomicInteger(0)
        val observedThreadNames = CopyOnWriteArrayList<String>()
        val observedStates = CopyOnWriteArrayList<Pair<String, JsonElement>>()
        private val battery = SlideCalibrationBatteryLoader.loadBundled()

        override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse {
            error("Not called directly by evaluator")
        }

        override suspend fun askAveraged(
            config: InsightsConfig,
            state: JsonElement,
            questionId: String,
            question: SystemOneQuestion,
            samples: Int,
        ): AveragedAnswer {
            observedThreadNames += Thread.currentThread().name
            observedStates += questionId to state
            calls.incrementAndGet()
            gateDeferred?.await()
            errorToThrow?.let { throw it }

            val check = battery.checkById(questionId)
            val matchedCalItem = check?.let { c ->
                battery.items.firstOrNull { item ->
                    item.checkId == questionId && item.toInput().toStateJson(c.inputKind) == state
                }
            }
            val needle = failWhenStateContains[questionId]
            val prob = when {
                matchedCalItem != null && check != null -> {
                    val wantProblem = (matchedCalItem.expected == Verdict.Fail) != failCalibration
                    val rawTrue = wantProblem == check.problemWhenTrue
                    if (rawTrue) 0.92 else 0.08
                }
                needle != null && needle in state.toString() -> {
                    val problemWhenTrue = check?.problemWhenTrue ?: true
                    if (problemWhenTrue) 0.92 else 0.08
                }
                questionId in failCheckIds -> {
                    val problemWhenTrue = check?.problemWhenTrue ?: true
                    if (problemWhenTrue) 0.92 else 0.08
                }
                else -> 0.10
            }
            return AveragedAnswer.Noul(
                questionId = questionId,
                probability = prob,
                samples = List(samples) { prob },
                reportedModels = listOf(config.model.ifBlank { "clef-flash" }),
            )
        }

        override fun close() = Unit
    }

    @Test
    fun `level switches update lintController structural flag and persist to insights_json`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-ctrl-level-")
        try {
            val paths = testPaths(tmp)
            val store = DeckDocumentStore(sampleDeck(), initialLoad = DeckLoadState.Loaded)
            val lint = DocumentDeckLintController(store)
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
            )

            assertEquals(InsightsLevel.Off, controller.level)
            assertFalse(lint.includeStructuralInsights)
            assertFalse(controller.showAppBarInsightsCount)
            assertFalse(controller.isModelConfigured)

            // Switch to Structure -> lint immediately includes structural insights when audited.
            controller.selectLevel(InsightsLevel.Structure)
            assertEquals(InsightsLevel.Structure, controller.level)
            assertTrue(lint.includeStructuralInsights)
            assertTrue(Files.isRegularFile(controller.configStore.configFile))
            assertEquals(InsightsLevel.Structure, controller.configStore.load().level)

            // Check deck populates structural insights and enables App Bar count visibility.
            lint.startFullDeckAudit(this).join()
            assertEquals(LintAuditScope.Deck, lint.auditScope)
            assertTrue(controller.showAppBarInsightsCount)

            // Switch back to Off -> hides Insights count and clears Insight issues while keeping errors/warnings.
            controller.selectLevel(InsightsLevel.Off)
            assertFalse(lint.includeStructuralInsights)
            assertFalse(controller.showAppBarInsightsCount)
            assertEquals(0, lint.insightCount)
            controller.close()
            lint.close()
        } finally {
            folders.deleteAfterTest(tmp)
        }
    }

    @Test
    fun `testConnection returns clean success or plain error and supports verdict cache clear`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-ctrl-testconn-")
        try {
            val paths = testPaths(tmp)
            val store = DeckDocumentStore(sampleDeck(), initialLoad = DeckLoadState.Loaded)
            val lint = DocumentDeckLintController(store)

            val okClient = FakeDecisionClient()
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = okClient,
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )

            controller.selectProvider(InsightsProviderKind.Local)
            controller.testConnection(this).join()
            val success = assertIs<InsightsTestConnectionState.Success>(controller.testConnectionState)
            assertEquals("Connected — checks are working", success.message)
            assertTrue(Files.isRegularFile(paths.logDir.resolve(INSIGHTS_LOG_FILE_NAME)))

            // Populate one cached verdict and verify clearVerdictCache resets it cleanly.
            val evaluator = SystemOneInsightsEvaluator(
                client = okClient,
                verdictCache = InsightsVerdictCache(paths),
                logger = InsightsLogger(paths),
            )
            evaluator.verdict(
                config = controller.config,
                checkId = SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER,
                input = SlideInsightsInput(slideText = "Zero per-token composables"),
                slideId = "s1",
            )
            controller.refreshCacheCount()
            assertTrue(controller.cacheEntryCount >= 1)
            controller.clearVerdictCache()
            assertEquals(0, controller.cacheEntryCount)
            assertNotNull(controller.cacheClearFeedback)

            // Failing transport surfaces plain-English error without percentages/scores.
            val errController = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = FakeDecisionClient(errorToThrow = SystemOneHttpException(401, "Unauthorized")),
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            errController.testConnection(this).join()
            val err = assertIs<InsightsTestConnectionState.Error>(errController.testConnectionState)
            assertTrue(err.message.contains("Authentication failed", ignoreCase = true))
            assertTrue(err.message.contains("insights.log"))

            controller.close()
            errController.close()
            lint.close()
        } finally {
            folders.deleteAfterTest(tmp)
        }
    }

    @Test
    fun `present mode pause cancels active copy check and resumes silently after exit`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-ctrl-pause-")
        try {
            val paths = testPaths(tmp)
            val gate = CompletableDeferred<Unit>()
            val client = FakeDecisionClient(
                gateDeferred = gate,
                failCheckIds = setOf(SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER),
            )
            val store = DeckDocumentStore(
                sampleDeck(slideText = "Certainly! Here is filler copy."),
                initialLoad = DeckLoadState.Loaded,
            )
            val lint = DocumentDeckLintController(store)
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = client,
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            controller.updateBackendSettings(
                provider = InsightsProviderKind.Local,
                endpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )
            controller.selectLevel(InsightsLevel.All)
            assertTrue(controller.isModelConfigured)

            // Pause before any copy work finishes, trigger checkDeck while paused -> queued for resume.
            controller.setPaused(true, this)
            lint.setPaused(true, this)
            controller.checkDeck(this)
            assertFalse(controller.isRunningCopyInsights)

            // Release gate, resume after presenting -> queued check resumes cleanly and adds CopyInsight issue.
            gate.complete(Unit)
            lint.setPaused(false, this)
            controller.setPaused(false, this)
            assertFalse(controller.isPaused)
            controller.awaitCopyCheckForTest()
            assertTrue(
                lint.issues.any { it.code == SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER },
                "Resumed checkDeck should populate copy insight issues once Present mode exits",
            )
            val engineCallsAfter = client.calls.get()
            assertTrue(engineCallsAfter > 0)

            controller.close()
            lint.close()
        } finally {
            folders.deleteAfterTest(tmp)
        }
    }

    @Test
    fun `showLogsButtonLabel matches platform conventions`() {
        assertEquals("Show logs in Finder", showLogsButtonLabel("Mac OS X"))
        assertEquals("Show logs in Explorer", showLogsButtonLabel("Windows 11"))
        assertEquals("Show logs in file manager", showLogsButtonLabel("Linux"))
    }

    @Test
    fun `isModelConfigured does not invoke blocking credential helpers synchronously`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-ctrl-cred-nonblocking-")
        try {
            val paths = testPaths(tmp)
            val store = DeckDocumentStore(sampleDeck(), initialLoad = DeckLoadState.Loaded)
            val lint = DocumentDeckLintController(store)
            val cmdCount = AtomicInteger(0)
            val helperStarted = java.util.concurrent.CountDownLatch(1)
            val releaseHelper = java.util.concurrent.CountDownLatch(1)
            val resolver = InsightsCredentialResolver(
                env = { null },
                commandRunner = InsightsCommandRunner { _, _ ->
                    cmdCount.incrementAndGet()
                    helperStarted.countDown()
                    releaseHelper.await()
                    InsightsCommandOutput(0, "op_resolved_secret\n", "")
                },
            )
            val backgroundExec = java.util.concurrent.Executors.newSingleThreadExecutor()
            val deferredDispatcher = backgroundExec.asCoroutineDispatcher()
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                credentialResolver = resolver,
                backgroundDispatcher = deferredDispatcher,
            )
            controller.updateBackendSettings(
                provider = InsightsProviderKind.TypeSafeJev,
                endpoint = DEFAULT_TYPESAFE_JEV_ENDPOINT,
                model = "",
                apiKey = "op://Private/Vault/item",
            )
            // Wait until background thread is blocked inside commandRunner, then assert caller thread
            // reads isModelConfigured immediately without waiting on releaseHelper or spawning more runs.
            assertTrue(helperStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertFalse(controller.isModelConfigured)
            assertFalse(controller.isModelConfigured)
            assertEquals(1, cmdCount.get())

            releaseHelper.countDown()
            controller.awaitCredentialRefreshForTest()
            assertEquals(1, cmdCount.get())
            assertTrue(controller.isModelConfigured)
            assertTrue(controller.isModelConfigured)
            assertEquals(1, cmdCount.get())

            val failResolver = InsightsCredentialResolver(
                env = { null },
                commandRunner = InsightsCommandRunner { _, _ ->
                    cmdCount.incrementAndGet()
                    InsightsCommandOutput(1, "", "op failed")
                },
            )
            val controller2 = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                credentialResolver = failResolver,
                backgroundDispatcher = Dispatchers.Unconfined,
            )
            controller2.updateBackendSettings(
                provider = InsightsProviderKind.TypeSafeJev,
                endpoint = DEFAULT_TYPESAFE_JEV_ENDPOINT,
                model = "",
                apiKey = "op://Missing/Vault/item",
            )
            controller2.awaitCredentialRefreshForTest()
            assertFalse(controller2.isModelConfigured)

            controller.close()
            controller2.close()
            backgroundExec.shutdownNow()
            lint.close()
        } finally {
            folders.deleteAfterTest(tmp)
        }
    }

    @Test
    fun `typesafe jev accepts empty model field and runs copy checks`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-ctrl-jev-nomodel-")
        try {
            val paths = testPaths(tmp)
            val store = DeckDocumentStore(
                sampleDeck(slideText = "Certainly! Here is filler."),
                initialLoad = DeckLoadState.Loaded,
            )
            val lint = DocumentDeckLintController(store)
            val client = FakeDecisionClient(failCheckIds = setOf(SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER))
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = client,
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            controller.updateBackendSettings(
                provider = InsightsProviderKind.TypeSafeJev,
                endpoint = DEFAULT_TYPESAFE_JEV_ENDPOINT,
                model = "",
                apiKey = "jev_literal_secret",
            )
            assertTrue(controller.isModelConfigured)

            controller.selectLevel(InsightsLevel.All)
            controller.checkDeck(this)
            controller.awaitCopyCheckForTest()

            assertTrue(
                lint.issues.any { it.code == SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER },
                "TypeSafe Jev without explicit model should still execute copy insights",
            )
            assertTrue(client.calls.get() > 0)

            controller.close()
            lint.close()
        } finally {
            folders.deleteAfterTest(tmp)
        }
    }

    @Test
    fun `selecting Off invalidates running structural audit and audit completion preserves copy insights`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-ctrl-races-")
        try {
            val paths = testPaths(tmp)
            val multiSlideDeck = DeckDocument(
                id = "race-deck",
                title = "Race Deck",
                slides = List(12) { idx ->
                    SlideSpec(
                        id = "s$idx",
                        title = "Slide $idx",
                        beats = listOf(BeatSpec()),
                        nodes = listOf(
                            NodeSpec(
                                id = "n-$idx-body",
                                frame = FrameSpec(x = 80.0, y = 140.0, w = 900.0, h = 120.0),
                                text = TextPayload(
                                    value = RichTextValue.Plain("Certainly! Wordy body on slide $idx."),
                                    style = "body",
                                ),
                            ),
                        ),
                    )
                },
            )
            val store = DeckDocumentStore(multiSlideDeck, initialLoad = DeckLoadState.Loaded)
            val lint = DocumentDeckLintController(store)
            val client = FakeDecisionClient(failCheckIds = setOf(SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER))
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = client,
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            controller.updateBackendSettings(
                provider = InsightsProviderKind.Local,
                endpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )

            // 1. Start structural + copy check in All mode using tiny slice budget so copy check
            // completes before the full-deck structural pass finishes.
            controller.selectLevel(InsightsLevel.All)
            val auditJob = lint.startFullDeckAudit(this, sliceBudgetMs = 0.0)
            controller.checkDeck(this)
            controller.awaitCopyCheckForTest()
            assertTrue(
                lint.issues.any { it.source == dev.sebastiano.ciacola.inspector.lint.DocumentLintSource.CopyInsight },
                "Copy insights should populate before or alongside structural audit",
            )
            auditJob.join()
            assertTrue(
                lint.issues.any { it.source == dev.sebastiano.ciacola.inspector.lint.DocumentLintSource.CopyInsight },
                "Structural full-deck audit completion must preserve published CopyInsight issues",
            )

            // 2. Start a full-deck audit in Structure mode, then switch to Off while it runs ->
            // structural insights must remain 0 even after the audit pass settles.
            controller.selectLevel(InsightsLevel.Structure)
            val inFlight = lint.startFullDeckAudit(this, sliceBudgetMs = 0.0)
            controller.selectLevel(InsightsLevel.Off, scope = this)
            inFlight.join()
            assertEquals(0, lint.insightCount)

            controller.close()
            lint.close()
        } finally {
            folders.deleteAfterTest(tmp)
        }
    }

    @Test
    fun `testConnection and checkDeck execute evaluator calls on backgroundDispatcher instead of caller UI thread`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-ctrl-bgthread-")
        val uiThreadExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-ui-dispatcher") }
        val bgThreadExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-bg-insights-dispatcher") }
        val uiDispatcher = uiThreadExecutor.asCoroutineDispatcher()
        val bgDispatcher = bgThreadExecutor.asCoroutineDispatcher()
        try {
            val paths = testPaths(tmp)
            val store = DeckDocumentStore(
                sampleDeck(slideText = "Certainly! Here is filler."),
                initialLoad = DeckLoadState.Loaded,
            )
            val lint = DocumentDeckLintController(store)
            val client = FakeDecisionClient(failCheckIds = setOf(SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER))
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = client,
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
                backgroundDispatcher = bgDispatcher,
            )
            controller.updateBackendSettings(
                provider = InsightsProviderKind.Local,
                endpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )
            controller.selectLevel(InsightsLevel.All)

            val uiJob = kotlinx.coroutines.SupervisorJob()
            val uiScope = kotlinx.coroutines.CoroutineScope(uiDispatcher + uiJob)
            controller.testConnection(uiScope).join()
            assertTrue(client.observedThreadNames.isNotEmpty())
            assertTrue(
                client.observedThreadNames.all {
                    it.startsWith("test-bg-insights-dispatcher") && !it.startsWith("test-ui-dispatcher")
                },
                "Expected testConnection evaluator calls on backgroundDispatcher, saw ${client.observedThreadNames}",
            )

            client.observedThreadNames.clear()
            controller.checkDeck(uiScope)
            controller.awaitCopyCheckForTest()
            assertTrue(client.observedThreadNames.isNotEmpty())
            assertTrue(
                client.observedThreadNames.all {
                    it.startsWith("test-bg-insights-dispatcher") && !it.startsWith("test-ui-dispatcher")
                },
                "Expected checkDeck evaluator calls on backgroundDispatcher, saw ${client.observedThreadNames}",
            )

            // checkDeck records a trend snapshot under the temp dir once its audit settles: wait for
            // that write before deleting the dir.
            uiJob.complete()
            kotlinx.coroutines.withTimeout(30_000) { uiJob.join() }
            controller.close()
            lint.close()
        } finally {
            uiThreadExecutor.shutdownNow()
            bgThreadExecutor.shutdownNow()
            folders.deleteAfterTest(tmp)
        }
    }

    @Test
    fun `evaluateDocumentCopyInsights resolves Build_Change across beats, skips invisible nodes, and reports finding beat`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-ctrl-beats-")
        try {
            val paths = testPaths(tmp)
            val doc = DeckDocument(
                id = "beats-copy-test",
                title = "Beats Copy Test",
                slides = listOf(
                    SlideSpec(
                        id = "s1",
                        title = "Multi-beat slide",
                        beats = listOf(
                            BeatSpec(notes = "Mention crisp baseline metric."),
                            BeatSpec(notes = "Repeat beat-1 transformed copy verbatim."),
                        ),
                        nodes = listOf(
                            NodeSpec(
                                id = "morphing-body",
                                frame = FrameSpec(x = 80.0, y = 140.0, w = 900.0, h = 120.0),
                                text = TextPayload(
                                    value = RichTextValue.Plain("Crisp beat-0 headline"),
                                    style = "body",
                                ),
                                builds = listOf(
                                    Build.Change(
                                        beat = 1,
                                        set = buildJsonObject {
                                            put(
                                                "text",
                                                buildJsonObject {
                                                    put("value", JsonPrimitive("BEAT1_FILLER_TRANSFORMED"))
                                                },
                                            )
                                        },
                                    ),
                                ),
                            ),
                            NodeSpec(
                                id = "hidden-node",
                                opacity = 0.0,
                                frame = FrameSpec(x = 80.0, y = 300.0, w = 900.0, h = 80.0),
                                text = TextPayload(
                                    value = RichTextValue.Plain("INVISIBLE_SHOULD_SKIP"),
                                    style = "body",
                                ),
                            ),
                        ),
                    ),
                ),
            )
            val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
            val lint = DocumentDeckLintController(store)
            val client = FakeDecisionClient(
                failWhenStateContains = mapOf(
                    SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER to "BEAT1_FILLER_TRANSFORMED",
                    SlideInsightCheckIds.NOTES_VERBATIM_REDUNDANCY to "BEAT1_FILLER_TRANSFORMED",
                ),
            )
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = client,
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            controller.updateBackendSettings(
                provider = InsightsProviderKind.Local,
                endpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )
            controller.selectLevel(InsightsLevel.All)
            controller.checkDeck(this)
            controller.awaitCopyCheckForTest()

            val copyIssues = lint.issues.filter { it.source == DocumentLintSource.CopyInsight }
            val nodeIssue = copyIssues.firstOrNull {
                it.nodeId == "morphing-body" && it.code == SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER
            }
            assertNotNull(nodeIssue, "Expected CopyInsight for Build.Change text introduced at beat 1")
            assertEquals(1, nodeIssue.beatIndex, "Finding must be reported at the beat where Build.Change introduces the text")

            val notesIssue = copyIssues.firstOrNull {
                it.code == SlideInsightCheckIds.NOTES_VERBATIM_REDUNDANCY
            }
            assertNotNull(notesIssue, "Expected speaker-notes CopyInsight evaluated against beat-1 resolved text")
            assertEquals(1, notesIssue.beatIndex)

            assertTrue(
                client.observedStates.none { (_, state) -> "INVISIBLE_SHOULD_SKIP" in state.toString() },
                "Permanently transparent text nodes must be excluded from copy evaluation",
            )
            assertTrue(
                client.observedStates.any { (_, state) -> "Crisp beat-0 headline" in state.toString() },
                "Beat 0 text should still be evaluated",
            )

            controller.close()
            lint.close()
        } finally {
            folders.deleteAfterTest(tmp)
        }
    }

    @Test
    fun `failed copy check surfaces error and drops stale copy insights for target scope`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-ctrl-copy-err-")
        try {
            val paths = testPaths(tmp)
            val store = DeckDocumentStore(
                sampleDeck(slideText = "Certainly! Stale filler."),
                initialLoad = DeckLoadState.Loaded,
            )
            val lint = DocumentDeckLintController(store)
            var shouldFail = false
            val client = object : SystemOneDecisionClient {
                private val delegate = FakeDecisionClient(failCheckIds = setOf(SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER))
                override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse =
                    delegate.ask(config, request)

                override suspend fun askAveraged(
                    config: InsightsConfig,
                    state: JsonElement,
                    questionId: String,
                    question: SystemOneQuestion,
                    samples: Int,
                ): AveragedAnswer {
                    if (shouldFail) throw SystemOneHttpException(503, "Service Unavailable")
                    return delegate.askAveraged(config, state, questionId, question, samples)
                }

                override fun close() = delegate.close()
            }
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = client,
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            controller.updateBackendSettings(
                provider = InsightsProviderKind.Local,
                endpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )
            controller.selectLevel(InsightsLevel.All)
            controller.checkDeck(this)
            controller.awaitCopyCheckForTest()
            assertNull(controller.copyInsightsError)
            assertTrue(lint.issues.any { it.source == DocumentLintSource.CopyInsight })

            // Now fail the subsequent deck check with uncached calibration/check (clear session cache).
            controller.updateBackendSettings(samples = 2)
            controller.clearVerdictCache()
            shouldFail = true
            controller.checkDeck(this)
            controller.awaitCopyCheckForTest()

            assertNotNull(controller.copyInsightsError)
            assertTrue(controller.hasCopyInsightsError)
            assertTrue(
                lint.issues.none { it.source == DocumentLintSource.CopyInsight },
                "Failed full-deck copy check must clear stale CopyInsight issues instead of leaving them looking current",
            )

            controller.close()
            lint.close()
        } finally {
            folders.deleteAfterTest(tmp)
        }
    }

    @Test
    fun `changing backend settings while testConnection is running discards old connection outcome`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-ctrl-testconn-race-")
        try {
            val paths = testPaths(tmp)
            val store = DeckDocumentStore(sampleDeck(), initialLoad = DeckLoadState.Loaded)
            val lint = DocumentDeckLintController(store)
            val gate = CompletableDeferred<Unit>()
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                // A fake helper that never resolves: tests must not start the real `op` CLI.
                credentialResolver = InsightsCredentialResolver(
                    env = { null },
                    commandRunner = InsightsCommandRunner { _, _ -> InsightsCommandOutput(1, "", "not signed in") },
                ),
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = FakeDecisionClient(gateDeferred = gate),
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            controller.updateBackendSettings(
                provider = InsightsProviderKind.TypeSafeJev,
                endpoint = "https://old.example/v1/systemone",
                model = "",
                apiKey = "op://Old/Secret/token",
            )

            val job = controller.testConnection(this)
            // Let testConnection reach gate.await() on backgroundDispatcher.
            kotlinx.coroutines.yield()
            assertEquals(InsightsTestConnectionState.Testing, controller.testConnectionState)

            // Switch backend settings while testConnection is in flight.
            controller.updateBackendSettings(
                provider = InsightsProviderKind.Custom,
                endpoint = "https://new.example/v1/systemone",
                model = "new-model",
                apiKey = "op://New/Missing/token",
            )
            assertEquals(InsightsTestConnectionState.Idle, controller.testConnectionState)
            assertFalse(controller.isModelConfigured, "External credential on new backend is not yet verified")

            gate.complete(Unit)
            job.join()

            assertEquals(
                InsightsTestConnectionState.Idle,
                controller.testConnectionState,
                "Old testConnection outcome must not overwrite state after backend settings change",
            )
            assertFalse(
                controller.isModelConfigured,
                "Old testConnection must not mark the new backend's external credential verified",
            )

            controller.close()
            lint.close()
        } finally {
            folders.deleteAfterTest(tmp)
        }
    }

    @Test
    fun `cancelActiveChecks stops both structural deck audit and in-flight copy check`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-ctrl-cancel-all-")
        try {
            val paths = testPaths(tmp)
            val store = DeckDocumentStore(
                sampleDeck(slideText = "Certainly! Filler copy."),
                initialLoad = DeckLoadState.Loaded,
            )
            val lint = DocumentDeckLintController(store)
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = object : SystemOneDecisionClient {
                            private val delegate = FakeDecisionClient(
                                failCheckIds = setOf(SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER),
                            )

                            override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse =
                                delegate.ask(config, request)

                            override suspend fun askAveraged(
                                config: InsightsConfig,
                                state: JsonElement,
                                questionId: String,
                                question: SystemOneQuestion,
                                samples: Int,
                            ): AveragedAnswer {
                                started.complete(Unit)
                                gate.await()
                                return delegate.askAveraged(config, state, questionId, question, samples)
                            }

                            override fun close() = delegate.close()
                        },
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            controller.updateBackendSettings(
                provider = InsightsProviderKind.Local,
                endpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )
            controller.selectLevel(InsightsLevel.All)

            controller.checkDeck(this)
            started.await()
            assertTrue(controller.isRunningCopyInsights)

            controller.cancelActiveChecks()
            gate.complete(Unit)
            controller.awaitCopyCheckForTest()

            assertFalse(controller.isRunningCopyInsights)
            assertFalse(lint.isAuditing)
            assertTrue(
                lint.issues.none { it.source == DocumentLintSource.CopyInsight },
                "Cancelled check must not publish copy insight findings",
            )

            controller.close()
            lint.close()
        } finally {
            folders.deleteAfterTest(tmp)
        }
    }

    @Test
    fun `changing backend settings cancels in-flight copy check and prevents findings or errors from previous backend`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-ctrl-copy-config-race-")
        try {
            val paths = testPaths(tmp)
            val store = DeckDocumentStore(
                sampleDeck(slideText = "Certainly! Here is filler copy."),
                initialLoad = DeckLoadState.Loaded,
            )
            val lint = DocumentDeckLintController(store)
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = object : SystemOneDecisionClient {
                            private val delegate = FakeDecisionClient(
                                failCheckIds = setOf(SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER),
                            )

                            override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse =
                                delegate.ask(config, request)

                            override suspend fun askAveraged(
                                config: InsightsConfig,
                                state: JsonElement,
                                questionId: String,
                                question: SystemOneQuestion,
                                samples: Int,
                            ): AveragedAnswer {
                                started.complete(Unit)
                                gate.await()
                                return delegate.askAveraged(config, state, questionId, question, samples)
                            }

                            override fun close() = delegate.close()
                        },
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            controller.updateBackendSettings(
                provider = InsightsProviderKind.Local,
                endpoint = "http://127.0.0.1:18080/v1/systemone",
                model = "old-model",
            )
            controller.selectLevel(InsightsLevel.All)

            controller.checkDeck(this)
            started.await()
            assertTrue(controller.isRunningCopyInsights)

            // Switch backend settings mid-flight -> old copy check must stop and never publish results/errors.
            controller.updateBackendSettings(
                provider = InsightsProviderKind.Custom,
                endpoint = "http://127.0.0.1:19090/v1/systemone",
                model = "new-model",
            )
            gate.complete(Unit)
            controller.awaitCopyCheckForTest()

            assertFalse(controller.isRunningCopyInsights)
            assertNull(controller.copyInsightsError)
            assertTrue(
                lint.issues.none { it.source == DocumentLintSource.CopyInsight },
                "Stale copy check from previous backend must not publish CopyInsight issues",
            )

            controller.close()
            lint.close()
        } finally {
            folders.deleteAfterTest(tmp)
        }
    }

    @Test
    fun `editing flagged copy invalidates its CopyInsight on re-lint while in-flight obsolete copy check does not republish`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-ctrl-content-invalidation-")
        try {
            val paths = testPaths(tmp)
            val twoSlideDoc = DeckDocument(
                id = "invalidation-doc",
                title = "Invalidation Doc",
                slides = listOf(
                    SlideSpec(
                        id = "s1",
                        title = "Slide 1",
                        beats = listOf(BeatSpec()),
                        nodes = listOf(
                            NodeSpec(
                                id = "n1",
                                frame = FrameSpec(x = 80.0, y = 140.0, w = 900.0, h = 120.0),
                                text = TextPayload(
                                    value = RichTextValue.Plain("Certainly! Filler on slide 1."),
                                    style = "body",
                                ),
                            ),
                        ),
                    ),
                    SlideSpec(
                        id = "s2",
                        title = "Slide 2",
                        beats = listOf(BeatSpec()),
                        nodes = listOf(
                            NodeSpec(
                                id = "n2",
                                frame = FrameSpec(x = 80.0, y = 140.0, w = 900.0, h = 120.0),
                                text = TextPayload(
                                    value = RichTextValue.Plain("Certainly! Filler on slide 2."),
                                    style = "body",
                                ),
                            ),
                        ),
                    ),
                ),
            )
            val store = DeckDocumentStore(twoSlideDoc, initialLoad = DeckLoadState.Loaded)
            val lint = DocumentDeckLintController(store)
            val client = FakeDecisionClient(
                failCheckIds = setOf(SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER),
            )
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = client,
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            controller.updateBackendSettings(
                provider = InsightsProviderKind.Local,
                endpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )
            controller.selectLevel(InsightsLevel.All)
            controller.checkDeck(this)
            controller.awaitCopyCheckForTest()

            assertTrue(lint.issues.any { it.slideId == "s1" && it.source == DocumentLintSource.CopyInsight })
            assertTrue(lint.issues.any { it.slideId == "s2" && it.source == DocumentLintSource.CopyInsight })

            // Edit flagged node text on slide 1 and re-lint slide 1 -> s1 CopyInsight is invalidated, s2 preserved.
            assertTrue(
                store.edit("Rewrite slide 1 copy") { doc ->
                    doc.copy(
                        slides = doc.slides.map { s ->
                            if (s.id != "s1") s
                            else s.copy(
                                nodes = s.nodes.map { n ->
                                    if (n.id != "n1") n
                                    else n.copy(text = n.text?.copy(value = RichTextValue.Plain("Direct concrete phrasing.")))
                                },
                            )
                        },
                    )
                },
            )
            lint.lintSlideNow(slideIndex = 0)
            assertTrue(
                lint.issues.none { it.slideId == "s1" && it.source == DocumentLintSource.CopyInsight },
                "Changed copy on slide 1 must invalidate its stale CopyInsight after lintSlideNow",
            )
            assertTrue(
                lint.issues.any { it.slideId == "s2" && it.source == DocumentLintSource.CopyInsight },
                "Unchanged copy on slide 2 should stay preserved across slide 1 re-lint",
            )

            // Also verify an in-flight copy check started before a document edit cannot publish obsolete findings.
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val racingController = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = object : SystemOneDecisionClient {
                            private val delegate = FakeDecisionClient(
                                failCheckIds = setOf(SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER),
                            )

                            override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse =
                                delegate.ask(config, request)

                            override suspend fun askAveraged(
                                config: InsightsConfig,
                                state: JsonElement,
                                questionId: String,
                                question: SystemOneQuestion,
                                samples: Int,
                            ): AveragedAnswer {
                                started.complete(Unit)
                                gate.await()
                                return delegate.askAveraged(config, state, questionId, question, samples)
                            }

                            override fun close() = delegate.close()
                        },
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            racingController.updateBackendSettings(
                provider = InsightsProviderKind.Local,
                endpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )
            racingController.selectLevel(InsightsLevel.All)
            racingController.checkSlide(this, slideIndex = 1)
            started.await()

            // Remove slide 2's flagged node before the in-flight copy check completes.
            assertTrue(
                store.edit("Delete flagged node on slide 2") { doc ->
                    doc.copy(
                        slides = doc.slides.map { s ->
                            if (s.id != "s2") s else s.copy(nodes = emptyList())
                        },
                    )
                },
            )
            lint.lintSlideNow(slideIndex = 1)
            assertTrue(lint.issues.none { it.slideId == "s2" && it.source == DocumentLintSource.CopyInsight })

            gate.complete(Unit)
            racingController.awaitCopyCheckForTest()

            assertTrue(
                lint.issues.none { it.slideId == "s2" && it.source == DocumentLintSource.CopyInsight },
                "In-flight copy check from obsolete document revision must not republish findings for deleted text",
            )

            racingController.close()
            controller.close()
            lint.close()
        } finally {
            folders.deleteAfterTest(tmp)
        }
    }

    @Test
    fun `explicitly tested or saved default local configuration survives restart while level-only saves do not`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-ctrl-default-local-restart-")
        try {
            val paths = testPaths(tmp)
            val store = DeckDocumentStore(
                sampleDeck(slideText = "Certainly! Filler copy."),
                initialLoad = DeckLoadState.Loaded,
            )
            val lint1 = DocumentDeckLintController(store)

            // 1. Fresh install with only level = Structure/All persisted on disk -> still unconfigured.
            val firstController = StudioInsightsController(
                lintController = lint1,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = FakeDecisionClient(
                            failCheckIds = setOf(SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER),
                        ),
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            assertFalse(firstController.isModelConfigured)
            firstController.selectLevel(InsightsLevel.All)
            assertFalse(
                firstController.isModelConfigured,
                "Switching Hector level alone without confirming backend must stay unconfigured",
            )

            // 2. User confirms/tests the default Local server (http://localhost:11434/v1/systemone + clef-flash).
            firstController.testConnection(this).join()
            assertIs<InsightsTestConnectionState.Success>(firstController.testConnectionState)
            assertTrue(firstController.isModelConfigured)
            firstController.close()
            lint1.close()

            // 3. Reload into a fresh controller (simulating Studio restart with session state reset).
            val lint2 = DocumentDeckLintController(store)
            val restartedClient = FakeDecisionClient(
                failCheckIds = setOf(SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER),
            )
            val restartedController = StudioInsightsController(
                lintController = lint2,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = restartedClient,
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            assertEquals(InsightsTestConnectionState.Idle, restartedController.testConnectionState)
            assertTrue(
                restartedController.isModelConfigured,
                "Saved default Local configuration should stay configured across restart",
            )

            restartedController.checkDeck(this)
            restartedController.awaitCopyCheckForTest()
            assertTrue(restartedClient.calls.get() > 0, "Restarted deck check must invoke copy checks")
            assertTrue(
                lint2.issues.any { it.code == SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER },
                "Restarted copy check must publish CopyInsight findings without re-running Test connection",
            )

            restartedController.close()
            lint2.close()
        } finally {
            folders.deleteAfterTest(tmp)
        }
    }
}

@file:OptIn(ExperimentalPathApi::class)

package dev.sebastiano.ciacola.inspector.insights

import com.sun.net.httpserver.HttpServer
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineCapability
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private class MockEngineRequest(
    val url: String,
    val method: String,
    val authorization: String?,
    val bodyText: String,
)

private class MockHttpEngine(
    private val handler: suspend (MockEngineRequest) -> HttpResponseSpec,
) : HttpClientEngineBase("mock-systemone") {

    data class HttpResponseSpec(
        val status: HttpStatusCode = HttpStatusCode.OK,
        val body: String,
        val headers: Headers = Headers.build {
            append(HttpHeaders.ContentType, ContentType.Application.Json.toString())
        },
    )

    override val config: HttpClientEngineConfig = HttpClientEngineConfig()

    override val supportedCapabilities: Set<HttpClientEngineCapability<*>> =
        setOf(HttpTimeoutCapability)

    val recordedRequests = mutableListOf<MockEngineRequest>()

    @OptIn(InternalAPI::class)
    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val bodyBytes = when (val content = data.body) {
            is OutgoingContent.ByteArrayContent -> content.bytes()
            else -> ByteArray(0)
        }
        val req = MockEngineRequest(
            url = data.url.toString(),
            method = data.method.value,
            authorization = data.headers[HttpHeaders.Authorization],
            bodyText = bodyBytes.toString(StandardCharsets.UTF_8),
        )
        synchronized(recordedRequests) {
            recordedRequests += req
        }
        val spec = handler(req)
        return HttpResponseData(
            statusCode = spec.status,
            requestTime = GMTDate(),
            headers = spec.headers,
            version = HttpProtocolVersion.HTTP_1_1,
            body = ByteReadChannel(spec.body.toByteArray(StandardCharsets.UTF_8)),
            callContext = callContext(),
        )
    }
}

class SystemOneClientAndEvaluatorTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun testPaths(root: java.nio.file.Path): CiacolaAppPaths = CiacolaAppPaths(
        configDir = root.resolve("config"),
        cacheDir = root.resolve("cache"),
        logDir = root.resolve("logs"),
        dataDir = root.resolve("data"),
    )

    private fun calibrationTruthResponse(
        battery: SlideCalibrationBattery,
        requestBody: String,
        cloudflareEnvelope: Boolean = false,
        overrideProbabilityForItem: ((SlideCalibrationItem, SlideCheckDefinition) -> Double)? = null,
    ): String {
        val reqObj = json.parseToJsonElement(requestBody).jsonObject
        val questionsObj = reqObj["questions"]!!.jsonObject
        val qid = questionsObj.keys.single()
        val stateEl = reqObj["state"]!!
        val check = battery.checkById(qid)!!

        val matchedItem = battery.items.firstOrNull { item ->
            item.checkId == qid && item.toInput().toStateJson(check.inputKind) == stateEl
        }
        val probTrue = if (matchedItem != null && overrideProbabilityForItem != null) {
            overrideProbabilityForItem(matchedItem, check)
        } else if (matchedItem != null) {
            val wantPass = matchedItem.expected == Verdict.Pass
            if (check.problemWhenTrue) {
                if (wantPass) 0.08 else 0.92
            } else {
                if (wantPass) 0.92 else 0.08
            }
        } else {
            val stateText = stateEl.toString()
            when {
                "AMBIGUOUS_COPY" in stateText -> 0.50
                "BAD_COPY" in stateText -> if (check.problemWhenTrue) 0.91 else 0.09
                else -> if (check.problemWhenTrue) 0.07 else 0.93
            }
        }
        val modelName = (reqObj["model"] as? JsonPrimitive)?.content ?: "mock-systemone"
        val core = """{"model":"$modelName","answers":{"$qid":{"type":"noul","noul":$probTrue}},"usage":{"input_tokens":42,"output_tokens":0}}"""
        return if (cloudflareEnvelope) {
            """{"result":$core,"success":true,"errors":[],"messages":[]}"""
        } else {
            core
        }
    }

    @Test
    fun `client supports local keyless typesafe jev cloudflare envelope and custom endpoints`() = runBlocking<Unit> {
        val engine = MockHttpEngine { req ->
            when {
                req.url == "http://127.0.0.1:11434/v1/systemone" -> {
                    assertEquals(null, req.authorization, "Local loopback must not send auth header")
                    MockHttpEngine.HttpResponseSpec(
                        body = """{"model":"clef-flash","answers":{"q":{"type":"noul","noul":0.12}},"usage":{"input_tokens":18,"output_tokens":0}}""",
                    )
                }
                req.url == "https://api.typesafe.ai/v1/systemone" -> {
                    assertEquals("Bearer jev_secret", req.authorization)
                    MockHttpEngine.HttpResponseSpec(
                        body = """{"model":"jev-1","answers":{"q":{"type":"noul","noul":0.87}},"usage":{"input_tokens":20,"output_tokens":0}}""",
                    )
                }
                req.url == "https://api.cloudflare.com/client/v4/accounts/acct123/ai/run/@cf/cloudflare/clef-flash" -> {
                    assertEquals("Bearer cf_secret", req.authorization)
                    val parsed = json.parseToJsonElement(req.bodyText).jsonObject
                    assertEquals("clef-flash", parsed["model"]?.jsonPrimitive?.content)
                    MockHttpEngine.HttpResponseSpec(
                        body = """{"result":{"model":"clef-flash","answers":{"q":{"type":"noul","noul":0.64}},"usage":{"input_tokens":31,"output_tokens":0}},"success":true,"errors":[],"messages":[]}""",
                    )
                }
                req.url == "https://decisions.example.org/custom-eval" -> {
                    assertEquals("Bearer custom_secret", req.authorization)
                    MockHttpEngine.HttpResponseSpec(
                        body = """{"model":"laya-1","answers":{"q":{"type":"choice","choice":"headline","probabilities":{"headline":0.94,"prose":0.06},"confidence":0.88}}}""",
                    )
                }
                else -> MockHttpEngine.HttpResponseSpec(status = HttpStatusCode.NotFound, body = """{"error":"unexpected ${req.url}"}""")
            }
        }

        val resolver = InsightsCredentialResolver(env = { null })
        SystemOneClient(engine = engine, credentialResolver = resolver).use { client ->
            val qNoul = mapOf("q" to SystemOneQuestion.Noul("Is this filler?"))

            val localRes = client.ask(
                InsightsConfig(
                    provider = InsightsProviderKind.Local,
                    endpoint = "http://127.0.0.1:11434",
                    model = "clef-flash",
                ),
                SystemOneRequest.forText("Crisp headline", qNoul),
            )
            assertEquals(0.12, (localRes.answers["q"] as SystemOneAnswer.Noul).noul, 1e-6)

            val jevRes = client.ask(
                InsightsConfig(
                    provider = InsightsProviderKind.TypeSafeJev,
                    endpoint = DEFAULT_TYPESAFE_JEV_ENDPOINT,
                    apiKey = "jev_secret",
                ),
                SystemOneRequest.forText("Certainly! Here are 5 tips", qNoul),
            )
            assertEquals(0.87, (jevRes.answers["q"] as SystemOneAnswer.Noul).noul, 1e-6)

            val cfRes = client.ask(
                InsightsConfig(
                    provider = InsightsProviderKind.CloudflareWorkersAi,
                    endpoint = "https://api.cloudflare.com/client/v4/accounts/acct123/ai/run",
                    model = "@cf/cloudflare/clef-flash",
                    apiKey = "cf_secret",
                ),
                SystemOneRequest.forText("Text", qNoul),
            )
            assertEquals(0.64, (cfRes.answers["q"] as SystemOneAnswer.Noul).noul, 1e-6)

            val customRes = client.ask(
                InsightsConfig(
                    provider = InsightsProviderKind.Custom,
                    endpoint = "https://decisions.example.org/custom-eval",
                    model = "laya-1",
                    apiKey = "custom_secret",
                ),
                SystemOneRequest.forText(
                    "Short headline",
                    mapOf("q" to SystemOneQuestion.Choice("Classify", mapOf("headline" to null, "prose" to null))),
                ),
            )
            val choice = customRes.answers["q"] as SystemOneAnswer.Choice
            assertEquals("headline", choice.choice)
            assertEquals(0.94, choice.probabilities["headline"]!!, 1e-6)
        }
    }

    @Test
    fun `cloudflare error envelope and non-2xx responses fail with typed exceptions`() = runBlocking<Unit> {
        val engine = MockHttpEngine { req ->
            when {
                "cf-err" in req.url -> MockHttpEngine.HttpResponseSpec(
                    body = """{"result":null,"success":false,"errors":[{"code":7000,"message":"Invalid Workers AI token"}]}""",
                )
                else -> MockHttpEngine.HttpResponseSpec(
                    status = HttpStatusCode.ServiceUnavailable,
                    body = """{"detail":"the inference engine is busy"}""",
                )
            }
        }
        SystemOneClient(engine = engine, credentialResolver = InsightsCredentialResolver(env = { null })).use { client ->
            val req = SystemOneRequest.forText("Slide", mapOf("q" to SystemOneQuestion.Noul("Test?")))
            val cfErr = assertFailsWith<SystemOneProtocolException> {
                client.ask(
                    InsightsConfig(
                        provider = InsightsProviderKind.CloudflareWorkersAi,
                        endpoint = "https://api.cloudflare.com/client/v4/accounts/cf-err/ai/run/@cf/cloudflare/clef-flash",
                        apiKey = "tok",
                    ),
                    req,
                )
            }
            assertTrue("Invalid Workers AI token" in cfErr.message.orEmpty())

            val httpErr = assertFailsWith<SystemOneHttpException> {
                client.ask(
                    InsightsConfig(
                        provider = InsightsProviderKind.Local,
                        endpoint = "http://localhost:11434/v1/systemone",
                    ),
                    req,
                )
            }
            assertEquals(503, httpErr.statusCode)
            assertTrue("busy" in httpErr.message.orEmpty())
        }
    }

    @Test
    fun `a server error that quotes the slide text is not logged`() = runBlocking<Unit> {
        val root = Files.createTempDirectory("ciacola-systemone-log-")
        try {
            val logger = InsightsLogger(testPaths(root))
            val engine = MockHttpEngine {
                MockHttpEngine.HttpResponseSpec(
                    status = HttpStatusCode.UnprocessableEntity,
                    body = """{"detail":[{"msg":"Input is too long","input":"placeholder slide text"}]}""",
                )
            }
            SystemOneClient(
                engine = engine,
                credentialResolver = InsightsCredentialResolver(env = { null }),
                logger = logger,
            ).use { client ->
                val request = SystemOneRequest.forText("placeholder slide text", mapOf("q" to SystemOneQuestion.Noul("Test?")))
                assertFailsWith<SystemOneHttpException> { client.ask(InsightsConfig.Default, request) }
            }

            val log = Files.readString(logger.logFile)
            assertTrue("SystemOne HTTP 422" in log, log)
            assertFalse("placeholder slide text" in log, log)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `real okhttp transport handles loopback server timeouts and coroutine cancellation`() {
        runBlocking {
            // The server never races the client's deadlines. A request that must succeed gets a
            // deadline far beyond the server delay, and a request that must time out or be cancelled
            // talks to a handler that never answers. A loaded machine can only make the test slower;
            // it cannot flip an outcome. The one deadline the test cannot raise is the client's fixed
            // 5 s TCP connect timeout, which a loopback connect can miss on a heavily loaded machine,
            // so requests that must succeed retry a connect timeout (and nothing else).
            val releaseHungRequests = CountDownLatch(1)
            val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
            val executor = Executors.newCachedThreadPool()
            server.executor = executor
            server.createContext("/v1/systemone") { exchange ->
                val body = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
                if ("NEVER_ANSWER" in body) {
                    releaseHungRequests.await(SERVER_HANG_LIMIT_MS, TimeUnit.MILLISECONDS)
                    exchange.close()
                    return@createContext
                }
                if ("SLOWER_THAN_DEFAULT_TIMEOUT" in body) {
                    // Answer strictly after the client's 500 ms constructor default has passed.
                    Thread.sleep(SLOW_ANSWER_DELAY_MS)
                }
                val resp = """{"model":"local-laya","answers":{"q":{"type":"noul","noul":0.22}},"usage":{"input_tokens":10,"output_tokens":0}}"""
                    .toByteArray(StandardCharsets.UTF_8)
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, resp.size.toLong())
                exchange.responseBody.use { it.write(resp) }
            }
            server.start()
            try {
                val endpoint = "http://127.0.0.1:${server.address.port}/v1/systemone"
                SystemOneClient(
                    defaultTimeoutMs = 500L,
                    credentialResolver = InsightsCredentialResolver(env = { null }),
                ).use { client ->
                    // A generous deadline: these requests must succeed however slow the machine is.
                    val okConfig = InsightsConfig(
                        provider = InsightsProviderKind.Local,
                        endpoint = endpoint,
                        model = "laya",
                        requestTimeoutMs = GENEROUS_REQUEST_TIMEOUT_MS,
                    )
                    val res = retryingConnectTimeouts {
                        client.ask(
                            okConfig,
                            SystemOneRequest.forText("FAST_OK", mapOf("q" to SystemOneQuestion.Noul("Filler?"))),
                        )
                    }
                    assertEquals(0.22, (res.answers["q"] as SystemOneAnswer.Noul).noul, 1e-6)

                    // Per-request timeout exceeding constructor defaultTimeoutMs (500ms) must not be
                    // truncated by an engine-level OkHttp callTimeout or readTimeout. The server
                    // cannot answer before SLOW_ANSWER_DELAY_MS, so a 500 ms engine deadline would
                    // always fail this request.
                    val slowStartNs = System.nanoTime()
                    val slowOkRes = retryingConnectTimeouts {
                        client.ask(
                            okConfig,
                            SystemOneRequest.forText(
                                "SLOWER_THAN_DEFAULT_TIMEOUT",
                                mapOf("q" to SystemOneQuestion.Noul("Filler?")),
                            ),
                        )
                    }
                    val slowElapsedMs = (System.nanoTime() - slowStartNs) / 1_000_000L
                    assertEquals(0.22, (slowOkRes.answers["q"] as SystemOneAnswer.Noul).noul, 1e-6)
                    assertTrue(
                        slowElapsedMs >= SLOW_ANSWER_DELAY_MS,
                        "Slow request returned after ${slowElapsedMs}ms, before the server delay",
                    )

                    val timeoutConfig = okConfig.copy(requestTimeoutMs = 500L)
                    assertFailsWith<SystemOneTimeoutException> {
                        client.ask(
                            timeoutConfig,
                            SystemOneRequest.forText("NEVER_ANSWER", mapOf("q" to SystemOneQuestion.Noul("Filler?"))),
                        )
                    }

                    val cancelJob = async {
                        client.ask(
                            okConfig,
                            SystemOneRequest.forText("NEVER_ANSWER", mapOf("q" to SystemOneQuestion.Noul("Filler?"))),
                        )
                    }
                    delay(80L)
                    cancelJob.cancel()
                    assertFailsWith<CancellationException> {
                        cancelJob.await()
                    }
                }
            } finally {
                releaseHungRequests.countDown()
                server.stop(0)
                executor.shutdownNow()
            }
        }
    }

    @Test
    fun `calibration gate passes when accurate, logs to insights log, and blocks uncalibrated endpoints`() = runBlocking<Unit> {
        val tempRoot = Files.createTempDirectory("ciacola-cal-gate-")
        try {
            val paths = testPaths(tempRoot)
            val battery = SlideCalibrationBatteryLoader.loadBundled()
            val logger = InsightsLogger(paths)
            val cache = InsightsVerdictCache(paths)

            // 1. Passing endpoint (>= 90% balanced accuracy)
            val passingEngine = MockHttpEngine { req ->
                MockHttpEngine.HttpResponseSpec(body = calibrationTruthResponse(battery, req.bodyText, cloudflareEnvelope = true))
            }
            SystemOneClient(engine = passingEngine).use { client ->
                val evaluator = SystemOneInsightsEvaluator(client, battery, cache, logger)
                val cfCfg = InsightsConfig(
                    provider = InsightsProviderKind.CloudflareWorkersAi,
                    endpoint = "https://api.cloudflare.com/client/v4/accounts/acct/ai/run",
                    model = "@cf/cloudflare/clef-flash",
                    apiKey = "cf_secret_token_should_never_be_logged",
                    samples = 3,
                )
                val cal = evaluator.calibrate(cfCfg)
                assertTrue(cal.passed)
                assertEquals(1.0, cal.accuracy, 1e-6)
                assertEquals(1.0, cal.passAccuracy, 1e-6)
                assertEquals(1.0, cal.failAccuracy, 1e-6)
                assertEquals(0, cal.abstainedCount)

                assertTrue(Files.isRegularFile(logger.logFile))
                val logText = Files.readString(logger.logFile, StandardCharsets.UTF_8)
                assertTrue("CALIBRATION PASS" in logText)
                assertFalse("cf_secret_token_should_never_be_logged" in logText)
            }

            // 2. Failing two-sided calibration (always-pass bias -> fails fail-side & overall accuracy)
            val biasedEngine = MockHttpEngine { req ->
                MockHttpEngine.HttpResponseSpec(
                    body = calibrationTruthResponse(battery, req.bodyText) { _, check ->
                        if (check.problemWhenTrue) 0.05 else 0.95
                    },
                )
            }
            SystemOneClient(engine = biasedEngine).use { client ->
                val evaluator = SystemOneInsightsEvaluator(client, battery, cache, logger)
                val localCfg = InsightsConfig(
                    provider = InsightsProviderKind.Local,
                    endpoint = "http://127.0.0.1:11434/v1/systemone",
                    model = "broken-always-pass",
                )
                val cal = evaluator.calibrate(localCfg)
                assertFalse(cal.passed)
                assertEquals(0.5, cal.accuracy, 1e-6)
                assertEquals(1.0, cal.passAccuracy, 1e-6)
                assertEquals(0.0, cal.failAccuracy, 1e-6)
                assertNotNull(cal.failureReason)

                val blocked = assertFailsWith<SystemOneCalibrationException> {
                    evaluator.verdict(
                        localCfg,
                        SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER,
                        SlideInsightsInput(slideText = "BAD_COPY"),
                    )
                }
                assertFalse(blocked.calibrationResult.passed)
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `multi sample averaging abstain suppression and disk verdict cache hits and invalidation`() = runBlocking<Unit> {
        val tempRoot = Files.createTempDirectory("ciacola-verdict-cache-")
        try {
            val paths = testPaths(tempRoot)
            val battery = SlideCalibrationBatteryLoader.loadBundled()
            val logger = InsightsLogger(paths)
            val cache = InsightsVerdictCache(paths)
            val evalCalls = AtomicInteger(0)
            val sampleSequence = listOf(0.84, 0.90, 0.96) // avg = 0.90 -> Fail

            val engine = MockHttpEngine { req ->
                val reqObj = json.parseToJsonElement(req.bodyText).jsonObject
                val qid = reqObj["questions"]!!.jsonObject.keys.single()
                val stateText = reqObj["state"]!!.toString()
                val check = battery.checkById(qid)!!
                val isCalibrationItem = battery.items.any {
                    it.checkId == qid && it.toInput().toStateJson(check.inputKind) == reqObj["state"]
                }
                if (isCalibrationItem) {
                    MockHttpEngine.HttpResponseSpec(body = calibrationTruthResponse(battery, req.bodyText))
                } else {
                    val callIdx = evalCalls.getAndIncrement()
                    val prob = when {
                        "AMBIGUOUS_COPY" in stateText -> 0.51
                        "BAD_COPY" in stateText -> sampleSequence[callIdx % sampleSequence.size]
                        else -> 0.08
                    }
                    MockHttpEngine.HttpResponseSpec(
                        body = """{"model":"clef-flash","answers":{"$qid":{"type":"noul","noul":$prob}},"usage":{"input_tokens":30,"output_tokens":0}}""",
                    )
                }
            }

            SystemOneClient(engine = engine).use { client ->
                val evaluator = SystemOneInsightsEvaluator(client, battery, cache, logger)
                val cfg = InsightsConfig(
                    provider = InsightsProviderKind.Local,
                    endpoint = "http://localhost:11434/v1/systemone",
                    model = "clef-flash",
                    samples = 3,
                )

                // First call runs calibration + 3 averaged samples -> Fail + writes cache.
                val badInput = SlideInsightsInput(slideText = "BAD_COPY: Synergizing cross-functional workflows")
                val first = evaluator.verdict(cfg, SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER, badInput, slideId = "s01")
                assertEquals(Verdict.Fail, first.verdict)
                assertTrue(first.isVisibleToUser)
                assertFalse(first.fromCache)
                assertEquals(3, first.sampleProbabilities.size)
                assertEquals(0.90, first.meanTrueProbability, 1e-6)
                assertEquals(3, evalCalls.get())
                assertEquals(1, cache.entryCount())

                // Second call with identical inputs hits disk cache (even across a fresh evaluator instance).
                val freshEvaluator = SystemOneInsightsEvaluator(client, battery, InsightsVerdictCache(paths), logger)
                freshEvaluator.calibrate(cfg) // simulate new session calibrating same endpoint
                val cached = freshEvaluator.verdict(cfg, SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER, badInput, slideId = "s01")
                assertEquals(Verdict.Fail, cached.verdict)
                assertTrue(cached.fromCache)
                assertEquals(3, evalCalls.get(), "Disk cache hit must not issue additional HTTP requests")

                // Model change invalidates cache.
                val renamedModelCfg = cfg.copy(model = "clef-27b")
                val modelMiss = freshEvaluator.verdict(renamedModelCfg, SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER, badInput, slideId = "s01")
                assertFalse(modelMiss.fromCache)
                assertEquals(6, evalCalls.get())

                // Calibration hash / abstain band change invalidates cache.
                val stricterBandCfg = cfg.copy(abstainLow = 0.20, abstainHigh = 0.80)
                val bandMiss = freshEvaluator.verdict(stricterBandCfg, SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER, badInput, slideId = "s01")
                assertFalse(bandMiss.fromCache)
                assertEquals(9, evalCalls.get())

                // Same model on a different endpoint/provider invalidates cache.
                val differentEndpointCfg = cfg.copy(
                    endpoint = "http://127.0.0.1:11434/v1/systemone",
                )
                val endpointMiss = freshEvaluator.verdict(
                    differentEndpointCfg,
                    SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER,
                    badInput,
                    slideId = "s01",
                )
                assertFalse(endpointMiss.fromCache)
                assertEquals(12, evalCalls.get())

                // Changing config.samples invalidates previously cached sample count.
                val moreSamplesCfg = cfg.copy(samples = 4)
                val samplesMiss = freshEvaluator.verdict(
                    moreSamplesCfg,
                    SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER,
                    badInput,
                    slideId = "s01",
                )
                assertFalse(samplesMiss.fromCache)
                assertEquals(4, samplesMiss.sampleProbabilities.size)
                assertEquals(16, evalCalls.get())

                // Content change invalidates cache & ambiguous probability becomes Abstain (logged, hidden from UI).
                val ambiguous = freshEvaluator.verdict(
                    cfg,
                    SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER,
                    SlideInsightsInput(slideText = "AMBIGUOUS_COPY"),
                    slideId = "s02",
                )
                assertEquals(Verdict.Abstain, ambiguous.verdict)
                assertFalse(ambiguous.isVisibleToUser, "Abstain verdicts must stay hidden from user UI")
                assertEquals(19, evalCalls.get())

                val logText = Files.readString(logger.logFile, StandardCharsets.UTF_8)
                assertTrue("ABSTAIN check=${SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER} slide=s02" in logText)

                // Clearing cache removes persisted files.
                val cleared = cache.clear()
                assertTrue(cleared >= 5)
                assertEquals(0, cache.entryCount())
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `meaning_preserved check supports pass fail and abstain rewrite pairs`() = runBlocking<Unit> {
        val tempRoot = Files.createTempDirectory("ciacola-meaning-pair-")
        try {
            val paths = testPaths(tempRoot)
            val battery = SlideCalibrationBatteryLoader.loadBundled()
            val logger = InsightsLogger(paths)
            val cache = InsightsVerdictCache(paths)
            val engine = MockHttpEngine { req ->
                val reqObj = json.parseToJsonElement(req.bodyText).jsonObject
                val qid = reqObj["questions"]!!.jsonObject.keys.single()
                val stateEl = reqObj["state"]!!
                val check = battery.checkById(qid)!!
                val isCalibrationItem = battery.items.any {
                    it.checkId == qid && it.toInput().toStateJson(check.inputKind) == stateEl
                }
                if (isCalibrationItem) {
                    MockHttpEngine.HttpResponseSpec(body = calibrationTruthResponse(battery, req.bodyText))
                } else {
                    val rewrite = stateEl.jsonObject["rewrite"]?.jsonPrimitive?.content.orEmpty()
                    val prob = when {
                        "PRESERVED" in rewrite -> 0.94
                        "DRIFTED" in rewrite -> 0.08
                        else -> 0.52
                    }
                    MockHttpEngine.HttpResponseSpec(
                        body = """{"model":"clef-flash","answers":{"$qid":{"type":"noul","noul":$prob}},"usage":{"input_tokens":28,"output_tokens":0}}""",
                    )
                }
            }

            SystemOneClient(engine = engine).use { client ->
                val evaluator = SystemOneInsightsEvaluator(client, battery, cache, logger)
                val cfg = InsightsConfig(
                    provider = InsightsProviderKind.Local,
                    endpoint = "http://127.0.0.1:11434/v1/systemone",
                    samples = 2,
                )

                val preserved = evaluator.verifyMeaningPreserved(
                    config = cfg,
                    beforeText = "In order to optimize performance, avoid copying large buffers.",
                    afterText = "PRESERVED: Avoid copying large buffers.",
                    slideId = "s03",
                )
                assertEquals(Verdict.Pass, preserved.verdict)
                assertFalse(preserved.isVisibleToUser)

                val drifted = evaluator.verifyMeaningPreserved(
                    config = cfg,
                    beforeText = "Avoid copying large buffers before profiling.",
                    afterText = "DRIFTED: Never profile allocations.",
                    slideId = "s03",
                )
                assertEquals(Verdict.Fail, drifted.verdict)
                assertTrue(drifted.isVisibleToUser)

                val uncertain = evaluator.verifyMeaningPreserved(
                    config = cfg,
                    beforeText = "Avoid copying large buffers.",
                    afterText = "UNCERTAIN: Keep allocations small.",
                    slideId = "s03",
                )
                assertEquals(Verdict.Abstain, uncertain.verdict)
                assertFalse(uncertain.isVisibleToUser)
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `corrupt mismatched or future format verdict cache files return null safely`() {
        val tempRoot = Files.createTempDirectory("ciacola-bad-cache-")
        try {
            val cache = InsightsVerdictCache(testPaths(tempRoot))
            val key = VerdictCacheKey(
                contentHash = "content-1",
                checkId = SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER,
                model = "clef-flash",
                calibrationHash = "cal-1",
            )
            val file = cache.entryFileFor(key)
            Files.createDirectories(file.parent)

            Files.writeString(file, "{broken json", StandardCharsets.UTF_8)
            assertEquals(null, cache.get(key))

            val wrongFormatEntry = CachedVerdictEntry(
                format = CURRENT_VERDICT_CACHE_FORMAT_VERSION + 1,
                key = key,
                verdict = Verdict.Pass,
                meanTrueProbability = 0.05,
                defectScore = 0.05,
                sampleProbabilities = listOf(0.05),
            )
            assertTrue(cache.put(wrongFormatEntry))
            assertEquals(null, cache.get(key))

            val wrongKeyEntry = CachedVerdictEntry(
                format = CURRENT_VERDICT_CACHE_FORMAT_VERSION,
                key = key.copy(model = "different-model"),
                verdict = Verdict.Pass,
                meanTrueProbability = 0.05,
                defectScore = 0.05,
                sampleProbabilities = listOf(0.05),
            )
            val rawWrongKey = """{"format":1,"key":{"contentHash":"content-1","checkId":"${key.checkId}","model":"different-model","calibrationHash":"cal-1"},"verdict":"pass","meanTrueProbability":0.05,"defectScore":0.05,"sampleProbabilities":[0.05]}"""
            Files.writeString(file, rawWrongKey, StandardCharsets.UTF_8)
            assertEquals(null, cache.get(key))
            assertEquals(wrongKeyEntry.key.model, "different-model")
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `client validates malformed responses missing answers type mismatches and averages choice and score`() = runBlocking<Unit> {
        val responses = ArrayDeque(
            listOf(
                MockHttpEngine.HttpResponseSpec(body = "   "),
                MockHttpEngine.HttpResponseSpec(body = "{not-json"),
                MockHttpEngine.HttpResponseSpec(body = """{"model":"m","answers":{}}"""),
                MockHttpEngine.HttpResponseSpec(
                    body = """{"result":"not-an-object","success":true,"errors":[]}""",
                ),
                MockHttpEngine.HttpResponseSpec(
                    body = """{"model":"m","answers":{"q":{"type":"noul","noul":1.5}}}""",
                ),
                MockHttpEngine.HttpResponseSpec(
                    body = """{"model":"m","answers":{"q":{"type":"choice","choice":"b","probabilities":{"a":0.2,"b":0.8},"confidence":0.6}}}""",
                ),
                MockHttpEngine.HttpResponseSpec(
                    body = """{"model":"m","answers":{"q":{"type":"choice","choice":"b","probabilities":{"a":0.4,"b":0.6},"confidence":0.8}}}""",
                ),
                MockHttpEngine.HttpResponseSpec(
                    body = """{"model":"m","answers":{"q":{"type":"score","score":2.0,"probabilities":{"1":0.1,"2":0.7,"3":0.2},"confidence":0.7}}}""",
                ),
                MockHttpEngine.HttpResponseSpec(
                    body = """{"model":"m","answers":{"q":{"type":"score","score":4.0,"probabilities":{"1":0.0,"2":0.3,"3":0.7},"confidence":0.9}}}""",
                ),
            ),
        )
        val engine = MockHttpEngine { responses.removeFirst() }
        val cfg = InsightsConfig(
            provider = InsightsProviderKind.Local,
            endpoint = "http://127.0.0.1:11434/v1/systemone",
            model = "m",
        )
        val noulQ = SystemOneQuestion.Noul("Check?")
        val noulReq = SystemOneRequest.forText("Slide", mapOf("q" to noulQ))

        SystemOneClient(engine = engine).use { client ->
            // 1. Empty body
            assertFailsWith<SystemOneProtocolException> { client.ask(cfg, noulReq) }
            // 2. Malformed JSON
            assertFailsWith<SystemOneProtocolException> { client.ask(cfg, noulReq) }
            // 3. Missing answer key
            assertFailsWith<SystemOneProtocolException> { client.ask(cfg, noulReq) }
            // 4. Non-object Cloudflare result
            assertFailsWith<SystemOneProtocolException> {
                client.ask(
                    InsightsConfig(
                        provider = InsightsProviderKind.CloudflareWorkersAi,
                        endpoint = "https://api.cloudflare.com/client/v4/accounts/acct/ai/run",
                        model = "@cf/cloudflare/clef-flash",
                        apiKey = "tok",
                    ),
                    noulReq,
                )
            }
            // 5. Out-of-range noul probability in askAveraged
            assertFailsWith<SystemOneProtocolException> {
                client.askAveraged(cfg, JsonPrimitive("Slide"), "q", noulQ, samples = 1)
            }

            // 6-7. Choice averaging across 2 samples
            val choiceAvg = client.askAveraged(
                cfg,
                JsonPrimitive("Slide"),
                "q",
                SystemOneQuestion.Choice("Mode?", mapOf("a" to null, "b" to null)),
                samples = 2,
            ) as AveragedAnswer.Choice
            assertEquals("b", choiceAvg.choice)
            assertEquals(0.7, choiceAvg.probabilities["b"]!!, 1e-6)
            assertEquals(0.7, choiceAvg.confidence!!, 1e-6)
            assertEquals(2, choiceAvg.sampleCount)

            // 8-9. Score averaging across 2 samples
            val scoreAvg = client.askAveraged(
                cfg,
                JsonPrimitive("Slide"),
                "q",
                SystemOneQuestion.Score("Rating?", listOf("1", "2", "3")),
                samples = 2,
            ) as AveragedAnswer.Score
            assertEquals(3.0, scoreAvg.score, 1e-6)
            assertEquals(0.5, scoreAvg.probabilities["2"]!!, 1e-6)
            assertEquals(0.8, scoreAvg.confidence!!, 1e-6)
        }
    }
}

/** Server delay for the request that must outlive the client's 500 ms constructor default. */
private const val SLOW_ANSWER_DELAY_MS = 1_000L

/** Deadline for requests that must succeed; far beyond any server delay, even on a loaded machine. */
private const val GENEROUS_REQUEST_TIMEOUT_MS = 60_000L

/** Upper bound on how long a never-answering handler holds its thread if the test fails early. */
private const val SERVER_HANG_LIMIT_MS = 120_000L

/**
 * Attempts for a request that must succeed but can miss the client's fixed 5 s TCP connect timeout.
 * On a machine with every core busy, a loopback connect has been seen to miss it three times in a
 * row, so the test allows up to 30 s of connect attempts.
 */
private const val CONNECT_ATTEMPTS = 6

/**
 * Runs [block], retrying only when it fails because the TCP connect timed out. Any other failure,
 * including a request or socket timeout, fails at once.
 */
private suspend fun <T> retryingConnectTimeouts(block: suspend () -> T): T {
    repeat(CONNECT_ATTEMPTS - 1) {
        try {
            return block()
        } catch (ex: SystemOneTimeoutException) {
            if (ex.cause !is ConnectTimeoutException) throw ex
        }
    }
    return block()
}

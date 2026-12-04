package dev.sebastiano.ciacola.inspector.insights

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement

@OptIn(ExperimentalPathApi::class)
class CalibrationFailureReportTest {

    private val battery = SlideCalibrationBatteryLoader.loadBundled()

    /** Answers each calibration item with a scripted outcome; unscripted items answer correctly. */
    private class ScriptedClient(
        battery: SlideCalibrationBattery,
        private val script: Map<String, (SlideCalibrationItem) -> Double>,
    ) : SystemOneDecisionClient {
        private val itemsByRequest: Map<Pair<String, JsonElement>, SlideCalibrationItem> =
            battery.items.associateBy { item ->
                val check = battery.checkById(item.checkId)!!
                item.checkId to item.toInput().toStateJson(check.inputKind)
            }
        private val checks = battery.checks.associateBy { it.id }

        override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse =
            error("not used")

        override suspend fun askAveraged(
            config: InsightsConfig,
            state: JsonElement,
            questionId: String,
            question: SystemOneQuestion,
            samples: Int,
        ): AveragedAnswer {
            val item = itemsByRequest.getValue(questionId to state)
            val p = script[item.id]?.invoke(item) ?: correctProbability(item)
            return AveragedAnswer.Noul(questionId, p, List(samples) { p })
        }

        private fun correctProbability(item: SlideCalibrationItem): Double {
            val defect = if (item.expected == Verdict.Fail) 0.95 else 0.05
            return if (checks.getValue(item.checkId).problemWhenTrue) defect else 1.0 - defect
        }

        override fun close() = Unit
    }

    private fun withEvaluator(
        script: Map<String, (SlideCalibrationItem) -> Double>,
        block: suspend (SystemOneInsightsEvaluator, Path) -> Unit,
    ) {
        val root = Files.createTempDirectory("ciacola-cal-report-")
        try {
            val logFile = root.resolve("insights.log")
            val evaluator = SystemOneInsightsEvaluator(
                client = ScriptedClient(battery, script),
                battery = battery,
                verdictCache = InsightsVerdictCache(root.resolve("cache")),
                logger = InsightsLogger(logFile),
            )
            runBlocking { block(evaluator, logFile) }
        } finally {
            root.deleteRecursively()
        }
    }

    private val config = InsightsConfig(
        provider = InsightsProviderKind.Local,
        endpoint = "http://127.0.0.1:9/v1/systemone",
        model = "jev-1.14.0",
    )

    private fun wrongAnswer(item: SlideCalibrationItem): Double {
        val check = battery.checkById(item.checkId)!!
        val defect = if (item.expected == Verdict.Fail) 0.05 else 0.95
        return if (check.problemWhenTrue) defect else 1.0 - defect
    }

    @Test
    fun `failure report lists wrong verdicts, unsure answers, and request errors per case`() {
        val failItems = battery.items.filter { it.expected == Verdict.Fail }.take(2)
        val unsureItem = battery.items.first { it.expected == Verdict.Pass && it.id !in failItems.map { f -> f.id } }
        val timeoutItem = battery.items.last()
        val script = buildMap<String, (SlideCalibrationItem) -> Double> {
            failItems.forEach { put(it.id, ::wrongAnswer) }
            put(unsureItem.id) { 0.5 }
            put(timeoutItem.id) { throw SystemOneTimeoutException("SystemOne request timed out after 15000ms") }
        }

        withEvaluator(script) { evaluator, logFile ->
            val result = evaluator.calibrate(config, force = true)

            assertFalse(result.passed)
            assertEquals(battery.items.size - 4, result.correctCount)
            assertEquals(1, result.abstainedCount)
            assertEquals(1, result.erroredCount)
            val timeout = result.itemResults.single { it.itemId == timeoutItem.id }
            assertEquals(CalibrationItemErrorKind.Timeout, timeout.error?.kind)

            val text = result.describeMissedItems(maxListedItems = 10)
            assertTrue("26 of 30 cases correct, 27 needed." in text, text)
            assertTrue("2 wrong verdicts" in text, text)
            assertTrue("1 unsure (P(true) between 0.30 and 0.70)" in text, text)
            assertTrue("1 request error" in text, text)
            assertTrue("${failItems[0].id} (expected fail, got pass, P(true)=" in text, text)
            assertTrue("${unsureItem.id} (expected pass, got unsure, P(true)=0.50)" in text, text)
            assertTrue("${timeoutItem.id} (expected ${timeoutItem.expected.name.lowercase()}, timed out)" in text, text)

            val log = Files.readString(logFile)
            assertTrue("CALIBRATION FAIL" in log, log)
            assertTrue("errors=1" in log, log)
            assertTrue("abstainBand=0.3000..0.7000" in log, log)
            assertTrue("samplesPerItem=1" in log, log)
            assertTrue("missed: 26 of 30 cases correct" in log, log)
            assertTrue("item=${timeoutItem.id}" in log && "[TIMEOUT] error=SystemOne request timed out" in log, log)
            assertTrue("item=${unsureItem.id}" in log && "[ABSTAIN]" in log, log)
            assertTrue("[MISMATCH]" in log, log)
        }
    }

    @Test
    fun `a request error before any item answers still aborts calibration`() {
        val first = battery.items.first()
        val script = mapOf<String, (SlideCalibrationItem) -> Double>(
            first.id to { throw SystemOneTimeoutException("timed out") },
        )
        withEvaluator(script) { evaluator, _ ->
            assertFailsWith<SystemOneTimeoutException> { evaluator.calibrate(config, force = true) }
        }
    }

    @Test
    fun `an authentication error mid-battery aborts calibration`() {
        val third = battery.items[2]
        val script = mapOf<String, (SlideCalibrationItem) -> Double>(
            third.id to { throw SystemOneHttpException(401, "SystemOne HTTP 401") },
        )
        withEvaluator(script) { evaluator, _ ->
            assertFailsWith<SystemOneHttpException> { evaluator.calibrate(config, force = true) }
        }
    }

    @Test
    fun `an invalid response mid-battery is recorded against that case`() {
        val third = battery.items[2]
        val script = mapOf<String, (SlideCalibrationItem) -> Double>(
            third.id to { throw SystemOneProtocolException("SystemOne response omitted answer for question 'x'.") },
        )
        withEvaluator(script) { evaluator, _ ->
            val result = evaluator.calibrate(config, force = true)
            val item = result.itemResults.single { it.itemId == third.id }
            val error = assertNotNull(item.error)
            assertEquals(CalibrationItemErrorKind.InvalidResponse, error.kind)
            assertFalse(item.matched)
            // One miss out of 30 still clears the 90% floor and both side-recall gates.
            assertTrue(result.passed, result.failureReason)
            assertEquals(0, result.abstainedCount)
        }
    }

    @Test
    fun `the listed cases are capped with a count of the rest`() {
        val script = battery.items.associate<SlideCalibrationItem, String, (SlideCalibrationItem) -> Double> { it.id to { item -> wrongAnswer(item) } }
        withEvaluator(script) { evaluator, _ ->
            val text = evaluator.calibrate(config, force = true).describeMissedItems(maxListedItems = 3)
            assertTrue("0 of 30 cases correct, 27 needed." in text, text)
            assertTrue(text.endsWith("; and 27 more."), text)
        }
    }
}

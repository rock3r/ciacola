package dev.sebastiano.ciacola.inspector.insights

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CalibrationFailureMessageTest {

    @Test
    fun `calibration failure message names the missed cases and the log file`() {
        val items = listOf(
            CalibrationItemResult("a_pass", "c", "x", Verdict.Pass, Verdict.Fail, 0.91, 0.91, matched = false),
            CalibrationItemResult("b_fail", "c", "x", Verdict.Fail, Verdict.Abstain, 0.5, 0.5, matched = false),
            CalibrationItemResult(
                "c_fail", "c", "x", Verdict.Fail, Verdict.Abstain, Double.NaN, Double.NaN, matched = false,
                error = CalibrationItemError(CalibrationItemErrorKind.InvalidResponse, "bad json"),
            ),
        ) + List(7) { CalibrationItemResult("ok_$it", "c", "x", Verdict.Pass, Verdict.Pass, 0.1, 0.1, matched = true) }
        val config = InsightsConfig(provider = InsightsProviderKind.TypeSafeJev, model = "jev-1.14.0")
        val result = summarizeCalibration(items, listOf("c"), config, "hash", DEFAULT_TYPESAFE_JEV_ENDPOINT, null)

        val message = formatCalibrationFailureMessage(result, config, Path.of("/logs/insights.log"))

        assertEquals(
            "Connected. \"jev-1.14.0\" did not do very well in our own tests, so its results may vary. " +
                "It got 7 of 10 right, and Studio looks for at least 9. 1 test request failed. " +
                "The full results are in /logs/insights.log.",
            message,
        )
        // The log keeps each case.
        val logged = result.describeMissedItems()
        assertTrue("a_pass (expected pass, got fail, P(true)=0.91)" in logged, logged)
        assertTrue("c_fail (expected fail, invalid response)" in logged, logged)
    }

    @Test
    fun `failed requests are not called a weak model`() {
        val items = List(3) {
            CalibrationItemResult(
                "lost_$it", "c", "x", Verdict.Fail, Verdict.Abstain, Double.NaN, Double.NaN, matched = false,
                error = CalibrationItemError(CalibrationItemErrorKind.Timeout, "timeout"),
            )
        } + List(7) { CalibrationItemResult("ok_$it", "c", "x", Verdict.Pass, Verdict.Pass, 0.1, 0.1, matched = true) }
        val config = InsightsConfig(provider = InsightsProviderKind.TypeSafeJev, model = "jev-1.14.0")
        val result = summarizeCalibration(items, listOf("c"), config, "hash", DEFAULT_TYPESAFE_JEV_ENDPOINT, null)

        assertEquals(
            "Connected, but 3 of 10 test requests to \"jev-1.14.0\" failed. Check the server and try again. " +
                "The full results are in /logs/insights.log.",
            formatCalibrationFailureMessage(result, config, Path.of("/logs/insights.log")),
        )
    }

    @Test
    fun `a stopped check does not promise results`() {
        val items = List(10) { CalibrationItemResult("c_$it", "c", "x", Verdict.Pass, Verdict.Fail, 0.9, 0.9, matched = false) }
        val config = InsightsConfig(provider = InsightsProviderKind.TypeSafeJev, model = "jev-1.14.0")
        val result = summarizeCalibration(items, listOf("c"), config, "hash", DEFAULT_TYPESAFE_JEV_ENDPOINT, null)
        val message = formatCalibrationFailureMessage(result, config, Path.of("/logs/insights.log"), checkStopped = true)
        assertTrue("Studio did not run this check." in message && "may vary" !in message, message)
    }
}

package dev.sebastiano.ciacola.inspector.insights

import java.nio.file.Path
import kotlin.test.Test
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

        assertTrue(message.startsWith("Connected, but \"jev-1.14.0\" did not pass the calibration battery."), message)
        assertTrue("7 of 10 cases correct, 9 needed." in message, message)
        assertTrue("1 wrong verdict, 1 unsure (P(true) between 0.30 and 0.70), 1 request error" in message, message)
        assertTrue("a_pass (expected pass, got fail, P(true)=0.91)" in message, message)
        assertTrue("c_fail (expected fail, invalid response)" in message, message)
        assertTrue(message.endsWith("Full results are in /logs/insights.log."), message)
    }
}

package dev.sebastiano.ciacola.inspector.insights

import java.util.Locale
import kotlin.math.ceil

/**
 * Applies the two-sided calibration gate to per-item [itemResults]: overall accuracy must reach
 * `config.calibrationMinAccuracy`, and recall on each side (pass fixtures, fail fixtures) must
 * reach [DEFAULT_CALIBRATION_MIN_SIDE_ACCURACY]. Shared by every calibrated Insights battery.
 *
 * Items that carry an [CalibrationItemResult.error] count as misses, but not as abstains.
 */
fun summarizeCalibration(
    itemResults: List<CalibrationItemResult>,
    checkIds: List<String>,
    config: InsightsConfig,
    calibrationHash: String,
    endpoint: String,
    resolvedModel: String?,
    samplesPerItem: Int = 1,
): CalibrationResult {
    val totalCount = itemResults.size
    val correctCount = itemResults.count { it.matched }
    val passItems = itemResults.filter { it.expected == Verdict.Pass }
    val failItems = itemResults.filter { it.expected == Verdict.Fail }
    val passCorrect = passItems.count { it.matched }
    val failCorrect = failItems.count { it.matched }
    val abstainedCount = itemResults.count { it.isAbstain }
    val erroredCount = itemResults.count { it.error != null }

    val accuracy = if (totalCount == 0) 0.0 else correctCount.toDouble() / totalCount
    val passAccuracy = if (passItems.isEmpty()) 0.0 else passCorrect.toDouble() / passItems.size
    val failAccuracy = if (failItems.isEmpty()) 0.0 else failCorrect.toDouble() / failItems.size

    val perCheckStats = checkIds.associateWith { checkId ->
        val group = itemResults.filter { it.checkId == checkId }
        val gPass = group.filter { it.expected == Verdict.Pass }
        val gFail = group.filter { it.expected == Verdict.Fail }
        CalibrationCheckStats(
            checkId = checkId,
            totalCount = group.size,
            correctCount = group.count { it.matched },
            passTotal = gPass.size,
            passCorrect = gPass.count { it.matched },
            failTotal = gFail.size,
            failCorrect = gFail.count { it.matched },
            abstainedCount = group.count { it.isAbstain },
            erroredCount = group.count { it.error != null },
        )
    }

    val minFloor = config.calibrationMinAccuracy
    val failures = buildList {
        if (accuracy + 1e-9 < minFloor) {
            add(
                "overall accuracy ${(accuracy * 100.0).toInt()}% is below required " +
                    "${(minFloor * 100.0).toInt()}% floor ($correctCount/$totalCount)",
            )
        }
        if (passItems.isNotEmpty() && passAccuracy + 1e-9 < DEFAULT_CALIBRATION_MIN_SIDE_ACCURACY) {
            add(
                "pass-fixture recall ${(passAccuracy * 100.0).toInt()}% is below " +
                    "${(DEFAULT_CALIBRATION_MIN_SIDE_ACCURACY * 100.0).toInt()}% ($passCorrect/${passItems.size})",
            )
        }
        if (failItems.isNotEmpty() && failAccuracy + 1e-9 < DEFAULT_CALIBRATION_MIN_SIDE_ACCURACY) {
            add(
                "fail-fixture recall ${(failAccuracy * 100.0).toInt()}% is below " +
                    "${(DEFAULT_CALIBRATION_MIN_SIDE_ACCURACY * 100.0).toInt()}% ($failCorrect/${failItems.size})",
            )
        }
    }
    return CalibrationResult(
        passed = failures.isEmpty(),
        accuracy = accuracy,
        passAccuracy = passAccuracy,
        failAccuracy = failAccuracy,
        correctCount = correctCount,
        totalCount = totalCount,
        passCorrect = passCorrect,
        passTotal = passItems.size,
        failCorrect = failCorrect,
        failTotal = failItems.size,
        abstainedCount = abstainedCount,
        minAccuracyFloor = minFloor,
        calibrationHash = calibrationHash,
        endpoint = endpoint,
        configuredModel = config.model,
        resolvedModel = resolvedModel,
        perCheckStats = perCheckStats,
        itemResults = itemResults,
        failureReason = failures.takeIf { it.isNotEmpty() }?.joinToString("; "),
        erroredCount = erroredCount,
        abstainLow = config.abstainLow,
        abstainHigh = config.abstainHigh,
        samplesPerItem = samplesPerItem,
    )
}

private val CalibrationItemResult.isAbstain: Boolean
    get() = error == null && actual == Verdict.Abstain

/** Number of correct items that the overall accuracy floor needs for this battery size. */
val CalibrationResult.requiredCorrectCount: Int
    get() = ceil(minAccuracyFloor * totalCount - 1e-9).toInt().coerceIn(0, totalCount)

/**
 * Explains which calibration cases failed and why. A case fails with a wrong verdict, with an
 * unsure answer (the probability is inside the abstain band), or with a request error. The text
 * lists at most [maxListedItems] cases and says how many more there are.
 */
fun CalibrationResult.describeMissedItems(maxListedItems: Int = 6): String {
    val missed = itemResults.filterNot { it.matched }
    if (missed.isEmpty()) return "All $totalCount cases matched."
    val wrong = missed.count { it.error == null && it.actual != Verdict.Abstain }
    val unsure = missed.count { it.isAbstain }
    val errored = missed.count { it.error != null }
    val kinds = buildList {
        if (wrong > 0) add(plural(wrong, "wrong verdict"))
        if (unsure > 0) {
            add("$unsure unsure (P(true) between ${formatTwoDecimals(abstainLow)} and ${formatTwoDecimals(abstainHigh)})")
        }
        if (errored > 0) add(plural(errored, "request error"))
    }
    val listed = missed.take(maxListedItems).joinToString("; ") { it.describeMiss() }
    val more = (missed.size - maxListedItems).takeIf { it > 0 }?.let { "; and $it more" }.orEmpty()
    return "$correctCount of $totalCount cases correct, $requiredCorrectCount needed. " +
        "Missed ${missed.size}: ${kinds.joinToString(", ")}. Cases: $listed$more."
}

/** Describes one missed item, such as `id (expected fail, got pass, P(true)=0.12)`. */
fun CalibrationItemResult.describeMiss(): String {
    val err = error
    return if (err != null) {
        "$itemId (expected ${expected.label}, ${err.kind.label})"
    } else {
        "$itemId (expected ${expected.label}, got ${actual.label}, P(true)=${formatTwoDecimals(meanTrueProbability)})"
    }
}

private val Verdict.label: String
    get() = when (this) {
        Verdict.Pass -> "pass"
        Verdict.Fail -> "fail"
        Verdict.Abstain -> "unsure"
    }

private fun plural(count: Int, noun: String): String = if (count == 1) "1 $noun" else "$count ${noun}s"

private fun formatTwoDecimals(value: Double): String = String.format(Locale.US, "%.2f", value)

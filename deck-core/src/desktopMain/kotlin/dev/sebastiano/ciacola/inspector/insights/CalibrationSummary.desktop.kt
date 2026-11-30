package dev.sebastiano.ciacola.inspector.insights

/**
 * Applies the two-sided calibration gate to per-item [itemResults]: overall accuracy must reach
 * `config.calibrationMinAccuracy`, and recall on each side (pass fixtures, fail fixtures) must
 * reach [DEFAULT_CALIBRATION_MIN_SIDE_ACCURACY]. Shared by every calibrated Insights battery.
 */
fun summarizeCalibration(
    itemResults: List<CalibrationItemResult>,
    checkIds: List<String>,
    config: InsightsConfig,
    calibrationHash: String,
    endpoint: String,
    resolvedModel: String?,
): CalibrationResult {
    val totalCount = itemResults.size
    val correctCount = itemResults.count { it.matched }
    val passItems = itemResults.filter { it.expected == Verdict.Pass }
    val failItems = itemResults.filter { it.expected == Verdict.Fail }
    val passCorrect = passItems.count { it.matched }
    val failCorrect = failItems.count { it.matched }
    val abstainedCount = itemResults.count { it.actual == Verdict.Abstain }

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
            abstainedCount = group.count { it.actual == Verdict.Abstain },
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
    )
}

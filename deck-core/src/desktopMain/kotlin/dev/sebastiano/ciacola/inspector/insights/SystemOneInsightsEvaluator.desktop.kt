package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonElement

/**
 * Coordinates two-sided slide calibration gating, multi-sample probability averaging, ternary
 * `pass` / `fail` / `abstain` verdict classification, `insights.log` audit logging, and persistent
 * `insights-verdicts/` disk caching.
 */
class SystemOneInsightsEvaluator(
    private val client: SystemOneDecisionClient,
    val battery: SlideCalibrationBattery = SlideCalibrationBatteryLoader.loadBundled(),
    val verdictCache: InsightsVerdictCache = InsightsVerdictCache(),
    val logger: InsightsLogger = InsightsLogger(),
) : AutoCloseable {

    constructor(
        appPaths: CiacolaAppPaths = CiacolaAppPaths.current(),
        credentialResolver: InsightsCredentialResolver = InsightsCredentialResolver(),
        battery: SlideCalibrationBattery = SlideCalibrationBatteryLoader.loadBundled(),
    ) : this(
        client = SystemOneClient(
            credentialResolver = credentialResolver,
            logger = InsightsLogger(appPaths),
        ),
        battery = battery,
        verdictCache = InsightsVerdictCache(appPaths),
        logger = InsightsLogger(appPaths),
    )

    private data class CalibrationScopeKey(
        val provider: InsightsProviderKind,
        val endpointUrl: String,
        val modelKey: String,
        val calibrationHash: String,
        val minAccuracyFloor: Double,
    )

    private val sessionCalibrationResults = ConcurrentHashMap<CalibrationScopeKey, CalibrationResult>()

    /**
     * Runs the balanced two-sided slide calibration battery against [config] and logs detailed
     * per-check and per-item results to `CiacolaAppPaths.logDir/insights.log`.
     *
     * Unless [force] is `true`, reuses a matching calibration result already verified in the
     * current session for the same `(provider, endpointUrl, modelKey, calibrationHash, minAccuracyFloor)`.
     */
    suspend fun calibrate(
        config: InsightsConfig,
        force: Boolean = false,
        samplesPerItem: Int = 1,
    ): CalibrationResult {
        require(samplesPerItem in 1..16) { "Calibration samplesPerItem must be in 1..16, got $samplesPerItem." }
        val normalized = config.normalized()
        val endpointUrl = try {
            normalized.resolvedEndpointUrl()
        } catch (err: IllegalArgumentException) {
            throw SystemOneConfigurationException(err.message ?: "Invalid endpoint URL.", err)
        }
        val calHash = calibrationHashFor(normalized)
        val modelKey = normalized.effectiveModelCacheKey()
        val scopeKey = CalibrationScopeKey(
            provider = normalized.provider,
            endpointUrl = endpointUrl,
            modelKey = modelKey,
            calibrationHash = calHash,
            minAccuracyFloor = normalized.calibrationMinAccuracy,
        )

        if (!force) {
            sessionCalibrationResults[scopeKey]?.let { cached ->
                return cached
            }
        }

        val itemResults = ArrayList<CalibrationItemResult>(battery.items.size)
        val reportedModels = LinkedHashSet<String>()

        for (item in battery.items) {
            currentCoroutineContext().ensureActive()
            val check = battery.checkById(item.checkId)
                ?: throw SystemOneConfigurationException("Unknown calibration check '${item.checkId}'.")
            val state = item.toInput().toStateJson(check.inputKind)
            val averaged = client.askAveraged(
                config = normalized,
                state = state,
                questionId = check.id,
                question = check.toSystemOneQuestion(),
                samples = samplesPerItem,
            ) as AveragedAnswer.Noul
            reportedModels.addAll(averaged.reportedModels)
            val classified = VerdictClassifier.classify(
                rawTrueProbability = averaged.probability,
                problemWhenTrue = check.problemWhenTrue,
                abstainLow = normalized.abstainLow,
                abstainHigh = normalized.abstainHigh,
            )
            itemResults += CalibrationItemResult(
                itemId = item.id,
                checkId = item.checkId,
                category = item.category,
                expected = item.expected,
                actual = classified.verdict,
                meanTrueProbability = classified.rawTrueProbability,
                defectScore = classified.defectScore,
                matched = classified.verdict == item.expected,
            )
        }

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

        val perCheckStats = battery.checks.associate { check ->
            val group = itemResults.filter { it.checkId == check.id }
            val gPass = group.filter { it.expected == Verdict.Pass }
            val gFail = group.filter { it.expected == Verdict.Fail }
            check.id to CalibrationCheckStats(
                checkId = check.id,
                totalCount = group.size,
                correctCount = group.count { it.matched },
                passTotal = gPass.size,
                passCorrect = gPass.count { it.matched },
                failTotal = gFail.size,
                failCorrect = gFail.count { it.matched },
                abstainedCount = group.count { it.actual == Verdict.Abstain },
            )
        }

        val minFloor = normalized.calibrationMinAccuracy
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
        val passed = failures.isEmpty()
        val result = CalibrationResult(
            passed = passed,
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
            calibrationHash = calHash,
            endpoint = endpointUrl,
            configuredModel = normalized.model,
            resolvedModel = reportedModels.firstOrNull(),
            perCheckStats = perCheckStats,
            itemResults = itemResults,
            failureReason = failures.takeIf { it.isNotEmpty() }?.joinToString("; "),
        )

        logger.logCalibration(result)
        sessionCalibrationResults[scopeKey] = result
        return result
    }

    /**
     * Evaluates [checkId] across `config.samples` samples without caching or calibration gating.
     */
    suspend fun askAveraged(
        config: InsightsConfig,
        checkId: String,
        input: SlideInsightsInput,
        samples: Int = config.normalized().samples,
    ): AveragedAnswer.Noul {
        val check = battery.checkById(checkId)
            ?: throw SystemOneConfigurationException("Unknown slide insight check '$checkId'.")
        return askAveraged(
            config = config,
            questionId = check.id,
            question = check.toSystemOneQuestion(),
            state = input.toStateJson(check.inputKind),
            samples = samples,
        ) as AveragedAnswer.Noul
    }

    /**
     * Evaluates an arbitrary [SystemOneQuestion] across [samples] sequential calls.
     */
    suspend fun askAveraged(
        config: InsightsConfig,
        questionId: String,
        question: SystemOneQuestion,
        state: JsonElement,
        samples: Int = config.normalized().samples,
    ): AveragedAnswer = client.askAveraged(
        config = config.normalized(),
        state = state,
        questionId = questionId,
        question = question,
        samples = samples,
    )

    /**
     * Evaluates [checkId] against [input], enforcing the two-sided calibration gate, checking and
     * populating the persistent disk verdict cache under `CiacolaAppPaths.cacheDir`, averaging
     * `config.samples` requests on cache miss, classifying into `pass` / `fail` / `abstain`, and
     * logging abstained outcomes to `insights.log`.
     */
    suspend fun verdict(
        config: InsightsConfig,
        checkId: String,
        input: SlideInsightsInput,
        slideId: String? = null,
        forceRecheck: Boolean = false,
    ): CalibratedVerdict {
        currentCoroutineContext().ensureActive()
        val normalized = config.normalized()
        val check = battery.checkById(checkId)
            ?: throw SystemOneConfigurationException("Unknown slide insight check '$checkId'.")
        val state = input.toStateJson(check.inputKind)
        val calHash = calibrationHashFor(normalized)
        val modelKey = normalized.effectiveModelCacheKey()
        val contentHash = contentHashFor(check, input)

        val calibration = calibrate(normalized, force = false)
        if (!calibration.passed) {
            throw SystemOneCalibrationException(
                calibrationResult = calibration,
                message = "Configured SystemOne model failed two-sided slide calibration: " +
                    (calibration.failureReason ?: "accuracy below floor"),
            )
        }

        val cacheKey = VerdictCacheKey(
            contentHash = contentHash,
            checkId = check.id,
            model = modelKey,
            calibrationHash = calHash,
        )
        if (!forceRecheck) {
            verdictCache.get(cacheKey)
                ?.takeIf { it.sampleProbabilities.size == normalized.samples }
                ?.let { cached ->
                    val result = cached.toCalibratedVerdict()
                    if (result.verdict == Verdict.Abstain) {
                        logger.logAbstain(result, slideId = slideId)
                    }
                    return result
                }
        }

        val averaged = client.askAveraged(
            config = normalized,
            state = state,
            questionId = check.id,
            question = check.toSystemOneQuestion(),
            samples = normalized.samples,
        ) as AveragedAnswer.Noul

        val classified = VerdictClassifier.classify(
            rawTrueProbability = averaged.probability,
            problemWhenTrue = check.problemWhenTrue,
            abstainLow = normalized.abstainLow,
            abstainHigh = normalized.abstainHigh,
        )

        val result = CalibratedVerdict(
            checkId = check.id,
            verdict = classified.verdict,
            meanTrueProbability = classified.rawTrueProbability,
            defectScore = classified.defectScore,
            sampleProbabilities = averaged.samples,
            model = modelKey,
            resolvedModel = averaged.reportedModels.firstOrNull(),
            contentHash = contentHash,
            calibrationHash = calHash,
            fromCache = false,
        )

        if (result.verdict == Verdict.Abstain) {
            logger.logAbstain(result, slideId = slideId)
        }

        verdictCache.put(
            CachedVerdictEntry(
                key = cacheKey,
                verdict = result.verdict,
                meanTrueProbability = result.meanTrueProbability,
                defectScore = result.defectScore,
                sampleProbabilities = result.sampleProbabilities,
                resolvedModel = result.resolvedModel,
            ),
        )
        return result
    }

    /**
     * Convenience wrapper running `meaning_preserved` on an original vs rewritten copy pair.
     */
    suspend fun verifyMeaningPreserved(
        config: InsightsConfig,
        beforeText: String,
        afterText: String,
        slideId: String? = null,
        forceRecheck: Boolean = false,
    ): CalibratedVerdict = verdict(
        config = config,
        checkId = SlideInsightCheckIds.MEANING_PRESERVED,
        input = SlideInsightsInput(beforeText = beforeText, afterText = afterText),
        slideId = slideId,
        forceRecheck = forceRecheck,
    )

    fun clearSessionCalibrationCache() {
        sessionCalibrationResults.clear()
    }

    fun calibrationHashFor(config: InsightsConfig): String {
        val normalized = config.normalized()
        return SlideCalibrationBatteryLoader.calibrationHash(
            battery = battery,
            abstainLow = normalized.abstainLow,
            abstainHigh = normalized.abstainHigh,
        )
    }

    fun contentHashFor(check: SlideCheckDefinition, input: SlideInsightsInput): String =
        InsightsHashing.sha256Hex(listOf(check.id) + input.hashParts(check.inputKind))

    override fun close() {
        client.close()
    }
}

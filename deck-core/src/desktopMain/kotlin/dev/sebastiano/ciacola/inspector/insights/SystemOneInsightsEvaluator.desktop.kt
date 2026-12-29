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
     * Unless [force] is `true`, reuses a matching calibration that already passed in the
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
            // A failed result is not reused: a busy server can fail it, and the next check may find it well again.
            sessionCalibrationResults[scopeKey]?.takeIf { it.passed }?.let { return it }
        }

        val itemResults = ArrayList<CalibrationItemResult>(battery.items.size)
        val reportedModels = LinkedHashSet<String>()

        for (item in battery.items) {
            currentCoroutineContext().ensureActive()
            val check = battery.checkById(item.checkId)
                ?: throw SystemOneConfigurationException("Unknown calibration check '${item.checkId}'.")
            val state = item.toInput().toStateJson(check.inputKind)
            val averaged = try {
                client.askAveraged(
                    config = normalized,
                    state = state,
                    questionId = check.id,
                    question = check.toSystemOneQuestion(),
                    samples = samplesPerItem,
                ) as AveragedAnswer.Noul
            } catch (ex: SystemOneException) {
                // Until one item has answered, a failure means the connection or setup is broken:
                // report it as such. After that, record the failure against this item only.
                val itemError = ex.toCalibrationItemError()
                if (itemResults.none { it.error == null } || itemError == null) throw ex
                itemResults += CalibrationItemResult(
                    itemId = item.id,
                    checkId = item.checkId,
                    category = item.category,
                    expected = item.expected,
                    actual = Verdict.Abstain,
                    meanTrueProbability = Double.NaN,
                    defectScore = Double.NaN,
                    matched = false,
                    error = itemError,
                )
                continue
            }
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

        val result = summarizeCalibration(
            itemResults = itemResults,
            checkIds = battery.checks.map { it.id },
            config = normalized,
            calibrationHash = calHash,
            endpoint = endpointUrl,
            resolvedModel = reportedModels.firstOrNull(),
            samplesPerItem = samplesPerItem,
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

/**
 * Maps a per-request failure to a calibration item error. Returns `null` for failures that make
 * every later request fail too (credentials, configuration, authentication, wrong URL), which
 * must abort the battery instead.
 */
internal fun SystemOneException.toCalibrationItemError(): CalibrationItemError? {
    val detail = message?.takeIf { it.isNotBlank() } ?: this::class.simpleName.orEmpty()
    return when (this) {
        is SystemOneTimeoutException -> CalibrationItemError(CalibrationItemErrorKind.Timeout, detail)
        is SystemOneProtocolException -> CalibrationItemError(CalibrationItemErrorKind.InvalidResponse, detail)
        is SystemOneHttpException -> if (statusCode in setOf(401, 403, 404)) {
            null
        } else {
            CalibrationItemError(CalibrationItemErrorKind.HttpError, detail)
        }
        is SystemOneConfigurationException,
        is SystemOneCredentialException,
        is SystemOneCredentialDeferredException,
        is SystemOneCalibrationException,
        -> null
    }
}

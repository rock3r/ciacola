package dev.sebastiano.ciacola.inspector.visual.critique

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.inspector.insights.AveragedAnswer
import dev.sebastiano.ciacola.inspector.insights.CachedVerdictEntry
import dev.sebastiano.ciacola.inspector.insights.CalibratedVerdict
import dev.sebastiano.ciacola.inspector.insights.CalibrationItemResult
import dev.sebastiano.ciacola.inspector.insights.CalibrationResult
import dev.sebastiano.ciacola.inspector.insights.InsightsConfig
import dev.sebastiano.ciacola.inspector.insights.InsightsCredentialResolver
import dev.sebastiano.ciacola.inspector.insights.InsightsHashing
import dev.sebastiano.ciacola.inspector.insights.InsightsLogger
import dev.sebastiano.ciacola.inspector.insights.InsightsProviderKind
import dev.sebastiano.ciacola.inspector.insights.InsightsVerdictCache
import dev.sebastiano.ciacola.inspector.insights.SystemOneCalibrationException
import dev.sebastiano.ciacola.inspector.insights.SystemOneClient
import dev.sebastiano.ciacola.inspector.insights.SystemOneConfigurationException
import dev.sebastiano.ciacola.inspector.insights.SystemOneDecisionClient
import dev.sebastiano.ciacola.inspector.insights.SystemOneRequest
import dev.sebastiano.ciacola.inspector.insights.Verdict
import dev.sebastiano.ciacola.inspector.insights.VerdictCacheKey
import dev.sebastiano.ciacola.inspector.insights.VerdictClassifier
import dev.sebastiano.ciacola.inspector.insights.askAveragedRequest
import dev.sebastiano.ciacola.inspector.insights.pngDataUrl
import dev.sebastiano.ciacola.inspector.insights.summarizeCalibration
import dev.sebastiano.ciacola.inspector.visual.VisualCapturePlanner
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Supplies the rendered PNG of every fixture slide the calibration battery references. */
fun interface VisualFixtureStillSource {
    suspend fun stills(battery: VisualCritiqueBattery, fixtureDeckJson: String): Map<String, ByteArray>
}

/**
 * Text context a visual check may read besides its stills: the deck brief, the critic excerpt of
 * the speaker's style guide, and the slide's speaker notes. Each check only uses what its
 * [VisualCheckInputKind] asks for.
 */
data class VisualCritiqueContext(
    val deckBrief: String? = null,
    val styleGuide: String? = null,
    val speakerNotes: String? = null,
)

/** One still sent to a visual check: its content hash (for caching) and a lazy PNG reader. */
class VisualStillInput(
    val contentHash: String,
    val readPng: () -> ByteArray,
)

/**
 * Calibrated visual critique over slide stills, sent as `/v1/systemone` image questions.
 *
 * Mirrors [dev.sebastiano.ciacola.inspector.insights.SystemOneInsightsEvaluator]: a two-sided
 * calibration gate over the bundled fixture deck must pass before any verdict is produced,
 * averaged probabilities are classified into pass / fail / abstain, and verdicts are cached on disk
 * by the stills' content hashes, the model and the calibration hash.
 */
class VisualCritiqueEvaluator(
    private val client: SystemOneDecisionClient,
    private val fixtureStills: VisualFixtureStillSource,
    val battery: VisualCritiqueBattery = VisualCritiqueBatteryLoader.loadBundled(),
    private val fixtureDeckJson: String = VisualCritiqueBatteryLoader.loadFixtureDeckJson(battery),
    val verdictCache: InsightsVerdictCache = InsightsVerdictCache(),
    val logger: InsightsLogger = InsightsLogger(),
) : AutoCloseable {

    constructor(
        appPaths: CiacolaAppPaths,
        credentialResolver: InsightsCredentialResolver = InsightsCredentialResolver(),
        fixtureStills: VisualFixtureStillSource = RenderedVisualFixtureStills(appPaths),
    ) : this(
        client = SystemOneClient(credentialResolver = credentialResolver, logger = InsightsLogger(appPaths)),
        fixtureStills = fixtureStills,
        verdictCache = InsightsVerdictCache(appPaths),
        logger = InsightsLogger(appPaths),
    )

    private data class ScopeKey(
        val provider: InsightsProviderKind,
        val endpointUrl: String,
        val modelKey: String,
        val calibrationHash: String,
        val minAccuracyFloor: Double,
    )

    private val sessionCalibrations = ConcurrentHashMap<ScopeKey, CalibrationResult>()

    fun calibrationHashFor(config: InsightsConfig): String {
        val normalized = config.normalized()
        return VisualCritiqueBatteryLoader.calibrationHash(
            battery = battery,
            fixtureDeckJson = fixtureDeckJson,
            rendererTag = VisualCapturePlanner.RENDERER_TAG,
            abstainLow = normalized.abstainLow,
            abstainHigh = normalized.abstainHigh,
        )
    }

    /**
     * Runs the visual calibration battery over the rendered fixture deck, reusing a passed result
     * of this session for the same endpoint, model and battery unless [force] is `true`.
     */
    suspend fun calibrate(config: InsightsConfig, force: Boolean = false): CalibrationResult {
        val normalized = config.normalized()
        val endpointUrl = try {
            normalized.resolvedEndpointUrl()
        } catch (err: IllegalArgumentException) {
            throw SystemOneConfigurationException(err.message ?: "Invalid endpoint URL.", err)
        }
        val calHash = calibrationHashFor(normalized)
        val scopeKey = ScopeKey(
            provider = normalized.provider,
            endpointUrl = endpointUrl,
            modelKey = normalized.effectiveModelCacheKey(),
            calibrationHash = calHash,
            minAccuracyFloor = normalized.calibrationMinAccuracy,
        )
        // A failed result is not reused: the author may have put another model behind the same endpoint.
        if (!force) sessionCalibrations[scopeKey]?.takeIf { it.passed }?.let { return it }

        val pngs = fixtureStills.stills(battery, fixtureDeckJson)
        val itemResults = ArrayList<CalibrationItemResult>(battery.items.size)
        val reportedModels = LinkedHashSet<String>()
        for (item in battery.items) {
            currentCoroutineContext().ensureActive()
            val check = battery.checkById(item.checkId)
                ?: throw SystemOneConfigurationException("Unknown visual check '${item.checkId}'.")
            val images = item.slideIds.map { id ->
                pngs[id] ?: throw SystemOneConfigurationException("Fixture slide '$id' did not render.")
            }
            val context = VisualCritiqueContext(
                deckBrief = item.deckBrief,
                styleGuide = battery.calibrationStyleGuide,
                speakerNotes = item.speakerNotes,
            )
            val averaged = ask(normalized, check, images, context, samples = 1)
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
        )
        logger.info("Visual critique calibration follows.")
        logger.logCalibration(result)
        sessionCalibrations[scopeKey] = result
        return result
    }

    /**
     * Returns the calibrated verdict of [checkId] over [stills] (plus the deck brief, style guide
     * and speaker notes in [context] for the checks that read them), from the disk cache when the
     * same inputs were already judged by the same model and battery.
     */
    suspend fun verdict(
        config: InsightsConfig,
        checkId: String,
        stills: List<VisualStillInput>,
        context: VisualCritiqueContext = VisualCritiqueContext(),
        slideId: String? = null,
    ): CalibratedVerdict {
        currentCoroutineContext().ensureActive()
        val normalized = config.normalized()
        val check = battery.checkById(checkId)
            ?: throw SystemOneConfigurationException("Unknown visual check '$checkId'.")
        require(stills.size == check.inputKind.stillCount) {
            "Visual check '$checkId' needs ${check.inputKind.stillCount} still(s), got ${stills.size}."
        }
        val calibration = calibrate(normalized)
        if (!calibration.passed) {
            throw SystemOneCalibrationException(
                calibrationResult = calibration,
                message = "Configured SystemOne model failed visual calibration: " +
                    (calibration.failureReason ?: "accuracy below floor"),
            )
        }
        val calHash = calibration.calibrationHash
        val modelKey = normalized.effectiveModelCacheKey()
        val contentHash = contentHashFor(check, stills, context)
        val cacheKey = VerdictCacheKey(contentHash, check.id, modelKey, calHash)
        verdictCache.get(cacheKey)
            ?.takeIf { it.sampleProbabilities.size == normalized.samples }
            ?.let { cached ->
                val result = cached.toCalibratedVerdict()
                if (result.verdict == Verdict.Abstain) logger.logAbstain(result, slideId = slideId)
                return result
            }

        val averaged = ask(normalized, check, stills.map { it.readPng() }, context, normalized.samples)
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
        )
        if (result.verdict == Verdict.Abstain) logger.logAbstain(result, slideId = slideId)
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

    fun clearSessionCalibrationCache() {
        sessionCalibrations.clear()
    }

    private suspend fun ask(
        config: InsightsConfig,
        check: VisualCheckDefinition,
        pngs: List<ByteArray>,
        context: VisualCritiqueContext,
        samples: Int,
    ): AveragedAnswer.Noul {
        val request = SystemOneRequest(
            model = config.resolvedRequestModel(),
            state = check.stateJson(context.deckBrief, context.styleGuide, context.speakerNotes),
            questions = mapOf(check.id to check.toSystemOneQuestion()),
            images = pngs.map(::pngDataUrl),
        )
        return client.askAveragedRequest(config, request, check.id, samples) as AveragedAnswer.Noul
    }

    override fun close() {
        client.close()
    }

    companion object {
        fun contentHashFor(
            check: VisualCheckDefinition,
            stills: List<VisualStillInput>,
            context: VisualCritiqueContext,
        ): String = InsightsHashing.sha256Hex(
            listOf("visual", check.id, check.inputKind.name) +
                stills.map { it.contentHash } +
                when (check.inputKind) {
                    VisualCheckInputKind.StillWithBrief -> listOf(context.deckBrief?.trim().orEmpty())
                    VisualCheckInputKind.StillWithStyleGuide -> listOf(
                        context.styleGuide?.trim().orEmpty(),
                        "brief=" + context.deckBrief?.trim().orEmpty(),
                        "notes=" + context.speakerNotes?.trim().orEmpty(),
                    )
                    VisualCheckInputKind.SingleStill, VisualCheckInputKind.StillSequence -> listOf("")
                },
        )
    }
}

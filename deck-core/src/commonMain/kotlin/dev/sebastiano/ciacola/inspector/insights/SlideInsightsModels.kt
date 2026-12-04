package dev.sebastiano.ciacola.inspector.insights

import androidx.compose.runtime.Immutable
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Current supported `slide-insights-calibration.json` schema format version. */
const val CURRENT_SLIDE_CALIBRATION_FORMAT_VERSION: Int = 1

/** Canonical check IDs bundled in `slide-insights-calibration.json`. */
object SlideInsightCheckIds {
    const val CHATBOT_CORPORATE_FILLER: String = "chatbot_corporate_filler"
    const val FORMULAIC_ANTITHESIS: String = "formulaic_antithesis"
    const val STAGE_PROSE_WALL: String = "stage_prose_wall"
    const val NOTES_VERBATIM_REDUNDANCY: String = "notes_verbatim_redundancy"
    const val MEANING_PRESERVED: String = "meaning_preserved"
}

/**
 * Calibrated ternary outcome produced from averaged `/v1/systemone` probabilities.
 *
 * [Abstain] indicates the model probability sits inside the uncertain middle band
 * `(abstainLow, abstainHigh)` and must be suppressed from user-facing UI while logged for auditability.
 */
@Serializable
enum class Verdict {
    @SerialName("pass")
    Pass,

    @SerialName("fail")
    Fail,

    @SerialName("abstain")
    Abstain,
}

/**
 * Shape of state payload expected by a [SlideCheckDefinition].
 */
@Serializable
enum class SlideCheckInputKind {
    @SerialName("slide_text")
    SlideText,

    @SerialName("slide_and_notes")
    SlideAndNotes,

    @SerialName("rewrite_pair")
    RewritePair,
}

/**
 * Input payload evaluated against a [SlideCheckDefinition].
 */
@Immutable
@Serializable
data class SlideInsightsInput(
    val slideText: String? = null,
    val notesText: String? = null,
    val beforeText: String? = null,
    val afterText: String? = null,
) {
    /** Builds the `/v1/systemone` `state` JSON value expected by [inputKind]. */
    fun toStateJson(inputKind: SlideCheckInputKind): JsonElement = when (inputKind) {
        SlideCheckInputKind.SlideText -> {
            val text = slideText?.trim().orEmpty()
            require(text.isNotEmpty()) { "SlideText check requires non-blank slideText." }
            JsonPrimitive(text)
        }
        SlideCheckInputKind.SlideAndNotes -> {
            val slide = slideText?.trim().orEmpty()
            val notes = notesText?.trim().orEmpty()
            require(slide.isNotEmpty() && notes.isNotEmpty()) {
                "SlideAndNotes check requires non-blank slideText and notesText."
            }
            buildJsonObject {
                put("slide", slide)
                put("speaker_notes", notes)
            }
        }
        SlideCheckInputKind.RewritePair -> {
            val before = beforeText?.trim().orEmpty()
            val after = afterText?.trim().orEmpty()
            require(before.isNotEmpty() && after.isNotEmpty()) {
                "RewritePair check requires non-blank beforeText and afterText."
            }
            buildJsonObject {
                put("original", before)
                put("rewrite", after)
            }
        }
    }

    /** Canonical framing components used to derive deterministic content hashes. */
    fun hashParts(inputKind: SlideCheckInputKind): List<String> = when (inputKind) {
        SlideCheckInputKind.SlideText -> listOf("slide_text", slideText?.trim().orEmpty())
        SlideCheckInputKind.SlideAndNotes ->
            listOf("slide_and_notes", slideText?.trim().orEmpty(), notesText?.trim().orEmpty())
        SlideCheckInputKind.RewritePair ->
            listOf("rewrite_pair", beforeText?.trim().orEmpty(), afterText?.trim().orEmpty())
    }
}

/**
 * Declarative definition of a slide-calibrated SystemOne check.
 *
 * [trueCriteria] and [falseCriteria] are optional and must be set together. When omitted, the
 * question is sent as plain `instructions`, which measured as better calibrated for some checks.
 */
@Immutable
@Serializable
data class SlideCheckDefinition(
    val id: String,
    val title: String,
    val inputKind: SlideCheckInputKind,
    val instructions: String,
    val trueCriteria: String? = null,
    val falseCriteria: String? = null,
    val problemWhenTrue: Boolean = true,
    val message: String,
) {
    fun toSystemOneQuestion(): SystemOneQuestion.Noul = SystemOneQuestion.Noul(
        instructions = instructions,
        trueCriteria = trueCriteria,
        falseCriteria = falseCriteria,
    )
}

/**
 * Single two-sided calibration example in `slide-insights-calibration.json`.
 */
@Immutable
@Serializable
data class SlideCalibrationItem(
    val id: String,
    val checkId: String,
    val expected: Verdict,
    val category: String,
    val slideText: String? = null,
    val notesText: String? = null,
    val beforeText: String? = null,
    val afterText: String? = null,
    val description: String = "",
) {
    fun toInput(): SlideInsightsInput = SlideInsightsInput(
        slideText = slideText,
        notesText = notesText,
        beforeText = beforeText,
        afterText = afterText,
    )
}

/**
 * Bundled slide-insights calibration battery (`slide-insights-calibration.json`).
 */
@OptIn(ExperimentalSerializationApi::class)
@Immutable
@Serializable
data class SlideCalibrationBattery(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val format: Int = CURRENT_SLIDE_CALIBRATION_FORMAT_VERSION,
    val checks: List<SlideCheckDefinition> = emptyList(),
    val items: List<SlideCalibrationItem> = emptyList(),
) {
    fun checkById(checkId: String): SlideCheckDefinition? = checks.firstOrNull { it.id == checkId }
}

/**
 * Pure classification output from [VerdictClassifier.classify].
 */
@Immutable
data class ClassifiedVerdict(
    val verdict: Verdict,
    val rawTrueProbability: Double,
    val defectScore: Double,
)

/**
 * Converts a continuous averaged `noul` probability into `pass`, `fail`, or `abstain`.
 */
object VerdictClassifier {
    private const val PROBABILITY_EPSILON: Double = 1e-6

    fun classify(
        rawTrueProbability: Double,
        problemWhenTrue: Boolean,
        abstainLow: Double = DEFAULT_ABSTAIN_LOW,
        abstainHigh: Double = DEFAULT_ABSTAIN_HIGH,
    ): ClassifiedVerdict {
        require(rawTrueProbability.isFinite()) {
            "Probability must be finite, got $rawTrueProbability."
        }
        require(rawTrueProbability in -PROBABILITY_EPSILON..(1.0 + PROBABILITY_EPSILON)) {
            "Probability must be in [0.0, 1.0], got $rawTrueProbability."
        }
        require(abstainLow.isFinite() && abstainHigh.isFinite() && abstainLow in 0.0..<abstainHigh && abstainHigh <= 1.0) {
            "Invalid abstain band [$abstainLow, $abstainHigh]."
        }
        val clampedProb = rawTrueProbability.coerceIn(0.0, 1.0)
        val defectScore = if (problemWhenTrue) clampedProb else (1.0 - clampedProb)
        val verdict = when {
            defectScore >= abstainHigh -> Verdict.Fail
            defectScore <= abstainLow -> Verdict.Pass
            else -> Verdict.Abstain
        }
        return ClassifiedVerdict(
            verdict = verdict,
            rawTrueProbability = clampedProb,
            defectScore = defectScore,
        )
    }
}

/**
 * Full verdict output for a single slide/copy check, safe for UI consumption and disk caching.
 */
@Immutable
@Serializable
data class CalibratedVerdict(
    val checkId: String,
    val verdict: Verdict,
    val meanTrueProbability: Double,
    val defectScore: Double,
    val sampleProbabilities: List<Double>,
    val model: String,
    val resolvedModel: String? = null,
    val contentHash: String,
    val calibrationHash: String,
    val fromCache: Boolean = false,
) {
    /**
     * Only [Verdict.Fail] surfaces as a user-facing Insight; [Verdict.Abstain] is logged and
     * suppressed to prevent false-positive UI noise.
     */
    val isVisibleToUser: Boolean
        get() = verdict == Verdict.Fail
}

/**
 * Per-item trace recorded during [SystemOneInsightsEvaluator.calibrate].
 */
@Immutable
data class CalibrationItemResult(
    val itemId: String,
    val checkId: String,
    val category: String,
    val expected: Verdict,
    val actual: Verdict,
    val meanTrueProbability: Double,
    val defectScore: Double,
    val matched: Boolean,
    /** Set when the request for this item failed instead of returning a usable answer. */
    val error: CalibrationItemError? = null,
)

/** Why one calibration item produced no usable answer. */
enum class CalibrationItemErrorKind(val label: String) {
    Timeout("timed out"),
    InvalidResponse("invalid response"),
    HttpError("HTTP error"),
}

/** A failed request for one calibration item, recorded instead of aborting the whole battery. */
@Immutable
data class CalibrationItemError(
    val kind: CalibrationItemErrorKind,
    val message: String,
)

/**
 * Per-check accuracy breakdown inside [CalibrationResult].
 */
@Immutable
data class CalibrationCheckStats(
    val checkId: String,
    val totalCount: Int,
    val correctCount: Int,
    val passTotal: Int,
    val passCorrect: Int,
    val failTotal: Int,
    val failCorrect: Int,
    val abstainedCount: Int,
    val erroredCount: Int = 0,
) {
    val accuracy: Double get() = if (totalCount == 0) 0.0 else correctCount.toDouble() / totalCount
    val passAccuracy: Double get() = if (passTotal == 0) 0.0 else passCorrect.toDouble() / passTotal
    val failAccuracy: Double get() = if (failTotal == 0) 0.0 else failCorrect.toDouble() / failTotal
}

/**
 * Outcome of running the two-sided slide calibration battery against a configured endpoint.
 */
@Immutable
data class CalibrationResult(
    val passed: Boolean,
    val accuracy: Double,
    val passAccuracy: Double,
    val failAccuracy: Double,
    val correctCount: Int,
    val totalCount: Int,
    val passCorrect: Int,
    val passTotal: Int,
    val failCorrect: Int,
    val failTotal: Int,
    val abstainedCount: Int,
    val minAccuracyFloor: Double,
    val calibrationHash: String,
    val endpoint: String,
    val configuredModel: String,
    val resolvedModel: String? = null,
    val perCheckStats: Map<String, CalibrationCheckStats> = emptyMap(),
    val itemResults: List<CalibrationItemResult> = emptyList(),
    val failureReason: String? = null,
    val erroredCount: Int = 0,
    val abstainLow: Double = DEFAULT_ABSTAIN_LOW,
    val abstainHigh: Double = DEFAULT_ABSTAIN_HIGH,
    val samplesPerItem: Int = 1,
)

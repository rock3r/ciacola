package dev.sebastiano.ciacola.inspector.insights

import androidx.compose.runtime.Immutable
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Typed `/v1/systemone` question specification sent inside [SystemOneRequest.questions].
 */
@OptIn(ExperimentalSerializationApi::class)
@Immutable
@Serializable
@JsonClassDiscriminator("type")
sealed interface SystemOneQuestion {
    val instructions: JsonElement?

    /**
     * Yes/no proposition returning `P(true)` under [SystemOneAnswer.Noul.noul].
     */
    @Immutable
    @Serializable
    @SerialName("noul")
    data class Noul(
        override val instructions: JsonElement? = null,
        val criteria: NoulCriteria? = null,
    ) : SystemOneQuestion {
        constructor(
            instructions: String,
            trueCriteria: String? = null,
            falseCriteria: String? = null,
        ) : this(
            instructions = JsonPrimitive(instructions),
            criteria = if (trueCriteria != null || falseCriteria != null) {
                NoulCriteria(trueText = trueCriteria, falseText = falseCriteria)
            } else {
                null
            },
        )
    }

    /**
     * Categorical classification over named options in [criteria].
     */
    @Immutable
    @Serializable
    @SerialName("choice")
    data class Choice(
        override val instructions: JsonElement? = null,
        val criteria: Map<String, JsonElement?>,
    ) : SystemOneQuestion {
        constructor(
            instructions: String,
            criteria: Map<String, String?>,
        ) : this(
            instructions = JsonPrimitive(instructions),
            criteria = criteria.mapValues { (_, description) ->
                description?.let(::JsonPrimitive)
            },
        )
    }

    /**
     * Ordered rating scale over level descriptions in [criteria] (lowest to highest).
     */
    @Immutable
    @Serializable
    @SerialName("score")
    data class Score(
        override val instructions: JsonElement? = null,
        val criteria: List<JsonElement>,
    ) : SystemOneQuestion {
        constructor(
            instructions: String,
            criteria: List<String>,
        ) : this(
            instructions = JsonPrimitive(instructions),
            criteria = criteria.map(::JsonPrimitive),
        )
    }
}

/**
 * Optional truth/falsehood sharpening descriptions for [SystemOneQuestion.Noul].
 */
@Immutable
@Serializable
data class NoulCriteria(
    @SerialName("true")
    val trueText: String? = null,
    @SerialName("false")
    val falseText: String? = null,
)

/**
 * Wire request body for `POST /v1/systemone` (compatible with TypeSafe Jev, Cloudflare Workers AI
 * Clef, Ollama, MLX, and `laya-serve`).
 */
@Immutable
@Serializable
data class SystemOneRequest(
    val model: String? = null,
    val state: JsonElement,
    val questions: Map<String, SystemOneQuestion>,
    val images: List<String>? = null,
) {
    init {
        require(questions.isNotEmpty()) { "SystemOneRequest requires at least one question." }
    }

    companion object {
        fun forText(
            stateText: String,
            questions: Map<String, SystemOneQuestion>,
            model: String? = null,
            images: List<String>? = null,
        ): SystemOneRequest = SystemOneRequest(
            model = model?.trim()?.takeIf { it.isNotEmpty() },
            state = JsonPrimitive(stateText),
            questions = questions,
            images = images?.takeIf { it.isNotEmpty() },
        )

        fun forStructuredState(
            fields: Map<String, String>,
            questions: Map<String, SystemOneQuestion>,
            model: String? = null,
            images: List<String>? = null,
        ): SystemOneRequest = SystemOneRequest(
            model = model?.trim()?.takeIf { it.isNotEmpty() },
            state = buildJsonObject {
                for ((k, v) in fields) {
                    put(k, v)
                }
            },
            questions = questions,
            images = images?.takeIf { it.isNotEmpty() },
        )
    }
}

/**
 * Typed `/v1/systemone` answer keyed under [SystemOneResponse.answers].
 */
@OptIn(ExperimentalSerializationApi::class)
@Immutable
@Serializable
@JsonClassDiscriminator("type")
sealed interface SystemOneAnswer {

    @Immutable
    @Serializable
    @SerialName("noul")
    data class Noul(
        val noul: Double,
        val confidence: Double? = null,
    ) : SystemOneAnswer

    @Immutable
    @Serializable
    @SerialName("choice")
    data class Choice(
        val choice: String,
        val probabilities: Map<String, Double> = emptyMap(),
        val confidence: Double? = null,
    ) : SystemOneAnswer

    @Immutable
    @Serializable
    @SerialName("score")
    data class Score(
        val score: Double,
        val probabilities: Map<String, Double> = emptyMap(),
        val legend: JsonObject = JsonObject(emptyMap()),
        val confidence: Double? = null,
    ) : SystemOneAnswer
}

/**
 * Token usage metadata returned by `/v1/systemone`.
 */
@Immutable
@Serializable
data class SystemOneUsage(
    @SerialName("input_tokens")
    val inputTokens: Int = 0,
    @SerialName("output_tokens")
    val outputTokens: Int = 0,
)

/**
 * Unwrapped `/v1/systemone` response payload.
 */
@Immutable
@Serializable
data class SystemOneResponse(
    val model: String? = null,
    val answers: Map<String, SystemOneAnswer> = emptyMap(),
    val usage: SystemOneUsage? = null,
)

/**
 * Multi-sample averaged result for a single `/v1/systemone` question.
 */
@Immutable
sealed interface AveragedAnswer {
    val questionId: String
    val sampleCount: Int
    val reportedModels: List<String>
    val totalInputTokens: Int

    @Immutable
    data class Noul(
        override val questionId: String,
        val probability: Double,
        val samples: List<Double>,
        override val reportedModels: List<String> = emptyList(),
        override val totalInputTokens: Int = 0,
    ) : AveragedAnswer {
        override val sampleCount: Int get() = samples.size
    }

    @Immutable
    data class Choice(
        override val questionId: String,
        val choice: String,
        val probabilities: Map<String, Double>,
        val confidence: Double?,
        override val sampleCount: Int,
        override val reportedModels: List<String> = emptyList(),
        override val totalInputTokens: Int = 0,
    ) : AveragedAnswer

    @Immutable
    data class Score(
        override val questionId: String,
        val score: Double,
        val probabilities: Map<String, Double>,
        val confidence: Double?,
        override val sampleCount: Int,
        override val reportedModels: List<String> = emptyList(),
        override val totalInputTokens: Int = 0,
    ) : AveragedAnswer
}

package dev.sebastiano.ciacola.inspector.insights

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Pure Ktor-free contract for querying `/v1/systemone` endpoints, allowing downstream UI and CLI
 * modules to inject test doubles without depending on HTTP client internals.
 */
interface SystemOneDecisionClient : AutoCloseable {
    suspend fun ask(
        config: InsightsConfig,
        request: SystemOneRequest,
    ): SystemOneResponse

    suspend fun askAveraged(
        config: InsightsConfig,
        state: JsonElement,
        questionId: String,
        question: SystemOneQuestion,
        samples: Int = config.samples,
    ): AveragedAnswer

    suspend fun askAveraged(
        config: InsightsConfig,
        state: String,
        questionId: String,
        question: SystemOneQuestion,
        samples: Int = config.samples,
    ): AveragedAnswer = askAveraged(
        config = config,
        state = JsonPrimitive(state),
        questionId = questionId,
        question = question,
        samples = samples,
    )
}

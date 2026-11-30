package dev.sebastiano.ciacola.inspector.insights

import java.util.Base64
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Maximum number of images a single `/v1/systemone` request may carry (Clef's documented limit). */
const val SYSTEMONE_MAX_IMAGES_PER_REQUEST: Int = 4

/** Encodes PNG bytes as the `data:image/png;base64,...` URL form `/v1/systemone` accepts in `images`. */
fun pngDataUrl(png: ByteArray): String = "data:image/png;base64," + Base64.getEncoder().encodeToString(png)

/**
 * Sends [request] (which may carry `images`) [samples] times and averages the answer to
 * [questionId], exactly like [SystemOneDecisionClient.askAveraged] does for text-only state.
 */
suspend fun SystemOneDecisionClient.askAveragedRequest(
    config: InsightsConfig,
    request: SystemOneRequest,
    questionId: String,
    samples: Int = config.samples,
): AveragedAnswer {
    require(samples in 1..16) { "Sample count must be in 1..16, got $samples." }
    val question = request.questions[questionId]
        ?: throw IllegalArgumentException("Request has no question '$questionId'.")
    require((request.images?.size ?: 0) <= SYSTEMONE_MAX_IMAGES_PER_REQUEST) {
        "A SystemOne request carries at most $SYSTEMONE_MAX_IMAGES_PER_REQUEST images."
    }
    val responses = ArrayList<SystemOneResponse>(samples)
    repeat(samples) {
        currentCoroutineContext().ensureActive()
        responses += ask(config, request)
    }
    return SystemOneClient.averageAnswers(questionId, question, responses)
}

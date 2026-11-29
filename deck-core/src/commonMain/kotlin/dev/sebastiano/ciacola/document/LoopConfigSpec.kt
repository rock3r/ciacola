package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

/**
 * Optional per-loop timing overrides persisted in `.deck.json` under `loopConfigs[loopId]`.
 *
 * - [pauseMs]: trailing pause/hold inside each cycle before repeating (`0 .. periodMs - 1`).
 * - [iterations]: repetition override (`null` = inherit specimen default;
 *   [INFINITE_ITERATIONS] (`0`) = explicit infinite override; `>= 1` = finite repetition count).
 */
@Immutable
@Serializable
data class LoopConfigSpec(
    val pauseMs: Long? = null,
    val iterations: Int? = null,
) {
    companion object {
        /** Explicit infinite repetition override (`∞`), distinguishing infinite from an absent (`null`) override. */
        const val INFINITE_ITERATIONS: Int = 0

        /** Resolves effective repetition count (`null` = infinite) against a specimen's [declaredIterations]. */
        fun resolveIterations(config: LoopConfigSpec?, declaredIterations: Int?): Int? =
            when (val override = config?.iterations) {
                null -> declaredIterations
                INFINITE_ITERATIONS -> null
                else -> override
            }
    }
}

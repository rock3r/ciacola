package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Optional per-loop timing overrides persisted in `.deck.json` under `loopConfigs[loopId]`.
 *
 * - [pauseMs]: trailing pause/hold inside each cycle before repeating (`0 .. periodMs - 1`).
 * - [iterations]: repetition override (`null` = inherit specimen default;
 *   [INFINITE_ITERATIONS] (`0`) = explicit infinite override; `>= 1` = finite repetition count).
 * - [start]: when the loop clock starts on its slide (`null` = when the slide starts to appear,
 *   the original timing). See [LoopStartSpec].
 */
@Immutable
@Serializable
data class LoopConfigSpec(
    val pauseMs: Long? = null,
    val iterations: Int? = null,
    val start: LoopStartSpec? = null,
) {
    /** `true` when every field holds its default, so the entry can be dropped from `loopConfigs`. */
    val isDefault: Boolean
        get() = pauseMs == null && iterations == null && start == null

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

/** What a loop's start is measured from on its slide. */
@Serializable
enum class LoopStartAnchor {
    /** When the slide starts to appear: the start of its incoming transition (the original timing). */
    @SerialName("slide") Slide,

    /** When the slide's incoming cross-slide transition ends. */
    @SerialName("transition") TransitionEnd,

    /**
     * When build step [LoopStartSpec.beat] is reached: the click (or auto-advance) that starts
     * that step's animations, not the moment they settle. Step `0` is reached when the incoming
     * transition ends.
     */
    @SerialName("beat") Beat,
}

/**
 * When a loop starts on its slide: [delayMs] after [after]. Persisted as `loopConfigs[loopId].start`,
 * for example `{ "after": "transition", "delayMs": 300 }` or `{ "after": "beat", "beat": 1 }`.
 *
 * - Before its start the loop holds its first frame, also in stills (image, PDF, thumbnails). A still
 *   has no clock, so it does not apply [delayMs]: from the anchor on it shows the running loop.
 * - A loop that is already running when its slide starts to appear (a shared loop carried over from
 *   the previous slide) keeps running; the start applies where the loop starts.
 * - Stepping back on the slide to before the start resets the loop to its first frame.
 * - [beat] is used only with [LoopStartAnchor.Beat]; a beat past the slide's last one means its last.
 */
@Immutable
@Serializable
data class LoopStartSpec(
    val after: LoopStartAnchor = LoopStartAnchor.Slide,
    val beat: Int? = null,
    val delayMs: Long = 0L,
) {
    /** The beat this start waits for, or `null` when [after] is not [LoopStartAnchor.Beat]. */
    val anchorBeat: Int?
        get() = if (after == LoopStartAnchor.Beat) (beat ?: 0).coerceAtLeast(0) else null

    /**
     * The delay every player uses: [delayMs] limited to `0..`[MAX_DELAY_MS]. Present, Studio and
     * export all read the delay through this value, so they always agree.
     */
    val effectiveDelayMs: Long
        get() = delayMs.coerceIn(0L, MAX_DELAY_MS)

    /** `true` when this start is the original timing, so it can be dropped. */
    val isDefault: Boolean
        get() = after == LoopStartAnchor.Slide && effectiveDelayMs <= 0L

    companion object {
        /** The longest allowed start delay (10 minutes). Validation rejects a longer delay. */
        const val MAX_DELAY_MS: Long = 600_000L
    }
}

package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * How many times an emphasis build plays: a whole number of [Count] iterations, or [Loop] for as
 * long as its beat is held. JSON: a positive integer, or the string `"loop"`.
 */
@Immutable
@Serializable(with = BuildRepeatSerializer::class)
sealed interface BuildRepeat {
    @Immutable
    data class Count(val times: Int) : BuildRepeat

    /**
     * Plays while the beat is held live. Timing, navigation and export lengths count it as one
     * iteration, and stills show the build at rest.
     */
    @Immutable
    data object Loop : BuildRepeat

    companion object {
        const val LOOP: String = "loop"
    }
}

object BuildRepeatSerializer : KSerializer<BuildRepeat> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("BuildRepeat", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: BuildRepeat) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("BuildRepeat only supports JSON serialization.")
        jsonEncoder.encodeJsonElement(
            when (value) {
                is BuildRepeat.Count -> JsonPrimitive(value.times)
                BuildRepeat.Loop -> JsonPrimitive(BuildRepeat.LOOP)
            },
        )
    }

    override fun deserialize(decoder: Decoder): BuildRepeat {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("BuildRepeat only supports JSON deserialization.")
        val prim = jsonDecoder.decodeJsonElement() as? JsonPrimitive
            ?: throw SerializationException("'repeat' must be a whole number or \"loop\".")
        if (prim.isString) {
            if (prim.content == BuildRepeat.LOOP) return BuildRepeat.Loop
            throw SerializationException("'repeat' must be a whole number or \"loop\" (got \"${prim.content}\").")
        }
        val n = prim.intOrNull ?: throw SerializationException("'repeat' must be a whole number or \"loop\" (got ${prim.content}).")
        return BuildRepeat.Count(n)
    }
}

/**
 * Repetition of one planned emphasis track. A pass is one run of the effect ([passMs] long);
 * with [autoReverse] each iteration is a forward pass then the same pass mirrored back.
 *
 * [passes] is what the plan counts (one iteration for a loop); [renderPasses] is how many passes
 * the build can actually draw, which for a loop covers [BuildRepeatTiming.LOOP_HORIZON_MS].
 */
@Immutable
data class TrackRepeat(
    val passMs: Int,
    val passes: Int,
    val autoReverse: Boolean,
    val loops: Boolean,
) {
    val renderPasses: Int
        get() = if (loops) BuildRepeatTiming.loopPasses(passMs, autoReverse) else passes
}

/** Pure timing of repeated and looping emphasis builds, shared by the planner and the renderer. */
object BuildRepeatTiming {
    /** How long a held loop keeps playing before it settles at rest. */
    const val LOOP_HORIZON_MS: Int = 3_600_000

    /** Passes the plan counts for [repeat] and [autoReverse]: a loop counts as one iteration. */
    fun plannedPasses(repeat: BuildRepeat?, autoReverse: Boolean): Int {
        val iterations = when (repeat) {
            null, BuildRepeat.Loop -> 1
            is BuildRepeat.Count -> repeat.times.coerceAtLeast(1)
        }
        return iterations * if (autoReverse) 2 else 1
    }

    /** The repetition of a build with [passMs] per pass, or `null` when it plays once forward. */
    fun trackRepeat(repeat: BuildRepeat?, autoReverse: Boolean, passMs: Int): TrackRepeat? {
        val loops = repeat == BuildRepeat.Loop
        val passes = plannedPasses(repeat, autoReverse)
        if (!loops && passes <= 1) return null
        return TrackRepeat(passMs = passMs.coerceAtLeast(1), passes = passes, autoReverse = autoReverse, loops = loops)
    }

    /** Passes a loop draws: enough to cover [LOOP_HORIZON_MS], whole iterations only. */
    fun loopPasses(passMs: Int, autoReverse: Boolean): Int {
        val passes = ceil(LOOP_HORIZON_MS.toDouble() / passMs.coerceAtLeast(1)).toInt().coerceAtLeast(1)
        return if (autoReverse && passes % 2 != 0) passes + 1 else passes
    }

    /**
     * Folds [fraction] (`0..1` across all [passes]) into the progress of the current pass: forward
     * passes run `0 → 1`, reverse passes `1 → 0`. The very end lands on the last pass's end.
     */
    fun fold(fraction: Float, passes: Int, autoReverse: Boolean): Float {
        if (passes <= 1) return fraction.coerceIn(0f, 1f)
        val f = fraction.toDouble().coerceIn(0.0, 1.0)
        if (f >= 1.0) return if (autoReverse && passes % 2 == 0) 0f else 1f
        val position = f * passes
        val index = floor(position).toInt()
        val local = (position - index).toFloat()
        return if (autoReverse && index % 2 == 1) 1f - local else local
    }

    /** Progress `0..1` of a repeated build [elapsedMs] after its start (or its piece's start). */
    fun progress(elapsedMs: Float, repeat: TrackRepeat): Float {
        if (elapsedMs <= 0f) return 0f
        val passes = repeat.renderPasses
        // Whole passes in double precision, so an hour into a loop still lands on exact frames.
        val position = elapsedMs.toDouble() / repeat.passMs
        if (position >= passes) return if (repeat.autoReverse && passes % 2 == 0) 0f else 1f
        val index = floor(position).toInt()
        val local = (position - index).toFloat()
        return if (repeat.autoReverse && index % 2 == 1) 1f - local else local
    }
}

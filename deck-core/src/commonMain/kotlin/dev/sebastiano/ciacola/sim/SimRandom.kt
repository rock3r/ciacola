package dev.sebastiano.ciacola.sim

/**
 * Counter-based random numbers for simulations: every value is a pure function of
 * `(seed, a, b, c)`, so the order in which particles spawn and the frame rate a simulation is
 * sampled at never change the result.
 *
 * Particles use `a` for the emitter index, `b` for the particle's serial number within that
 * emitter and `c` for the attribute stream (see the `STREAM_*` constants).
 */
object SimRandom {
    const val STREAM_LIFE: Int = 1
    const val STREAM_ANGLE: Int = 2
    const val STREAM_SPEED: Int = 3
    const val STREAM_POSITION_U: Int = 4
    const val STREAM_POSITION_V: Int = 5
    const val STREAM_COLOR: Int = 6
    const val STREAM_SIZE: Int = 7
    const val STREAM_SPIN: Int = 8
    const val STREAM_ROTATION: Int = 9
    const val STREAM_FIELD: Int = 10
    const val STREAM_GLYPH: Int = 11

    private const val GOLDEN: Long = -0x61c8864680b583ebL

    /** 64 well-mixed bits for `(seed, a, b, c)`. */
    fun bits(seed: Int, a: Int, b: Int = 0, c: Int = 0): Long {
        var x = mix(seed.toLong() * GOLDEN + 0x5851f42d4c957f2dL)
        x = mix(x + (a.toLong() + 1) * GOLDEN)
        x = mix(x + (b.toLong() + 1) * GOLDEN)
        x = mix(x + (c.toLong() + 1) * GOLDEN)
        return x
    }

    /** Uniform value in `[0, 1)` with 24 bits of precision. */
    fun unit(seed: Int, a: Int, b: Int = 0, c: Int = 0): Float =
        (bits(seed, a, b, c) ushr 40).toFloat() / (1 shl 24).toFloat()

    /** Uniform value in `[-1, 1)`. */
    fun signed(seed: Int, a: Int, b: Int = 0, c: Int = 0): Float = unit(seed, a, b, c) * 2f - 1f

    /** SplitMix64 finaliser. */
    private fun mix(z0: Long): Long {
        var z = z0
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }
}

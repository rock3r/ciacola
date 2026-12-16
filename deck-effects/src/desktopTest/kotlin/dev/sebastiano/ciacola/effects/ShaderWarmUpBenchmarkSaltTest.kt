package dev.sebastiano.ciacola.effects

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import org.jetbrains.skia.RuntimeEffect

/** Keeps the shader warm-up benchmark's salted variants valid; the benchmark itself is not a test. */
class ShaderWarmUpBenchmarkSaltTest {

    @Test
    fun everySaltedEffectCompilesAndDiffersBySalt() {
        for (effect in ShaderWarmUpBenchmark.effects) {
            val a = ShaderWarmUpBenchmark.salted(effect.sksl, 1L)
            val b = ShaderWarmUpBenchmark.salted(effect.sksl, 2L)
            assertNotEquals(a, b, "${effect.name}: two salts gave the same source")
            assertEquals(a, ShaderWarmUpBenchmark.salted(effect.sksl, 1L), "${effect.name}: salting is not stable")
            for (source in listOf(a, b)) {
                val error = runCatching { RuntimeEffect.makeForShader(source).close() }.exceptionOrNull()
                assertNull(error, "${effect.name}: salted source does not compile: ${error?.message}")
            }
        }
    }

    @Test
    fun csvRowsRoundTrip() {
        val row = ShaderWarmUpBenchmark.Row(2, "Metal", "trace", 1.5, 0.5, 30.0, 12.0, 4.0, 0.25)
        val parsed = ShaderWarmUpBenchmark.Row.parse(row.toCsvLine())
        assertEquals(row.copy(parseFirstMs = 1.5), parsed)
    }
}

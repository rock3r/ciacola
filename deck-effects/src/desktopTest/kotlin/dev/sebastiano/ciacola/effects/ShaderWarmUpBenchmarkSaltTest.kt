package dev.sebastiano.ciacola.effects

import java.io.File
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.skia.RuntimeEffect

/** Keeps the shader warm-up benchmark's salted variants and child runs valid; the benchmark is not a test. */
class ShaderWarmUpBenchmarkSaltTest {

    @Test
    fun everySaltedEffectCompilesAndDiffersBySalt() {
        // 1 and 4001 collided with the old 4000-step salt; the last pair differs only in the top bits.
        val salts = listOf(1L, 2L, 4_001L, Long.MIN_VALUE, -1L, 1L or (1L shl 63), 1L or (1L shl 62))
        for (effect in ShaderWarmUpBenchmark.effects) {
            val sources = salts.map { ShaderWarmUpBenchmark.salted(effect.sksl, it) }
            assertEquals(salts.size, sources.toSet().size, "${effect.name}: two salts gave the same source")
            assertEquals(sources[0], ShaderWarmUpBenchmark.salted(effect.sksl, 1L), "${effect.name}: salting is not stable")
            for (source in sources) {
                val error = runCatching { RuntimeEffect.makeForShader(source).close() }.exceptionOrNull()
                assertNull(error, "${effect.name}: salted source does not compile: ${error?.message}")
            }
        }
    }

    @Test
    fun saltedSourceUsesEveryBitOfTheSalt() {
        val effect = ShaderWarmUpBenchmark.effects.first()
        val base = ShaderWarmUpBenchmark.salted(effect.sksl, 0L)
        for (bit in 0 until 64) {
            assertNotEquals(base, ShaderWarmUpBenchmark.salted(effect.sksl, 1L shl bit), "Bit $bit does not change the source")
        }
    }

    @Test
    fun uniqueSaltsNeverRepeatEvenWhenTheRandomSourceDoes() {
        // A random source that repeats each value: the generator must skip the repeats.
        val repeating = object : Random() {
            private var calls = 0L
            override fun nextLong(): Long = calls++ / 2
        }
        val salts = ShaderWarmUpBenchmark.UniqueSalts(repeating)
        val drawn = List(100) { salts.next() }
        assertEquals(drawn.size, drawn.toSet().size)

        val secure = ShaderWarmUpBenchmark.UniqueSalts()
        val many = List(1_000) { secure.next() }
        assertEquals(many.size, many.toSet().size)
    }

    @Test
    fun childThatNeverExitsIsKilledAtTheDeadline() {
        val dir = Files.createTempDirectory("shader-warmup-hang").toFile()
        try {
            val source = File(dir, "Hang.java")
            source.writeText(
                "public class Hang { public static void main(String[] a) throws Exception { " +
                    "System.out.println(\"started\"); Thread.sleep(Long.MAX_VALUE); } }\n",
            )
            val java = ProcessHandle.current().info().command().orElse("java")
            val started = System.nanoTime()
            val failure = assertFailsWith<ShaderWarmUpBenchmark.ChildTimeoutException> {
                ShaderWarmUpBenchmark.runWithDeadline(listOf(java, source.absolutePath), 3, TimeUnit.SECONDS)
            }
            val elapsedSeconds = (System.nanoTime() - started) / 1e9
            assertTrue(elapsedSeconds < 60, "The deadline did not stop the wait: $elapsedSeconds s")
            val child = ProcessHandle.of(failure.pid)
            assertFalse(child.isPresent && child.get().isAlive, "The child is still running after the deadline")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun childOutputAndExitCodeAreReturned() {
        val java = ProcessHandle.current().info().command().orElse("java")
        val result = ShaderWarmUpBenchmark.runWithDeadline(listOf(java, "-version"), 1, TimeUnit.MINUTES)
        assertEquals(0, result.exitCode)
        assertTrue(result.output.isNotEmpty())
    }

    @Test
    fun csvRowsRoundTrip() {
        val row = ShaderWarmUpBenchmark.Row(2, "Metal", "trace", 1.5, 0.5, 30.0, 12.0, 4.0, 0.25)
        val parsed = ShaderWarmUpBenchmark.Row.parse(row.toCsvLine())
        assertEquals(row.copy(parseFirstMs = 1.5), parsed)
    }
}

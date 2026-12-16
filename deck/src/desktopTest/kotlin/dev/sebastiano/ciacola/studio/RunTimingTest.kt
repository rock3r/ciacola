package dev.sebastiano.ciacola.studio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RunTimingTest {
    @Test
    fun `proc stat cpu time adds user and system ticks after the command name`() {
        // pid (comm) state ppid ... utime=12th field after the name, stime=13th. The name holds spaces and a bracket.
        val stat = "4186 (java (main) x) S 1 4186 4186 0 -1 4194560 100 0 0 0 250 50 0 0 20 0 60 0 123 456 789"
        assertEquals((250L + 50L) * 10_000_000L, procStatCpuNanos(stat))
        assertNull(procStatCpuNanos("garbage"))
    }

    @Test
    fun `cost between two readings and its format`() {
        val start = RunClocks(wallNanos = 0, processCpuNanos = 0, threadCpuNanos = 0, gcCount = 1, gcMillis = 10, jitMillis = 100)
        val end = RunClocks(
            wallNanos = 2_000_000_000,
            processCpuNanos = 3_000_000_000,
            threadCpuNanos = 1_000_000_000,
            gcCount = 4,
            gcMillis = 40,
            jitMillis = 600,
        )
        val cost = RunCost.between(start, end)
        assertEquals(RunCost(wallMs = 2000, processCpuMs = 3000, threadCpuMs = 1000, gcCount = 3, gcMs = 30, jitMs = 500), cost)
        assertEquals(
            "wall 2000 ms, process CPU 3000 ms (1.50 cores), UI thread CPU 1000 ms (50%), GC 3 collections 30 ms, JIT 500 ms",
            cost.format(),
        )
    }

    @Test
    fun `unknown clocks are left out of the format`() {
        val start = RunClocks(0, -1, -1, 0, 0, -1)
        val end = RunClocks(1_000_000_000, -1, -1, 0, 0, -1)
        assertEquals("wall 1000 ms, GC 0 collections 0 ms", RunCost.between(start, end).format())
    }

    @Test
    fun `a live reading has a wall clock and GC counters`() {
        val clocks = RunClocks.read()
        assertTrue(clocks.wallNanos > 0)
        assertTrue(clocks.gcCount >= 0)
    }

    @Test
    fun `slowest items keeps the most costly ones, slowest first`() {
        val slowest = SlowestItems<Int>(3) { it.toLong() }
        listOf(5, 1, 9, 3, 7, 2, 8).forEach(slowest::add)
        assertEquals(listOf(9, 8, 7), slowest.slowest())
    }
}

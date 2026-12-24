package dev.sebastiano.ciacola.document.render

import dev.c5inco.charts.core.Formats
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * How charts write large numbers. `Format.kt` in `third-party/compose-charts-core` has a local change
 * for this, so these tests also fail when an update of the library drops it.
 */
class ChartNumberFormatTest {

    /** The labels of one axis. They all have the same number of decimals. */
    private fun ticks(vararg values: Double): List<String> = values.toList().let { it.map(Formats.forTicks(it)::format) }

    @Test
    fun `axis labels count trillions with a T`() {
        assertEquals(listOf("0", "500B", "900B"), ticks(0.0, 5e11, 9e11))
        assertEquals(listOf("-1.0T", "0", "0.5T", "1.0T"), ticks(-1e12, 0.0, 5e11, 1e12))
    }

    @Test
    fun `axis labels stay short past a thousand trillions`() {
        assertEquals(listOf("0", "500T", "900T"), ticks(0.0, 5e14, 9e14))
        assertEquals(listOf("0", "0.5e15", "1.0e15"), ticks(0.0, 5e14, 1e15))
        assertEquals(listOf("0", "100e300", "200e300"), ticks(0.0, 1e302, 2e302))
    }

    @Test
    fun `a value that rounds up to a thousand takes the next suffix`() {
        val expected = mapOf(
            999_999.4 to "999,999",
            999_999.5 to "1M",
            999_499_999.0 to "999M",
            999_999_999.0 to "1B",
            999_999_999_999.0 to "1T",
            2.5e12 to "2.5T",
            999.9e12 to "1e15",
            2.5e15 to "2.5e15",
            999.9e21 to "1e24",
        )
        for ((value, text) in expected) {
            assertEquals(text, Formats.Readable.format(value), "$value")
            assertEquals("-$text", Formats.Readable.format(-value), "${-value}")
        }
    }
}

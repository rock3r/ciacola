package dev.sebastiano.ciacola.replications.shaders

import dev.sebastiano.ciacola.decks.buildShadersQuickieSpecimens
import dev.sebastiano.ciacola.inspector.lint.MetalSkslDrawProbe
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Measures what the deck check's Metal draw probe costs on the shaders sample deck, with every
 * shader new to the probe, and checks that each bundled shader draws. It prints the time for each
 * specimen and the total, by specimen id only: never the shader source. macOS only.
 */
class ShaderDrawProbeTimingTest {

    @Test
    fun everyBundledShaderDrawsAndTheProbeCostIsPrinted() {
        if (!System.getProperty("os.name").orEmpty().lowercase().contains("mac")) return
        MetalSkslDrawProbe.clearForTesting()
        val declared = buildShadersQuickieSpecimens().all.filter { it.skslSources.isNotEmpty() }
        val rows = StringBuilder()
        var totalNs = 0L
        var count = 0
        val dropped = ArrayList<String>()
        for (decl in declared) {
            decl.skslSources.forEachIndexed { index, sksl ->
                val t0 = System.nanoTime()
                val verdict = MetalSkslDrawProbe.dropsDraw(sksl)
                val ns = System.nanoTime() - t0
                totalNs += ns
                count++
                rows.append(String.format(Locale.US, "  %s[%d]: %.1f ms (dropsDraw=%s)\n", decl.id, index, ns / 1e6, verdict))
                if (verdict != false) dropped += "${decl.id}[$index]=$verdict"
            }
        }
        println("Metal draw probe, cold, $count shaders: total ${String.format(Locale.US, "%.1f", totalNs / 1e6)} ms\n$rows")
        assertTrue(dropped.isEmpty(), "shaders the probe could not confirm: $dropped")
    }
}

package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.c5inco.charts.compose.ChartFrame
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import kotlin.test.Test

/** Malformed or extreme chart data draws something sensible instead of throwing (#73 review). */
@OptIn(ExperimentalTestApi::class)
class ChartEdgeCaseRenderTest {

    private val huge = 1e308
    private val cases: List<Pair<String, ChartPayload>> = ChartType.entries.flatMap { type ->
        listOf(
            "$type all zero" to ChartPayload(type, listOf("a", "b"), listOf(ChartSeries("s", listOf(0.0, 0.0)))),
            "$type negative" to ChartPayload(type, listOf("a", "b"), listOf(ChartSeries("s", listOf(-3.0, -1.0)))),
            "$type infinite" to ChartPayload(type, listOf("a", "b"), listOf(ChartSeries("s", listOf(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)))),
            "$type huge" to ChartPayload(type, listOf("a", "b", "c"), listOf(ChartSeries("s", listOf(huge, huge, -huge)))),
            "$type one category" to ChartPayload(type, listOf("a"), listOf(ChartSeries("s", listOf(1.0)))),
            "$type no values" to ChartPayload(type, listOf("a", "b"), listOf(ChartSeries("s", emptyList()))),
            "$type too many values" to ChartPayload(type, listOf("a"), listOf(ChartSeries("s", listOf(1.0, 2.0, 3.0)))),
            "$type no categories" to ChartPayload(type, emptyList(), listOf(ChartSeries("s", listOf(1.0)))),
            "$type duplicate labels" to ChartPayload(type, listOf("a", "a", ""), listOf(ChartSeries("s", listOf(1.0, 2.0, 3.0)), ChartSeries("s", listOf(3.0, 2.0, 1.0)))),
            "$type many" to ChartPayload(type, List(5_000) { "c$it" }, List(4) { s -> ChartSeries("s$s", List(5_000) { (it * (s + 1)).toDouble() }) }),
        )
    }

    @Test
    fun `edge-case charts render without throwing, mid-entrance and at rest`() {
        val style = deckChartStyle(Color.White, Color.Black, listOf(Color.Red, Color.Green), 12.0, Density(1f))
        for ((name, payload) in cases) {
            val spec = payload.toChartSpec() ?: continue
            for (progress in listOf(0.5f, 1f)) {
                try {
                    runComposeUiTest {
                        setContent {
                            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                                ChartFrame(spec = spec, progress = { progress }, style = style, modifier = Modifier.size(320.dp, 200.dp).testTag("chart"))
                            }
                        }
                        onNodeWithTag("chart").captureToImage()
                    }
                } catch (t: Throwable) {
                    throw AssertionError("$name at $progress threw", t)
                }
            }
        }
    }
}

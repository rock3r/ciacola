package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A data chart, drawn by the vendored compose-charts renderer. Bar, line and area charts plot each
 * of [series] across [categories]; a pie chart takes the single series' values as its slices, one
 * per category. Changing the data with a `change` build (`"set": { "chart": { ... } }`) animates
 * from the old chart to the new one: matched marks move, new ones grow, removed ones fade. An
 * `enter` build grows the marks in from the baseline as the node appears. Both run on the deck's
 * timeline, so scrubbing, stepping back and export repeat the same frames.
 */
@Immutable
@Serializable
data class ChartPayload(
    val type: ChartType = ChartType.Bar,
    val categories: List<String> = emptyList(),
    val series: List<ChartSeries> = emptyList(),
    /** Series colours (theme tokens or hex), in order; the theme's palette when empty. */
    val colors: List<String> = emptyList(),
    /** Axis label size in slide units; [DEFAULT_CHART_LABEL_SIZE] when omitted, zero or negative. */
    val labelSize: Double? = null,
)

const val DEFAULT_CHART_LABEL_SIZE: Double = 24.0

@Immutable
@Serializable
data class ChartSeries(val name: String, val values: List<Double> = emptyList())

@Serializable
enum class ChartType {
    @SerialName("bar") Bar,
    @SerialName("stackedBar") StackedBar,
    @SerialName("line") Line,
    @SerialName("area") Area,
    @SerialName("pie") Pie,
}

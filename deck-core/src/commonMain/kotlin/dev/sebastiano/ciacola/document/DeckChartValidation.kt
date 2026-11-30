package dev.sebastiano.ciacola.document

/**
 * Lint for `chart` nodes, on the chart as authored and as each `change` build that sets `chart`
 * leaves it:
 *
 * - `CHART_EMPTY`: no series, or no categories for a bar, line or area chart; nothing is drawn.
 * - `CHART_SERIES_LENGTH`: a series has more or fewer values than there are categories; missing
 *   values leave gaps and extra ones are ignored.
 * - `CHART_PIE_SERIES`: a pie with more than one series draws only the first.
 * - `CHART_PIE_NEGATIVE`: negative pie values draw as empty slices.
 */
internal object DeckChartValidation {

    fun validate(node: NodeSpec, chart: ChartPayload, address: String, issues: MutableList<DocumentIssue>) {
        check(chart, "$address/chart", issues)
        for ((index, build) in node.builds.withIndex()) {
            if (build !is Build.Change || !build.set.containsKey("chart")) continue
            val after = JsonMergePatch.resolveNodeAfterBuild(node, index).chart ?: continue
            if (after != chart) check(after, "$address/builds[$index]/set/chart", issues)
        }
    }

    private fun check(chart: ChartPayload, address: String, issues: MutableList<DocumentIssue>) {
        val pie = chart.type == ChartType.Pie
        if (chart.series.isEmpty() || (!pie && chart.categories.isEmpty())) {
            issues += warning("CHART_EMPTY", address, "The chart has no ${if (chart.series.isEmpty()) "series" else "categories"}, so nothing is drawn.")
            return
        }
        if (pie && chart.series.size > 1) {
            issues += warning("CHART_PIE_SERIES", "$address/series", "A pie draws one series; only '${chart.series.first().name}' is shown.")
        }
        for ((i, s) in (if (pie) chart.series.take(1) else chart.series).withIndex()) {
            if (s.values.size != chart.categories.size) {
                issues += warning(
                    "CHART_SERIES_LENGTH",
                    "$address/series[$i]",
                    "Series '${s.name}' has ${s.values.size} values for ${chart.categories.size} categories; missing values leave gaps and extra ones are ignored.",
                )
            }
            if (pie && s.values.any { it < 0.0 }) {
                issues += warning("CHART_PIE_NEGATIVE", "$address/series[$i]", "Negative values in a pie are drawn as empty slices.")
            }
        }
    }

    private fun warning(code: String, address: String, message: String) = DocumentIssue(IssueSeverity.LintWarning, code, address, message)
}

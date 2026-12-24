package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonObject

/**
 * Lint for `chart` nodes, on the chart as authored and as each `change` build that sets `chart`
 * leaves it:
 *
 * - `CHART_EMPTY`: no series, or no categories for a bar, line or area chart; nothing is drawn.
 * - `CHART_SERIES_LENGTH`: a series has more or fewer values than there are categories; missing
 *   values leave gaps and extra ones are ignored.
 * - `CHART_PIE_SERIES`: a pie with more than one series draws only the first.
 * - `CHART_PIE_NEGATIVE`: negative pie values draw as empty slices.
 * - `CHART_VALUE_NOT_FINITE`: a value too large to represent (such as `1e999`) is drawn as a gap.
 * - `CHART_LABEL_SIZE`: a `labelSize` of zero or less is ignored and the default is used.
 * - `CHART_BY_COARSENED`: a chart `by` unit the chart type cannot split as asked, and the unit it
 *   falls back to ([ChartDelivery.effectiveUnit]).
 *
 * And for `perBeat` enter builds ([validatePerBeat]):
 *
 * - `BUILD_PER_BEAT_UNSUPPORTED`: `perBeat` without a chart or table unit that splits the node; the build
 *   plays on its own beat.
 * - `BUILD_PER_BEAT_BEATS`: the slide ends before the last piece's beat; the remaining pieces
 *   arrive on the last beat.
 */
internal object DeckChartValidation {

    fun validate(node: NodeSpec, chart: ChartPayload, address: String, issues: MutableList<DocumentIssue>) {
        check(chart, "$address/chart", issues)
        checkLabelSize(chart, "$address/chart", issues)
        for ((index, build) in node.builds.withIndex()) {
            if (build !is Build.Change || !build.set.containsKey("chart")) continue
            // A patch that does not decode is reported as SET_INVALID_PATCH by the build checks.
            val after = runCatching { JsonMergePatch.resolveNodeAfterBuild(node, index) }.getOrNull()?.chart ?: continue
            if (after != chart) check(after, "$address/builds[$index]/set/chart", issues)
            if ("labelSize" in (build.set["chart"] as? JsonObject).orEmpty()) {
                checkLabelSize(after, "$address/builds[$index]/set/chart", issues)
            }
        }
        for ((index, build) in node.builds.withIndex()) {
            val by = when (build) {
                is Build.Enter -> build.by
                is Build.Exit -> build.by
                else -> continue
            }
            if (!ChartDelivery.isChartUnit(by)) continue
            // The chart type when the build starts, after any change before it.
            val type = ChartDelivery.nodeAtBuild(node, index)?.chart?.type ?: continue
            val unit = ChartDelivery.effectiveUnit(type, by)
            if (unit != by && unit != DeliveryBy.Whole) {
                issues += warning(
                    "CHART_BY_COARSENED",
                    "$address/builds[$index]/by",
                    "A ${type.name.lowercase()} chart cannot deliver '${by.wire()}'; it delivers by '${unit.wire()}'.",
                )
            }
        }
    }

    fun validatePerBeat(
        node: NodeSpec,
        buildIndex: Int,
        build: Build.Enter,
        lastBeat: Int,
        effects: BuildEffectRegistry,
        address: String,
        issues: MutableList<DocumentIssue>,
    ) {
        if (!build.perBeat) return
        // A patch that does not decode is reported as SET_INVALID_PATCH by the build checks.
        val resolved = ChartDelivery.nodeAtBuild(node, buildIndex) ?: return
        if (!DataDelivery.isDataUnit(build.by) || !PieceDelivery.deliversPieces(effects.find(build.effect), build.by, resolved)) {
            issues += warning(
                "BUILD_PER_BEAT_UNSUPPORTED",
                "$address/perBeat",
                "'perBeat' steps through the pieces of a chart or table with a chart or table 'by' unit; this build plays on beat ${build.beat}.",
            )
            return
        }
        val noun = if (resolved.table != null) "table" else "chart"
        val pieces = DataDelivery.dataPieces(resolved, build.by).size
        val missing = build.beat + pieces - 1 - lastBeat
        if (missing > 0) {
            issues += warning(
                "BUILD_PER_BEAT_BEATS",
                "$address/perBeat",
                "The $noun has $pieces pieces from beat ${build.beat}, so the slide needs $missing more " +
                    "${if (missing == 1) "beat" else "beats"}; the remaining pieces arrive on its last beat.",
            )
        }
    }

    private fun DeliveryBy.wire(): String = name.replaceFirstChar { it.lowercase() }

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
            if (s.values.any { it.isInfinite() }) {
                issues += warning("CHART_VALUE_NOT_FINITE", "$address/series[$i]", "Series '${s.name}' has a value too large to plot; it is drawn as a gap.")
            }
            if (pie && s.values.any { it < 0.0 }) {
                issues += warning("CHART_PIE_NEGATIVE", "$address/series[$i]", "Negative values in a pie are drawn as empty slices.")
            }
        }
    }

    private fun checkLabelSize(chart: ChartPayload, address: String, issues: MutableList<DocumentIssue>) {
        val size = chart.labelSize ?: return
        if (size > 0.0) return
        val shown = CanonicalJson.formatShortestDecimal(size)
        val default = CanonicalJson.formatShortestDecimal(DEFAULT_CHART_LABEL_SIZE)
        issues += warning(
            "CHART_LABEL_SIZE",
            "$address/labelSize",
            "labelSize $shown is not greater than 0, so the default of $default is used. Set a size above 0, or leave labelSize out.",
        )
    }

    private fun warning(code: String, address: String, message: String) = DocumentIssue(IssueSeverity.LintWarning, code, address, message)
}

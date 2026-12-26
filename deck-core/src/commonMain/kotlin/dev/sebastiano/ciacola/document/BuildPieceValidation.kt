package dev.sebastiano.ciacola.document

/**
 * Checks of the pieces that an enter, exit or emphasis build delivers. They read the node that the planner
 * takes the pieces from ([PieceDelivery.nodeWhenBuildStarts]), because a change before the build can give the
 * node another text or chart type.
 *
 * - `BUILD_BY_UNSUPPORTED`: `by` asks for pieces that the effect or the node cannot deliver.
 * - `MANUAL_DELAY_DANGLING_FRAGMENT`: a manual delay names a piece that the text does not have.
 */
internal object BuildPieceValidation {

    fun validateUnit(
        effect: BuildEffectDeclaration?,
        by: DeliveryBy,
        node: NodeSpec,
        build: Build,
        buildIndex: Int,
        address: String,
        issues: MutableList<DocumentIssue>,
    ) {
        // A change cannot turn a node into another kind, so only the type of a chart can make a difference.
        val shown = if (node.chart != null && ChartDelivery.isChartUnit(by)) ChartDelivery.nodeAtBuild(node, buildIndex) ?: node else node
        val reason = PieceDelivery.unsupportedReason(effect, by, shown, isEmphasis = build is Build.Emphasis) ?: return
        issues += warning("BUILD_BY_UNSUPPORTED", "$address/by", "$reason; it plays on the whole node.")
    }

    /** [by] is a unit that splits text. */
    fun validateManualDelays(
        stagger: Stagger?,
        by: DeliveryBy,
        node: NodeSpec,
        build: Build,
        buildIndex: Int,
        address: String,
        issues: MutableList<DocumentIssue>,
    ) {
        if (node.text == null || stagger == null || stagger.manual.isEmpty()) return
        // A change that does not decode has its own error (`SET_INVALID_PATCH`).
        val text = runCatching { PieceDelivery.nodeWhenBuildStarts(node, build, buildIndex, by).text }.getOrNull() ?: return
        val pieces = TextTokenizer.tokenizeForDelivery(text.value.plainText, by).mapTo(HashSet()) { it.address }
        for (key in stagger.manual.keys) {
            if (key in pieces) continue
            issues += warning("MANUAL_DELAY_DANGLING_FRAGMENT", address, "Manual stagger entry '$key' addresses no fragment in text.")
        }
    }

    private fun warning(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintWarning, code, address, message)
}

package dev.sebastiano.ciacola.document

/**
 * The checks of a text's `morph` timing, `layout` and `verticalAlign`. A curve that the drawing code
 * cannot play is a load error, as for every other timing curve.
 */
internal object TextValueChecks {

    fun check(node: NodeSpec, address: String, issues: MutableList<DocumentIssue>) {
        val text = node.text ?: return
        text.morph?.let { morph ->
            DeckValidationHelpers.validatePhases(morph.phases, "$address/morph", issues)
            DeckValidationHelpers.validateStagger(morph.stagger, "$address/morph", isTextContext = true, issues = issues)
        }
        if (text.layout != null && text.layout !in TextLayouts.ALL) {
            issues += lintError("INVALID_TEXT_LAYOUT", address, "Text layout must be one of ${TextLayouts.ALL.joinToString()}, got '${text.layout}'.")
        }
        if (text.verticalAlign != null && text.verticalAlign !in TextVerticalAligns.ALL) {
            issues += lintError(
                "INVALID_TEXT_VERTICAL_ALIGN",
                address,
                "Text verticalAlign must be one of ${TextVerticalAligns.ALL.joinToString()}, got '${text.verticalAlign}'.",
            )
        }
    }

    private fun lintError(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintError, code, address, message)
}

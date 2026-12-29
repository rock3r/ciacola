package dev.sebastiano.ciacola.document

/**
 * Lint warning `UNKNOWN_LAYOUT_NAME`: an `align`, `alignItems`, `justify` or image `fit` that the
 * renderer does not know, such as CSS's `space-between` or `flex-end`. The renderer reads such a name
 * as the default, so without the warning the slide just looks wrong. Names are case-insensitive.
 *
 * Keep the names in step with [parseBoxAlignment] and, in `deck-effects`, `parseHorizontalAlignment`,
 * `parseVerticalAlignment`, the two `parse…Arrangement` functions, `parseTextAlign` and
 * `parseDocumentContentScale`.
 */
internal object LayoutNameChecks {
    private val BOX_PLACES = listOf(
        "topStart", "topCenter", "topEnd", "centerStart", "center", "centerEnd", "bottomStart", "bottomCenter", "bottomEnd",
    )
    private val BOX_ALIASES = listOf(
        "topLeft", "top", "topRight", "centerLeft", "left", "start", "centerRight", "right", "end", "bottomLeft", "bottom", "bottomRight",
    )
    private val SPREADS = listOf("spaceBetween", "spaceAround", "spaceEvenly")
    private val LINE_PLACES = listOf("start", "center", "end")
    private val TEXT_ALIGNS = listOf("start", "center", "end", "justify")
    private val IMAGE_FITS = listOf("contain", "cover", "fill", "fitWidth", "fitHeight", "none")

    fun check(node: NodeSpec, address: String, issues: MutableList<DocumentIssue>) {
        checkName("align", node.align, BOX_PLACES, BOX_ALIASES, "topStart", address, issues)
        checkName("alignItems", node.stack?.alignItems, BOX_PLACES, BOX_ALIASES + "stretch", "topStart", address, issues)
        node.row?.let { row ->
            // DECK-SCHEMA lists `stretch`, which is drawn as `start`.
            checkName("alignItems", row.alignItems, LINE_PLACES, listOf("top", "bottom", "stretch"), "start", address, issues)
            checkName("justify", row.justify, LINE_PLACES + SPREADS, listOf("left", "right"), "start", address, issues)
        }
        node.column?.let { column ->
            checkName("alignItems", column.alignItems, LINE_PLACES, listOf("left", "right", "stretch"), "start", address, issues)
            checkName("justify", column.justify, LINE_PLACES + SPREADS, listOf("top", "bottom"), "start", address, issues)
        }
        checkName("text align", node.text?.align, TEXT_ALIGNS, listOf("left", "right"), "start", address, issues)
        checkName("image fit", node.image?.fit, IMAGE_FITS, emptyList(), "contain", address, issues)
    }

    private fun checkName(
        field: String,
        value: String?,
        names: List<String>,
        aliases: List<String>,
        drawnAs: String,
        address: String,
        issues: MutableList<DocumentIssue>,
    ) {
        if (value == null || (names + aliases).any { it.equals(value, ignoreCase = true) }) return
        issues += DocumentIssue(
            IssueSeverity.LintWarning,
            "UNKNOWN_LAYOUT_NAME",
            address,
            "Unknown $field '$value', drawn as '$drawnAs'. Use one of ${names.joinToString()}.",
        )
    }
}

package dev.sebastiano.ciacola.document

/**
 * Lint warnings for layout names that the renderer does not use as written. Without them the slide
 * just looks wrong.
 *
 * - `UNKNOWN_LAYOUT_NAME`: an `align`, `alignItems`, `justify` or `fit` that the renderer does not
 *   know, such as CSS's `space-between` or `flex-end`. Names are case-insensitive, except the `fit`
 *   of code.
 * - `ALIGN_IN_ROW_OR_COLUMN`: an `align` on a child of a `row` or a `column`, which place their
 *   children by their own `alignItems`.
 *
 * Keep the names in step with [parseBoxAlignment] and, in `deck-effects`, `parseHorizontalAlignment`,
 * `parseVerticalAlignment`, the two `parse…Arrangement` functions, `parseTextAlign`,
 * `parseDocumentContentScale` and `WarpCodeAdapter`.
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
    private val CODE_FITS = listOf("fillWidth", "compact", "shrinkToWidth")

    /** The name that Studio and Magic Move use for code without a `fit`. It is drawn as that. */
    private const val DEFAULT_CODE_FIT = "default"

    /** Checks [node], which the container [parent] holds, or the slide itself when it is `null`. */
    fun check(node: NodeSpec, parent: NodeSpec?, address: String, issues: MutableList<DocumentIssue>) {
        checkAlign(node, parent, address, issues)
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
        checkCodeFit(node.code?.fit, address, issues)
        node.forEachFill { place, fill ->
            when (place) {
                FillPlace.Surface -> checkFillFit("surface", fill, withoutFit = "cover", address, issues)
                FillPlace.Shape -> checkFillFit("shape fill", fill, withoutFit = "fill", address, issues)
                FillPlace.Lens -> checkLensFit(fill, address, issues)
            }
        }
    }

    /** Checks the background of a slide. The background of a theme is a color, so it has no `fit`. */
    fun checkBackground(background: Fill?, address: String, issues: MutableList<DocumentIssue>) {
        if (background != null) checkFillFit("background", background, withoutFit = "cover", address, issues)
    }

    private fun checkAlign(node: NodeSpec, parent: NodeSpec?, address: String, issues: MutableList<DocumentIssue>) {
        val align = node.align ?: return
        if (parent == null || (parent.row == null && parent.column == null)) {
            checkName("align", align, BOX_PLACES, BOX_ALIASES, "topStart", address, issues)
            return
        }
        val container = if (parent.row != null) "row" else "column"
        issues += warning(
            "ALIGN_IN_ROW_OR_COLUMN",
            address,
            "The align '$align' does nothing, because '${parent.id}' is a $container. " +
                "Use alignItems of the $container, which places all its children.",
        )
    }

    private fun checkCodeFit(fit: String?, address: String, issues: MutableList<DocumentIssue>) {
        if (fit == null || fit == DEFAULT_CODE_FIT || fit in CODE_FITS) return
        issues += unknownName(
            address,
            "Unknown code fit '$fit', drawn as code without a fit, so the card is as wide as the code. " +
                "Use one of ${CODE_FITS.joinToString()}, in the same letter case.",
        )
    }

    /** An unknown `fit` is not drawn as the default of its place, [withoutFit]: `parseDocumentContentScale` reads it as `contain`. */
    private fun checkFillFit(place: String, fill: Fill, withoutFit: String, address: String, issues: MutableList<DocumentIssue>) {
        val fit = unknownFitOf(fill) ?: return
        issues += unknownName(
            address,
            "Unknown $place image fit '$fit', drawn as 'contain'. Use one of ${IMAGE_FITS.joinToString()}. " +
                "Without a fit, it is '$withoutFit'.",
        )
    }

    /** `DocumentLoupeStage` reads only a solid `lensFill`. */
    private fun checkLensFit(fill: Fill, address: String, issues: MutableList<DocumentIssue>) {
        val fit = unknownFitOf(fill) ?: return
        issues += unknownName(
            address,
            "Unknown lensFill image fit '$fit'. The image is not drawn with any fit, because a lens draws only a solid color. Use a color.",
        )
    }

    private fun unknownFitOf(fill: Fill): String? =
        (fill as? Fill.Image)?.image?.fit?.takeIf { fit -> IMAGE_FITS.none { it.equals(fit, ignoreCase = true) } }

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
        issues += unknownName(address, "Unknown $field '$value', drawn as '$drawnAs'. Use one of ${names.joinToString()}.")
    }

    private fun unknownName(address: String, message: String) = warning("UNKNOWN_LAYOUT_NAME", address, message)

    private fun warning(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintWarning, code, address, message)
}

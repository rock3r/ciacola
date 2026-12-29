package dev.sebastiano.ciacola.document

/**
 * Lint errors for sizes that cannot be drawn:
 *
 * - `NEGATIVE_PADDING`: a side of a `padding` below 0; it is drawn as 0.
 * - `NEGATIVE_CORNER_RADIUS`: a `cornerRadius` below 0; it is drawn as 0.
 * - `INVALID_TEXT_SIZE`: a text `size` of 0 or less, on a text, a run or a theme typography role.
 * - `NEGATIVE_LINE_HEIGHT`: a `lineHeight` below 0; the text is drawn as if it had none.
 */
internal object DrawnNumberChecks {

    fun check(node: NodeSpec, address: String, issues: MutableList<DocumentIssue>) {
        for (container in listOfNotNull(node.stack, node.row, node.column)) {
            checkPadding(container.padding, address, issues)
            checkSurface(container.surface, address, issues)
        }
        node.code?.let { checkSurface(it.surface, address, issues) }
        node.shape?.let { checkCornerRadius(it.cornerRadius, address, issues) }
        node.text?.let { text ->
            checkSurface(text.surface, address, issues)
            checkSize(text.size, address, issues)
            (text.value as? RichTextValue.Runs)?.runs?.forEach { checkSize(it.size, address, issues) }
            checkLineHeight(text.lineHeight, address, issues)
        }
    }

    /** Checks a theme's typography role. */
    fun checkRole(style: TextStyleOverride, address: String, issues: MutableList<DocumentIssue>) {
        checkSize(style.size, address, issues)
        checkLineHeight(style.lineHeight, address, issues)
    }

    private fun checkSurface(surface: SurfaceSpec?, address: String, issues: MutableList<DocumentIssue>) {
        if (surface == null) return
        checkPadding(surface.padding, address, issues)
        checkCornerRadius(surface.cornerRadius, address, issues)
    }

    private fun checkPadding(padding: PaddingSpec?, address: String, issues: MutableList<DocumentIssue>) {
        if (padding == null) return
        val lowest = minOf(padding.left, padding.top, minOf(padding.right, padding.bottom))
        if (lowest < 0.0) {
            issues += lintError("NEGATIVE_PADDING", address, "padding must be >= 0 on every side, got $lowest; it is drawn as 0.")
        }
    }

    private fun checkCornerRadius(radius: Double?, address: String, issues: MutableList<DocumentIssue>) {
        if (radius != null && radius < 0.0) {
            issues += lintError("NEGATIVE_CORNER_RADIUS", address, "cornerRadius must be >= 0, got $radius; it is drawn as 0.")
        }
    }

    private fun checkSize(size: Double?, address: String, issues: MutableList<DocumentIssue>) {
        if (size != null && size <= 0.0) {
            issues += lintError("INVALID_TEXT_SIZE", address, "Text size must be > 0, got $size.")
        }
    }

    private fun checkLineHeight(lineHeight: Double?, address: String, issues: MutableList<DocumentIssue>) {
        if (lineHeight != null && lineHeight < 0.0) {
            issues += lintError("NEGATIVE_LINE_HEIGHT", address, "lineHeight must be >= 0, got $lineHeight; it is ignored.")
        }
    }

    private fun lintError(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintError, code, address, message)
}

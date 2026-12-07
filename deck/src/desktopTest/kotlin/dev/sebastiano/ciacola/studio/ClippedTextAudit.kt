package dev.sebastiano.ciacola.studio

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.toSize

/**
 * Finds every piece of read-only text under [root] that the user sees cut off. A text node fails
 * when:
 * - its own box is shorter or narrower than the lines it laid out, so the text draws clipped, as
 *   when a parent forces a height smaller than the text's line height; or
 * - an enclosing layout cuts its box: its bounds in the root ([SemanticsNode.boundsInRoot], cut to
 *   every ancestor's bounds) are smaller than the box it was laid out at. A scrolling container
 *   that cuts it at its viewport edge is expected and does not count; neither does text that is
 *   scrolled out of view.
 *
 * The check reads the layout the text actually produced ([SemanticsActions.GetTextLayoutResult]) and
 * the bounds Compose placed it at, so it does not depend on pixels, timing or fonts. Editable text
 * is skipped: a text field scrolls its own content on purpose. Each result names the text (cut to
 * [MAX_LABEL] characters) and what cut it.
 */
internal fun clippedTextViolations(root: SemanticsNode, tolerancePx: Float = 1f): List<String> {
    val out = mutableListOf<String>()

    fun check(node: SemanticsNode, allowed: Rect) {
        val config = node.config
        val getLayout = config.getOrNull(SemanticsActions.GetTextLayoutResult) ?: return
        if (config.getOrNull(SemanticsProperties.EditableText) != null) return
        val text = config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        if (text.isBlank()) return
        val label = "\"${text.take(MAX_LABEL)}\"" + (config.getOrNull(SemanticsProperties.TestTag)?.let { " [$it]" } ?: "")

        val unclipped = Rect(node.positionInRoot, node.size.toSize())
        val expected = unclipped.intersect(allowed)
        // Scrolled out of view: nothing to see, so nothing to judge.
        if (expected.width <= tolerancePx || expected.height <= tolerancePx) return

        val results = mutableListOf<TextLayoutResult>()
        getLayout.action?.invoke(results)
        results.firstOrNull()?.let { layout ->
            // Where the glyphs actually go: the last line's bottom, and each line's ink extent.
            val linesBottom = layout.getLineBottom(layout.lineCount - 1)
            val linesLeft = (0 until layout.lineCount).minOf { layout.getLineLeft(it) }
            val linesRight = (0 until layout.lineCount).maxOf { layout.getLineRight(it) }
            if (linesBottom > layout.size.height + tolerancePx) {
                out += "$label is cut vertically: its lines need ${linesBottom}px, its box is ${layout.size.height}px tall"
            }
            if (linesLeft < -tolerancePx || linesRight > layout.size.width + tolerancePx) {
                out += "$label is cut horizontally: its lines span $linesLeft..${linesRight}px, its box is ${layout.size.width}px wide"
            }
        }

        val actual = node.boundsInRoot
        if (actual.left > expected.left + tolerancePx ||
            actual.top > expected.top + tolerancePx ||
            actual.right < expected.right - tolerancePx ||
            actual.bottom < expected.bottom - tolerancePx
        ) {
            out += "$label is cut by an enclosing layout: it is laid out at $unclipped but only $actual shows"
        }
    }

    fun visit(node: SemanticsNode, allowed: Rect) {
        check(node, allowed)
        val config = node.config
        val scrolls = config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null ||
            config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null
        // A scrolling container may cut its content at its viewport: that is how scrolling looks.
        val childAllowed = if (scrolls) allowed.intersect(node.boundsInRoot) else allowed
        for (child in node.children) visit(child, childAllowed)
    }

    visit(root, root.boundsInRoot)
    return out
}

/**
 * [clippedTextViolations] for every root on screen (the window's content and any open popup or
 * tooltip), read from the unmerged semantics tree so each `Text` is its own node.
 */
@OptIn(ExperimentalTestApi::class)
internal fun SemanticsNodeInteractionsProvider.clippedTextOnScreen(): List<String> =
    onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().flatMap { clippedTextViolations(it) }

private const val MAX_LABEL = 40

package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.isWidthlessTextBox

/**
 * Lets a text box inside a row or column lay out as it does in a stack: a text box without a width
 * is not limited in width, and no text box is limited in height. A text area, and any other node,
 * keeps the constraints the row or column gives.
 *
 * The child still reports a size inside the row's or column's constraints, so the flow arranges its
 * children as before, and the text runs past that size, as it does past a stack's edge.
 * [nodeProvider] is read at layout time, so a change build that turns a box into an area, or gives
 * it a width, applies at once.
 */
internal fun Modifier.flowChildTextBoxConstraints(nodeProvider: () -> NodeSpec?): Modifier = layout { measurable, constraints ->
    val node = nodeProvider()
    if (node?.text?.isTextBox != true) {
        val placeable = measurable.measure(constraints)
        return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
    val placeable = measurable.measure(
        constraints.copy(
            maxWidth = if (node.isWidthlessTextBox) Constraints.Infinity else constraints.maxWidth,
            maxHeight = Constraints.Infinity,
        ),
    )
    layout(
        placeable.width.coerceIn(constraints.minWidth, constraints.maxWidth),
        placeable.height.coerceIn(constraints.minHeight, constraints.maxHeight),
    ) {
        placeable.place(0, 0)
    }
}

package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.constrain
import dev.sebastiano.ciacola.document.NodeSpec
import kotlin.math.roundToInt

/**
 * One empty box per placed node, at the node's chrome rect (at least 16 px per side), with the
 * test tags `ciacola-doc-stage-node-<id>` and, when selected, `ciacola-doc-stage-handles-<id>`.
 *
 * The boxes read the node rects in the layout phase, so a scrub or playback that moves the nodes
 * lays them out again without recomposing them. Composition reads only which nodes are placed,
 * through a derived state that changes when a node is placed or removed.
 *
 * [chromeRect] gives a node's drawn rect in stage units, or `null` before the node is placed.
 */
@Composable
internal fun StageNodeTestBoxes(
    nodes: List<NodeSpec>,
    selectedIds: Set<String>,
    scale: Float,
    chromeRect: (NodeSpec) -> Rect?,
) {
    // The boxes keep one rect reader for their lifetime and it calls the latest [chromeRect].
    val latestChromeRect = remember { arrayOfNulls<(NodeSpec) -> Rect?>(1).also { it[0] = chromeRect } }
    SideEffect { latestChromeRect[0] = chromeRect }
    val rectOf: (NodeSpec) -> Rect? = remember { { node -> latestChromeRect[0]?.invoke(node) } }
    val placedNodes by remember(nodes) {
        derivedStateOf(structuralEqualityPolicy()) { nodes.filter { rectOf(it) != null } }
    }
    for (node in placedNodes) {
        key(node.id) {
            StageNodeTestBox(node = node, selected = node.id in selectedIds, scale = scale, rectOf = rectOf)
        }
    }
}

@Composable
private fun StageNodeTestBox(
    node: NodeSpec,
    selected: Boolean,
    scale: Float,
    rectOf: (NodeSpec) -> Rect?,
) {
    val id = node.id
    Box(
        modifier = Modifier
            // The same placement as `offset { … }.size(w, h)`: a fixed size inside the incoming
            // constraints, moved to the rect's top-left corner.
            .layout { measurable, constraints ->
                val px = (rectOf(node) ?: Rect.Zero).scaled(scale)
                val w = px.width.coerceAtLeast(16f).toDp().roundToPx().coerceAtLeast(0)
                val h = px.height.coerceAtLeast(16f).toDp().roundToPx().coerceAtLeast(0)
                val placeable = measurable.measure(constraints.constrain(Constraints.fixed(w, h)))
                layout(placeable.width, placeable.height) {
                    placeable.placeRelative(IntOffset(px.left.roundToInt(), px.top.roundToInt()))
                }
            }
            .then(if (selected) Modifier.testTag("ciacola-doc-stage-handles-$id") else Modifier)
            .testTag("ciacola-doc-stage-node-$id"),
    )
}

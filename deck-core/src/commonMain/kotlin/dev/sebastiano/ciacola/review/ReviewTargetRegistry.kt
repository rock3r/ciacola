package dev.sebastiano.ciacola.review

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import dev.sebastiano.ciacola.document.NodeContentExtent
import dev.sebastiano.ciacola.document.NodeSpec

interface ReviewStageBridge {
    fun updateSceneHeader(header: String)
    fun updateSceneTitle(title: String) {}
    fun registerTarget(
        key: Any,
        kind: String,
        label: String,
        textSnippet: String,
        isContainer: Boolean,
        coordinates: LayoutCoordinates,
        nodeId: String? = null,
        /**
         * The document node whose own layer transform (`scale` about `origin`, `rotation`,
         * `offset`) applies after [coordinates], or `null`. The stage maps [coordinates] through it
         * with `NodeDrawTransform.drawnBoundsIn`, so the target covers what the node draws.
         */
        drawnNode: NodeSpec? = null,
        /**
         * The part of [coordinates] the node draws in, when it draws less than its layout box (a
         * code card that hugs its code). The stage clips the target to it. `null` fills the box.
         */
        contentExtent: NodeContentExtent? = null,
    )
    fun unregisterTarget(key: Any)
}

val LocalReviewStageBridge = staticCompositionLocalOf<ReviewStageBridge?> { null }

@Composable
fun ReportSceneHeader(header: String) {
    val bridge = LocalReviewStageBridge.current ?: return
    SideEffect {
        bridge.updateSceneHeader(header)
    }
}

@Composable
fun Modifier.reviewTarget(
    kind: String,
    label: String,
    textSnippet: String = "",
    isContainer: Boolean = false,
    nodeId: String? = null,
    drawnNode: NodeSpec? = null,
    contentExtent: NodeContentExtent? = null,
): Modifier {
    val bridge = LocalReviewStageBridge.current ?: return this
    val targetKey = remember { Any() }
    return this then ReviewTargetElement(
        bridge = bridge,
        targetKey = targetKey,
        kind = kind,
        label = label,
        textSnippet = textSnippet,
        isContainer = isContainer,
        nodeId = nodeId,
        drawnNode = drawnNode,
        contentExtent = contentExtent,
    )
}

private data class ReviewTargetElement(
    val bridge: ReviewStageBridge,
    val targetKey: Any,
    val kind: String,
    val label: String,
    val textSnippet: String,
    val isContainer: Boolean,
    val nodeId: String?,
    val drawnNode: NodeSpec?,
    val contentExtent: NodeContentExtent?,
) : ModifierNodeElement<ReviewTargetNode>() {
    override fun create(): ReviewTargetNode = ReviewTargetNode(
        bridge = bridge,
        targetKey = targetKey,
        kind = kind,
        label = label,
        textSnippet = textSnippet,
        isContainer = isContainer,
        nodeId = nodeId,
        drawnNode = drawnNode,
        contentExtent = contentExtent,
    )

    override fun update(node: ReviewTargetNode) {
        node.bridge = bridge
        node.targetKey = targetKey
        node.kind = kind
        node.label = label
        node.textSnippet = textSnippet
        node.isContainer = isContainer
        node.nodeId = nodeId
        node.drawnNode = drawnNode
        node.contentExtent = contentExtent
        node.publishCurrentCoordinates()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "reviewTarget"
        properties["kind"] = kind
        properties["label"] = label
        properties["nodeId"] = nodeId
    }
}

private class ReviewTargetNode(
    var bridge: ReviewStageBridge,
    var targetKey: Any,
    var kind: String,
    var label: String,
    var textSnippet: String,
    var isContainer: Boolean,
    var nodeId: String?,
    var drawnNode: NodeSpec?,
    var contentExtent: NodeContentExtent?,
) : LayoutAwareModifierNode, Modifier.Node() {
    private var lastCoordinates: LayoutCoordinates? = null

    override fun onPlaced(coordinates: LayoutCoordinates) {
        lastCoordinates = coordinates
        publishCurrentCoordinates()
    }

    fun publishCurrentCoordinates() {
        val coords = lastCoordinates ?: return
        if (isAttached && coords.isAttached) {
            bridge.registerTarget(
                key = targetKey,
                kind = kind,
                label = label,
                textSnippet = textSnippet,
                isContainer = isContainer,
                coordinates = coords,
                nodeId = nodeId,
                drawnNode = drawnNode,
                contentExtent = contentExtent,
            )
        }
    }

    override fun onDetach() {
        lastCoordinates = null
        bridge.unregisterTarget(targetKey)
    }
}

package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec

/**
 * A chart or a table in a Magic Move. It fades from its look on [fromSlide] to its look on the slide
 * it arrives on, when the two differ: another palette, other data or another style. Otherwise it
 * draws once. [fromNode] and [toNode] are the element at rest on each slide; the raw nodes still
 * have their builds.
 */
@Composable
internal fun TravellingChartOrTable(
    fromNode: NodeSpec,
    rawFromNode: NodeSpec,
    toNode: NodeSpec,
    rawToNode: NodeSpec,
    fromSlide: SlideSpec,
    ctx: DocumentNodeRenderContext,
    moveProgress: () -> Float,
    resolvedNode: () -> NodeSpec,
    modifier: Modifier,
) {
    val outgoingCtx = remember(ctx, fromSlide) {
        ctx.forOutgoingChild(fromSlide).copy(beatIndex = fromSlide.beats.lastIndex.coerceAtLeast(0))
    }
    val sameKind = fromNode.kind == toNode.kind
    val sameLook = fromNode.chart == toNode.chart &&
        fromNode.table == toNode.table &&
        outgoingCtx.colorResolver == ctx.colorResolver
    if (!sameKind || sameLook) {
        ChartOrTable(toNode, rawToNode, ctx, resolvedNode, modifier)
        return
    }
    // Adding the two drawings up in their own layer mixes them exactly: what is the same in both
    // stays as solid as it is, with no dip halfway.
    Box(modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }, propagateMinConstraints = true) {
        val outgoingLayer = Modifier.fillMaxSize().clearAndSetSemantics {}.graphicsLayer {
            alpha = 1f - moveProgress().coerceIn(0f, 1f)
        }
        ChartOrTable(fromNode, rawFromNode, outgoingCtx, { fromNode }, outgoingLayer)
        val incomingLayer = Modifier.fillMaxSize().graphicsLayer {
            alpha = moveProgress().coerceIn(0f, 1f)
            blendMode = BlendMode.Plus
        }
        ChartOrTable(toNode, rawToNode, ctx, resolvedNode, incomingLayer)
    }
}

@Composable
private fun ChartOrTable(node: NodeSpec, rawNode: NodeSpec, ctx: DocumentNodeRenderContext, resolvedNode: () -> NodeSpec, modifier: Modifier) {
    node.chart?.let { DocumentChartPayloadView(rawNode = rawNode, payload = it, ctx = ctx, modifier = modifier) }
    node.table?.let {
        DocumentTablePayloadView(rawNode = rawNode, payload = it, ctx = ctx, modifier = modifier, resolvedNodeProvider = resolvedNode)
    }
}

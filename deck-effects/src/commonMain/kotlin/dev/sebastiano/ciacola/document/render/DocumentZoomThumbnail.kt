package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.ZoomBackground
import dev.sebastiano.ciacola.document.ZoomBeat
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.effects.LocalStageAnchorRegistry
import dev.sebastiano.ciacola.effects.LocalWarpSegmentObserver
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.review.LocalReviewStageBridge
import kotlin.math.min
import kotlin.math.roundToInt

/** True inside a zoom thumbnail, where nested zoom nodes draw only their frame. */
private val LocalInsideZoomThumbnail = compositionLocalOf { false }

/**
 * Where the stage-shaped thumbnail sits inside a zoom node of [frameSize]: the largest rect with
 * the stage's aspect, centred. The zoom transition maps this rect onto the whole stage.
 */
fun zoomContentRect(frameSize: Size, stageSize: Size): Rect {
    if (frameSize.width <= 0f || frameSize.height <= 0f || stageSize.width <= 0f || stageSize.height <= 0f) return Rect.Zero
    val k = min(frameSize.width / stageSize.width, frameSize.height / stageSize.height)
    val w = stageSize.width * k
    val h = stageSize.height * k
    val left = (frameSize.width - w) / 2f
    val top = (frameSize.height - h) / 2f
    return Rect(left, top, left + w, top + h)
}

/** [zoomContentRect] of zoom node [node] in stage coordinates, or `null` without an explicit frame. */
fun zoomContentRectOnStage(node: NodeSpec, stageSize: Size): Rect? {
    val f = node.frame ?: return null
    val x = f.x?.toFloat() ?: return null
    val y = f.y?.toFloat() ?: return null
    val w = f.w?.toFloat() ?: return null
    val h = f.h?.toFloat() ?: return null
    return zoomContentRect(Size(w, h), stageSize).translate(x, y)
}

/**
 * Draws a `zoom` node: the target slide as it rests on its first or last beat, scaled into the
 * node's frame (stage aspect, centred) and kept in its own graphics layer, so after the first frame
 * it costs one cached layer draw. The thumbnail never registers stage hooks, anchors or review
 * targets, and a zoom node inside a thumbnail draws only its frame.
 */
@Composable
internal fun DocumentZoomPayloadView(
    payload: ZoomPayload,
    ctx: DocumentNodeRenderContext,
    modifier: Modifier,
) {
    val doc = ctx.document
    val target = doc.slides.firstOrNull { it.id == payload.target }
    val border = payload.border
    val borderColor = border?.let { ctx.colorResolver.resolve(it.color, Color.Unspecified) }
    val framed = if (border != null && borderColor != null && borderColor != Color.Unspecified) {
        modifier.border(border.width.toFloat().dp, borderColor, RoundedCornerShape(0.dp))
    } else {
        modifier
    }
    if (target == null || LocalInsideZoomThumbnail.current) {
        Box(framed.testTag("doc-zoom-${payload.target}"))
        return
    }
    val beat = if (payload.beat == ZoomBeat.Last) target.beats.lastIndex.coerceAtLeast(0) else 0
    val stage = ctx.stageSize
    val palette = remember(target.palette, doc.palettes, ctx.colorResolver) { resolveSlidePalette(target, doc, ctx.colorResolver) }
    val targetCtx = ctx.copy(
        slide = target,
        beatIndex = beat,
        clock = DeckClock(DocSegment.Rest(target.id, beat), 0f, 0f),
        segmentPlan = SegmentPlan.Empty,
        heldLoop = null,
        frameTransition = null,
        slidePalette = palette,
        isAnimatedMount = false,
        suppressedNodeIds = emptySet(),
        unmatchedAlphaByNodeId = emptyMap(),
        incomingTransition = null,
        resolveNodeAtBeat = dev.sebastiano.ciacola.document.JsonMergePatch::resolveNodeAtBeat,
        resolveNodeAfterBuild = dev.sebastiano.ciacola.document.JsonMergePatch::resolveNodeAfterBuild,
        lookaheadStore = null,
    )
    Layout(
        modifier = framed.clip(RoundedCornerShape(0.dp)).testTag("doc-zoom-${payload.target}"),
        content = {
            CompositionLocalProvider(
                LocalInsideZoomThumbnail provides true,
                LocalIsGhostSubtree provides true,
                LocalStageInspectionRegistry provides null,
                LocalStageAnchorRegistry provides null,
                LocalReviewStageBridge provides null,
                LocalWarpSegmentObserver provides null,
                LocalWarpTimingObserver provides null,
            ) {
                // Drawn as a normal subtree (a ghost subtree draws nothing); its semantics are cleared
                // so the thumbnail's nodes never shadow the target slide's own test tags.
                Box(Modifier.fillMaxSize().clearAndSetSemantics {}) {
                    if (payload.background == ZoomBackground.Target) {
                        DocumentFillBackgroundBox(
                            fill = target.background,
                            fallbackColor = ctx.colorResolver.resolve("canvas", ctx.theme.colors.background),
                            colorResolver = ctx.colorResolver,
                            deckId = doc.id,
                            assetsRootDir = ctx.config.assetsRootDir,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    DocumentSlideRootNodes(nodes = target.nodes, ctx = targetCtx, modifier = Modifier.fillMaxSize())
                }
            }
        },
    ) { measurables, constraints ->
        // The target lays out at full stage size, then scales into the frame as a cached layer.
        val stageW = stage.width.roundToInt().coerceAtLeast(1)
        val stageH = stage.height.roundToInt().coerceAtLeast(1)
        val placeable = measurables.firstOrNull()?.measure(Constraints.fixed(stageW, stageH))
        val w = constraints.maxWidth.takeIf { it != Constraints.Infinity } ?: constraints.minWidth
        val h = constraints.maxHeight.takeIf { it != Constraints.Infinity } ?: constraints.minHeight
        layout(w, h) {
            val rect = zoomContentRect(Size(w.toFloat(), h.toFloat()), Size(stageW.toFloat(), stageH.toFloat()))
            val k = if (stageW > 0) rect.width / stageW else 1f
            placeable?.placeWithLayer(0, 0) {
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = k
                scaleY = k
                translationX = rect.left
                translationY = rect.top
            }
        }
    }
}

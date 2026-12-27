package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import dev.sebastiano.ciacola.document.NodeContentExtent
import dev.sebastiano.ciacola.inspector.LocalStageRootCoordinates
import dev.sebastiano.ciacola.inspector.StageDrawnLine
import dev.sebastiano.ciacola.inspector.StageRootCoordinatesHolder

/**
 * Knows which slides and elements a stage draws, so that a capture can say what is at a point of the
 * picture. Give one to a stage with [LocalStagePicker], and read it with `elementsAt` after a frame.
 */
class StagePicker {
    internal val slides = ArrayList<StagePickSlide>()
}

/** The picker of this stage; `null`, the default, records nothing. */
val LocalStagePicker = staticCompositionLocalOf<StagePicker?> { null }

/** The slide whose elements are composed here; `null` when nothing picks, and inside a zoom thumbnail. */
internal val LocalStagePickSlide = staticCompositionLocalOf<StagePickSlide?> { null }

/** One slide on the stage. During a slide transition there are two, and their elements can share ids. */
internal class StagePickSlide(var ctx: DocumentNodeRenderContext) {
    var cross: ActiveCrossSlideContext? = null
    var stageRoot: StageRootCoordinatesHolder? = null

    /** The slide's box outside and inside the layer that a slide transition moves. */
    var outer: LayoutCoordinates? = null
    var inner: LayoutCoordinates? = null
    val outerModifier: Modifier = Modifier.onPlaced { outer = it }
    val innerModifier: Modifier = Modifier.onPlaced { inner = it }

    val nodes = HashMap<String, StagePickNode>()

    /** The line each connector draws now, for areas in the connector's own coordinates. */
    val lines = HashMap<String, () -> StageDrawnLine?>()

    /** The lens each loupe drew last. A loupe that drew none has no entry. */
    val lenses = HashMap<String, StagePickLens>()

    fun recordLens(id: String, outline: Path?, coordinates: LayoutCoordinates?) {
        if (outline == null || coordinates == null) {
            lenses.remove(id)
        } else {
            lenses[id] = StagePickLens(outline, coordinates)
        }
    }
}

/** The [outline] of a drawn lens, in [coordinates]. */
internal class StagePickLens(val outline: Path, val coordinates: LayoutCoordinates)

/** One element of a [StagePickSlide], with its box at three places in its modifier chain. */
internal class StagePickNode(
    var desc: StructuralNodeDescriptor,
    var evalProvider: () -> EvaluatedNodeFrame,
    var parentId: String?,
    var contentExtent: NodeContentExtent?,
) {
    /** Outside the element's own transform: its place in the layout. */
    var placed: LayoutCoordinates? = null

    /** Inside its own transform, outside the layer that its builds move. */
    var transformed: LayoutCoordinates? = null

    /** Inside both, where it draws. */
    var drawn: LayoutCoordinates? = null

    val placedModifier: Modifier = Modifier.onPlaced { placed = it }
    val transformedModifier: Modifier = Modifier.onPlaced { transformed = it }
    val drawnModifier: Modifier = Modifier.onPlaced { drawn = it }
}

@Composable
internal fun rememberStagePickSlide(ctx: DocumentNodeRenderContext, cross: ActiveCrossSlideContext?): StagePickSlide? {
    val picker = LocalStagePicker.current ?: return null
    val stageRoot = LocalStageRootCoordinates.current
    val slide = remember(picker, ctx.slide.id) { StagePickSlide(ctx) }
    SideEffect {
        slide.ctx = ctx
        slide.cross = cross
        slide.stageRoot = stageRoot
    }
    DisposableEffect(picker, slide) {
        picker.slides += slide
        onDispose { picker.slides -= slide }
    }
    return slide
}

/** Records the element for [LocalStagePickSlide]; `null` when nothing picks, and for a ghost, which draws nothing. */
@Composable
internal fun rememberStagePickNode(
    desc: StructuralNodeDescriptor,
    evalProvider: () -> EvaluatedNodeFrame,
    parentId: String?,
    contentExtent: NodeContentExtent?,
): StagePickNode? {
    val slide = LocalStagePickSlide.current ?: return null
    if (desc.isGhostChild || LocalIsGhostSubtree.current) return null
    val id = desc.rawNode.id
    val node = remember(slide, id) { StagePickNode(desc, evalProvider, parentId, contentExtent) }
    SideEffect {
        node.desc = desc
        node.evalProvider = evalProvider
        node.parentId = parentId
        node.contentExtent = contentExtent
    }
    DisposableEffect(slide, node) {
        slide.nodes[id] = node
        onDispose { if (slide.nodes[id] === node) slide.nodes.remove(id) }
    }
    return node
}

/** Records where a loupe draws its lens, for [LocalStagePickSlide]; `null` when [rememberStagePickNode] is. */
@Composable
internal fun rememberStagePickLens(desc: StructuralNodeDescriptor): ((outline: Path?, coordinates: LayoutCoordinates?) -> Unit)? {
    val slide = LocalStagePickSlide.current ?: return null
    if (desc.isGhostChild || LocalIsGhostSubtree.current) return null
    val id = desc.rawNode.id
    return remember(slide, id) {
        { outline: Path?, coordinates: LayoutCoordinates? -> slide.recordLens(id, outline, coordinates) }
    }
}

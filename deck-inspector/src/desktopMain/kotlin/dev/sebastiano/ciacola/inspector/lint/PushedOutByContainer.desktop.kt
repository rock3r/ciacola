package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec

/**
 * Tells an element that a container pushed off the slide from an element that is at a wrong place.
 *
 * A container that zooms or moves between steps works like a camera: it shows one part of its content and
 * pushes the rest over the edge. That is not a mistake when the element is well inside the slide on
 * another step. The element still has a wrong place when one of these is true:
 * - no step shows it inside;
 * - it appears outside, after the first step of the slide, and has not been inside since;
 * - its own values, or those of the elements beside it, put it outside.
 *
 * One object serves one slide in one theme, and keeps the layout of each step that it needed.
 */
internal class PushedOutByContainer(
    private val slide: SlideSpec,
    private val document: DeckDocument,
    private val theme: DeckThemeSpec,
) {
    private val stageW = document.stage.width.toFloat().coerceAtLeast(1f)
    private val stageH = document.stage.height.toFloat().coerceAtLeast(1f)
    private val steps = slide.beats.size.coerceAtLeast(1)
    private val layouts = HashMap<Int, List<LaidOutNode>>()

    /** The elements that [step] shows, see [DocumentDeckLintLayout.layoutSlideAtBeat]. */
    fun laidOut(step: Int): List<LaidOutNode> =
        layouts.getOrPut(step) { DocumentDeckLintLayout.layoutSlideAtBeat(slide, step, document, theme) }

    /**
     * Whether a container around [entry] pushed it over the edge of the slide on [step], all of it or a
     * part. For an element that is on the slide, but in the safe margin, this is about the margin.
     */
    fun isPushedOut(entry: LaidOutNode, step: Int): Boolean {
        if (entry.ancestorIds.isEmpty()) return false
        val drawn = entry.drawnBounds()
        val margin = if (drawn.isInside(EDGE)) SAFE_AREA_MARGIN_PX else EDGE
        if (drawn.isInside(margin)) return false
        val insideStep = stepInside(entry.node.id, step, margin) ?: return false
        // The element as it is on this step, with its containers at the place and size of the other step.
        val root = slide.nodes.firstOrNull { it.id in entry.ancestorIds } ?: return false
        val moved = slide.copy(nodes = listOf(root.withContainersAt(insideStep, step, entry.ancestorIds)))
        return DocumentDeckLintLayout.layoutSlideAtBeat(moved, step, document, theme)
            .any { it.node.id == entry.node.id && it.drawnBounds().isInside(margin) }
    }

    /** Whether a container pushed all of [entry] off the slide on [step], so that nobody sees it there. */
    fun isOutOfSight(entry: LaidOutNode, step: Int): Boolean = isOffSlide(entry) && isPushedOut(entry, step)

    /** Whether all of [entry] is off the slide, for any reason. There is nothing behind it to compare its text with. */
    fun isOffSlide(entry: LaidOutNode): Boolean {
        val drawn = entry.drawnBounds()
        return drawn.right <= 0f || drawn.bottom <= 0f || drawn.left >= stageW || drawn.top >= stageH
    }

    /**
     * The step to compare [step] with: the last one before it that shows the element inside, in the same
     * visit. An element that is there from the first step can also start outside, when the slide starts
     * with a zoom. For it, the first later step counts too.
     */
    private fun stepInside(id: String, step: Int, margin: Float): Int? {
        fun find(other: Int) = laidOut(other).firstOrNull { it.node.id == id }
        var before = step - 1
        while (before >= 0) {
            val entry = find(before) ?: return null
            if (entry.drawnBounds().isInside(margin)) return before
            before--
        }
        return (step + 1 until steps).firstOrNull { find(it)?.drawnBounds()?.isInside(margin) == true }
    }

    private fun Rect.isInside(margin: Float): Boolean =
        left >= margin && top >= margin && right <= stageW - margin && bottom <= stageH - margin

    /**
     * This element on [step], but each container in [containers] is where it is on [otherStep], with the
     * scale and the rotation that it has there. Its size and the way it arranges its content stay those of
     * [step]: a container that only gets another size or arrangement is no camera.
     */
    private fun NodeSpec.withContainersAt(otherStep: Int, step: Int, containers: Set<String>): NodeSpec {
        if (id !in containers) return this
        val now = JsonMergePatch.resolveNodeAtBeat(this, step)
        val other = JsonMergePatch.resolveNodeAtBeat(this, otherStep)
        val frame = (now.frame ?: FrameSpec()).copy(x = other.frame?.x, y = other.frame?.y)
        val content = children.map { it.withContainersAt(otherStep, step, containers) }
        return now.copy(
            frame = frame.takeIf { it != FrameSpec() },
            align = other.align,
            offset = other.offset,
            rotation = other.rotation,
            scale = other.scale,
            origin = other.origin,
            stack = now.stack?.copy(children = content),
            row = now.row?.copy(children = content),
            column = now.column?.copy(children = content),
            loupe = now.loupe?.copy(children = content),
            builds = emptyList(),
        )
    }

    private companion object {
        /** The bounds check allows half a unit past the edge of the slide. */
        const val EDGE = -0.5f
    }
}

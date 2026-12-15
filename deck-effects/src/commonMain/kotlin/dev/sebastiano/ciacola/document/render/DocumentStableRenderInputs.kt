package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec

/**
 * Keeps the document and slide that a stack hands to node evaluation and to leaf nodes the same
 * object while an edit changes only node content.
 *
 * Editing one node builds a new document and a new slide. Without this, every node on the slide
 * would get a new [DocumentNodeRenderContext] and recompose, re-evaluate and relayout, even though
 * nothing it shows has changed. Evaluation reads only the slide's id, beats, settled beat and
 * transition, and nodes read only the document's id, themes, fonts, stage and slide list. Neither
 * reads the nodes of the slide, except particles and zoom ([readsOtherNodes]), which keep the live
 * context. So when the new document and slide differ from the previous ones only in their nodes,
 * this keeps the previous objects.
 *
 * Mark anchors do depend on the slide's nodes, so [normalize] also stores them in
 * [DocumentNodeRenderContext.markAnchorIds], read from the current slide. A nested stack gets its
 * parent's stable slide, which can be older than its nodes, so it keeps the anchors its parent
 * already read instead of reading them again. They are the only value read from the slide's nodes:
 * evaluation, code and chart nodes read only its id, beats, settled beat and transition.
 */
internal class DocumentStableRenderInputs {
    private var lastDocument: DeckDocument? = null
    private var stableDocument: DeckDocument? = null
    private var lastSlide: SlideSpec? = null
    private var stableSlide: SlideSpec? = null
    private var stableAnchorIds: Set<String> = emptySet()

    /** [ctx] with a document and slide that stay the same object across node-only edits. */
    fun normalize(ctx: DocumentNodeRenderContext): DocumentNodeRenderContext {
        val document = document(ctx.document)
        val slide = slide(ctx.slide)
        // A nested stack: the parent read the anchors from its live slide. Never replace them.
        val anchors = ctx.markAnchorIds ?: stableAnchorIds
        if (document === ctx.document && slide === ctx.slide && ctx.markAnchorIds === anchors) return ctx
        return ctx.copy(document = document, slide = slide, markAnchorIds = anchors)
    }

    private fun document(document: DeckDocument): DeckDocument {
        val previous = stableDocument
        if (lastDocument === document && previous != null) return previous
        lastDocument = document
        val stable = if (previous != null && sameOutsideNodes(previous, document)) previous else document
        stableDocument = stable
        return stable
    }

    private fun slide(slide: SlideSpec): SlideSpec {
        val previous = stableSlide
        if (lastSlide === slide && previous != null) return previous
        lastSlide = slide
        val anchors = markAnchorIds(slide)
        if (anchors != stableAnchorIds) stableAnchorIds = anchors
        val stable = if (previous != null && sameOutsideNodes(previous, slide)) previous else slide
        stableSlide = stable
        return stable
    }

    internal companion object {
        fun sameOutsideNodes(a: SlideSpec, b: SlideSpec): Boolean =
            a === b || a.copy(nodes = emptyList()) == b.copy(nodes = emptyList())

        fun sameOutsideNodes(a: DeckDocument, b: DeckDocument): Boolean {
            if (a === b) return true
            if (a.slides.size != b.slides.size) return false
            for (i in a.slides.indices) {
                if (!sameOutsideNodes(a.slides[i], b.slides[i])) return false
            }
            return a.copy(slides = emptyList()) == b.copy(slides = emptyList())
        }
    }
}

/**
 * Whether [node] or a node inside it reads other nodes of the deck while it composes: particles
 * read the text they form, and zoom draws another slide. Such a subtree gets the live render context.
 */
internal fun readsOtherNodes(node: NodeSpec): Boolean =
    node.kind == NodeKind.Particles || node.kind == NodeKind.Zoom || node.children.any(::readsOtherNodes)

/**
 * The cached resolution of [rawNode] at [key], or [resolve]'s result, cached. Each entry keeps the
 * node it resolved, so a caller with another version of the node (an edit keeps its id) never reads
 * a stale entry. This lets the resolve functions outlive one render cache: see `DocumentSlideSceneBody`.
 */
internal inline fun HashMap<Triple<String, String, Int>, Pair<NodeSpec, NodeSpec>>.resolvedFor(
    key: Triple<String, String, Int>,
    rawNode: NodeSpec,
    resolve: () -> NodeSpec,
): NodeSpec {
    val hit = this[key]
    if (hit != null && (hit.first === rawNode || hit.first == rawNode)) return hit.second
    return resolve().also { this[key] = rawNode to it }
}

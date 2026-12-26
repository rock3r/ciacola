package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec

/**
 * Keeps the document and slide that a stack hands to node evaluation and to leaf nodes the same
 * object while an edit changes only node content.
 *
 * Editing one node builds a new document and a new slide. Without this, every node on the slide
 * would get a new [DocumentNodeRenderContext] and recompose, re-evaluate and relayout, even though
 * nothing it shows has changed. Evaluation reads only the slide's id, beats, settled beat and
 * transition, and nodes read only the document's id, themes, fonts, stage and slide list. Neither
 * reads the nodes of the slide, except particles and zoom ([readsOtherNodes]), which get the live
 * context. Particles then compose with only what they read from it: see [ParticlesSlideInputs]. So
 * when the new document and slide differ from the previous ones only in their nodes, this keeps the
 * previous objects.
 *
 * Mark anchors do depend on the slide's nodes, so [normalize] also stores them in
 * [DocumentNodeRenderContext.markAnchorIds], read from the current slide. A nested stack gets its
 * parent's stable slide, which can be older than its nodes, so it keeps the anchors its parent
 * already read instead of reading them again. They are the only value read from the slide's nodes:
 * evaluation, code and chart nodes read only its id, beats, settled beat and transition.
 *
 * Leaf nodes go one step further. A drag on a Timeline bar writes a beat's stagger or phase timing
 * on every pointer move, or a slide transition's delay or stagger offset, so the slide and the
 * document change outside their nodes too. A leaf reads timing only through its [NodeEvalCache],
 * which keeps the real context, or from the segment plan, which [timingStableContext] keeps. So its
 * composition does not need the new timing from the slide or document. [normalize] also
 * stores a document and slide that stay the same object while only nodes and timing change, in
 * [DocumentNodeRenderContext.leafDocument] and [DocumentNodeRenderContext.leafSlide].
 * [segmentStableLeafContext] and [timingStableContext] compose the leaf with them. Both also drop
 * the times of the transition into the slide, which is stored on the previous slide.
 */
internal class DocumentStableRenderInputs {
    private var lastDocument: DeckDocument? = null
    private var stableDocument: DeckDocument? = null
    private var lastSlide: SlideSpec? = null
    private var stableSlide: SlideSpec? = null
    private var stableAnchorIds: Set<String> = emptySet()
    private var leafDocumentSource: DeckDocument? = null
    private var leafDocument: DeckDocument? = null
    private var leafSlideSource: SlideSpec? = null
    private var leafSlide: SlideSpec? = null

    /**
     * [ctx] with a document and slide that stay the same object across node-only edits, and a leaf
     * document and slide that also stay the same across beat timing edits.
     */
    fun normalize(ctx: DocumentNodeRenderContext): DocumentNodeRenderContext {
        val document = document(ctx.document)
        val slide = slide(ctx.slide)
        val leafDocument = leafDocument(document)
        val leafSlide = leafSlide(slide)
        // A nested stack: the parent read the anchors from its live slide. Never replace them.
        val anchors = ctx.markAnchorIds ?: stableAnchorIds
        if (document === ctx.document && slide === ctx.slide && ctx.markAnchorIds === anchors &&
            leafDocument === ctx.leafDocument && leafSlide === ctx.leafSlide
        ) {
            return ctx
        }
        return ctx.copy(document = document, slide = slide, markAnchorIds = anchors, leafDocument = leafDocument, leafSlide = leafSlide)
    }

    private fun leafDocument(document: DeckDocument): DeckDocument {
        val previous = leafDocument
        if (leafDocumentSource === document && previous != null) return previous
        leafDocumentSource = document
        val stable = if (previous != null && sameOutsideNodesAndTiming(previous, document)) previous else document
        leafDocument = stable
        return stable
    }

    private fun leafSlide(slide: SlideSpec): SlideSpec {
        val previous = leafSlide
        if (leafSlideSource === slide && previous != null) return previous
        leafSlideSource = slide
        val stable = if (previous != null && sameOutsideNodesAndTiming(previous, slide)) previous else slide
        leafSlide = stable
        return stable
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
        /**
         * Whether [a] and [b] differ only in their nodes. [SlideSpec.simulation] holds nodes too: a
         * particle system reads it from the live slide (see [rememberParticlesSlideInputs]).
         */
        fun sameOutsideNodes(a: SlideSpec, b: SlideSpec): Boolean =
            a === b || a.copy(nodes = emptyList(), simulation = null) == b.copy(nodes = emptyList(), simulation = null)

        fun sameOutsideNodes(a: DeckDocument, b: DeckDocument): Boolean {
            if (a === b) return true
            if (a.slides.size != b.slides.size) return false
            for (i in a.slides.indices) {
                if (!sameOutsideNodes(a.slides[i], b.slides[i])) return false
            }
            return a.copy(slides = emptyList()) == b.copy(slides = emptyList())
        }

        /** Whether [a] and [b] differ only in their nodes and in the timing of their beats and transition. */
        fun sameOutsideNodesAndTiming(a: SlideSpec, b: SlideSpec): Boolean {
            if (a === b) return true
            if (a.beats.size != b.beats.size) return false
            for (i in a.beats.indices) {
                if (a.beats[i].withoutTiming() != b.beats[i].withoutTiming()) return false
            }
            return a.copy(nodes = emptyList(), beats = emptyList(), transition = a.transition?.withoutTiming(), simulation = null) ==
                b.copy(nodes = emptyList(), beats = emptyList(), transition = b.transition?.withoutTiming(), simulation = null)
        }

        fun sameOutsideNodesAndTiming(a: DeckDocument, b: DeckDocument): Boolean {
            if (a === b) return true
            if (a.slides.size != b.slides.size) return false
            for (i in a.slides.indices) {
                if (!sameOutsideNodesAndTiming(a.slides[i], b.slides[i])) return false
            }
            return a.copy(slides = emptyList()) == b.copy(slides = emptyList())
        }

        /** The beat without the values that only time its builds: stagger, phases and auto-advance. */
        private fun BeatSpec.withoutTiming(): BeatSpec =
            if (stagger == null && phases == null && autoAdvanceMs == null) this else copy(stagger = null, phases = null, autoAdvanceMs = null)
    }
}

/** The transition without the values that only time it: its delay, stagger and phases. */
internal fun TransitionSpec.withoutTiming(): TransitionSpec =
    if (delayMs == null && stagger == null && phases == null) this else copy(delayMs = null, stagger = null, phases = null)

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

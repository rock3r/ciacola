package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec

/**
 * Plain display names for nodes shown in the Design inspector (Layers tree, headers, issues).
 *
 * Raw document IDs never appear in labels, tooltips or undo names. Only the App Bar's
 * `⋯ ▸ Developer` submenu copies the `slideId/nodeId` reference (#180).
 */
object InspectorDisplayNames {

    private const val TEXT_EXCERPT_MAX = 28

    /** Short readable type label, e.g. `Text`, `Rectangle`, `Group`, `Specimen` (see [DeckDisplayNames.nodeTypeLabel]). */
    fun nodeTypeLabel(node: NodeSpec): String = DeckDisplayNames.nodeTypeLabel(node)

    /**
     * Readable primary label, delegated to [DeckDisplayNames.nodeDisplayName] so the Layers tree,
     * inspector header, timeline and CLI never diverge (text excerpt, `Code (kotlin)`,
     * `Image (Sparkles)`, specimen label, `Group · 3 items`, …).
     */
    fun nodeDisplayName(node: NodeSpec, specimenLabel: String? = null): String =
        DeckDisplayNames.nodeDisplayName(node, specimenLabel)

    /** `slideId/nodeId` reference copied for agents. */
    fun rawReference(slideId: String, nodeId: String): String = "$slideId/$nodeId"

    /**
     * First beat on which [node] is present at rest (its earliest `enter` build), or `0` when it
     * has no `enter` build.
     */
    fun firstPresentBeat(node: NodeSpec): Int =
        node.builds.filterIsInstance<Build.Enter>().minOfOrNull { it.beat } ?: 0

    /** Whether [container] hides its children while it is absent. A loupe's builds drive only its lens. */
    fun hidesChildrenWhenAbsent(container: NodeSpec): Boolean = container.kind != NodeKind.Loupe

    /**
     * First beat on which the last node of [chain] is on stage: it is present, and so is every
     * container around it. [chain] goes from the outermost container to the node itself. When there
     * is no such beat, this is the node's own [firstPresentBeat].
     */
    fun firstBeatOnStage(chain: List<NodeSpec>): Int = firstBeatOnStageOrNull(chain) ?: firstPresentBeat(chain.last())

    private fun firstBeatOnStageOrNull(chain: List<NodeSpec>): Int? {
        val node = chain.last()
        val needed = chain.dropLast(1).filter(::hidesChildrenWhenAbsent) + node
        val beats = needed.flatMap { it.builds }.filterIsInstance<Build.Enter>().map { it.beat } + 0
        return beats.distinct().sorted().firstOrNull { isOnStage(chain, it) }
    }

    /**
     * Whether the last node of [chain] is on the stage on [beat]: it is present then, and so is every
     * container around it that [hidesChildrenWhenAbsent].
     */
    private fun isOnStage(chain: List<NodeSpec>, beat: Int): Boolean {
        val last = chain.lastIndex
        return chain.indices.all { i ->
            JsonMergePatch.isNodePresentAtBeat(chain[i], beat) || (i < last && !hidesChildrenWhenAbsent(chain[i]))
        }
    }

    /**
     * Whether the last node of [chain] counts as present on [beat] for edits: it is on the stage then,
     * with the containers around it. When no beat shows it, because its containers are never there at
     * the same time, only its own builds count. Otherwise the inspector could not edit it on any beat.
     */
    fun isEditableOnBeat(chain: List<NodeSpec>, beat: Int): Boolean =
        JsonMergePatch.isNodePresentAtBeat(chain.last(), beat) &&
            (isOnStage(chain, beat) || firstBeatOnStageOrNull(chain) == null)

    /** Collapses whitespace and truncates to a short excerpt (shared with [DeckDisplayNames.excerpt]). */
    fun excerpt(raw: String?, max: Int = TEXT_EXCERPT_MAX): String = DeckDisplayNames.excerpt(raw, max)

    /** `elevatedSurface` / `on-accent` / `chip_background` → `Elevated Surface` / `On Accent` / `Chip Background`. */
    fun humanizeIdentifier(raw: String): String = DeckDisplayNames.tokenDisplayName(raw)

    /** A document key as lower-case words for an undo name: `strokeWidth` → `stroke width` (#180). */
    fun fieldWords(key: String): String = humanizeIdentifier(key).lowercase()
}

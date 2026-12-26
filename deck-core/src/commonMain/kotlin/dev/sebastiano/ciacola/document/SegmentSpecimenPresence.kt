package dev.sebastiano.ciacola.document

/**
 * True when a specimen node takes part in [beat]: it is present then, and so is every container
 * around it.
 */
internal fun isSpecimenPresentAtBeat(entry: SegmentStaggerOrdering.FlatNodeEntry, beat: Int): Boolean =
    isPresentWithContainers(entry) { JsonMergePatch.isNodePresentAtBeat(it, beat) }

/**
 * True when the node of [entry] and every container around it pass [isPresent]. A container that is
 * not on the slide hides everything in it. A loupe ancestor does not count, because its builds drive
 * the lens, not the visibility of what it magnifies.
 */
internal inline fun isPresentWithContainers(entry: SegmentStaggerOrdering.FlatNodeEntry, isPresent: (NodeSpec) -> Boolean): Boolean =
    isPresent(entry.node) && entry.ancestors.all { it.kind == NodeKind.Loupe || isPresent(it) }

/**
 * True when the node of [entry] and every container around it are present on [beat] and not fully
 * transparent. A loupe around it counts only with its opacity, which also applies to what it holds.
 */
internal fun isVisibleAtBeat(entry: SegmentStaggerOrdering.FlatNodeEntry, beat: Int): Boolean =
    isPresentWithContainers(entry) { JsonMergePatch.isNodePresentAtBeat(it, beat) } &&
        (entry.ancestors + entry.node).all { (resolvedAtBeatOrNull(it, beat)?.opacity ?: 0.0) > 0.0 }

/** [node] at [beat], or null when a change does not decode, which has its own error (`SET_INVALID_PATCH`). */
internal fun resolvedAtBeatOrNull(node: NodeSpec, beat: Int): NodeSpec? =
    runCatching { JsonMergePatch.resolveNodeAtBeat(node, beat) }.getOrNull()

/**
 * Whether the node is off the slide for the whole of [beat]. Without an `enter` or `exit` on [beat], a
 * node absent after the beat was also absent before it.
 */
internal fun NodeSpec.isAbsentThroughout(beat: Int): Boolean =
    !JsonMergePatch.isNodePresentAtBeat(this, beat) &&
        builds.none { it.beat == beat && (it is Build.Enter || it is Build.Exit) }

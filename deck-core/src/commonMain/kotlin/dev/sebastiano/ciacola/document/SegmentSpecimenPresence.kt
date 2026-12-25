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

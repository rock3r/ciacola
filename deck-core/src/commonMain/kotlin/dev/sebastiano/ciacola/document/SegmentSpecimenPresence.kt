package dev.sebastiano.ciacola.document

/**
 * True when a specimen node takes part in [beat]: it is present then, and so is every container
 * around it. A loupe ancestor does not count, because its `emerge` build drives the lens, not the
 * visibility of what it magnifies.
 */
internal fun isSpecimenPresentAtBeat(entry: SegmentStaggerOrdering.FlatNodeEntry, beat: Int): Boolean {
    if (!JsonMergePatch.isNodePresentAtBeat(entry.node, beat)) return false
    return entry.ancestors.all { ancestor ->
        ancestor.kind == NodeKind.Loupe || JsonMergePatch.isNodePresentAtBeat(ancestor, beat)
    }
}

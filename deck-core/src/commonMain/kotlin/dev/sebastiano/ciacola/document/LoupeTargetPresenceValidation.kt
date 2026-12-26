package dev.sebastiano.ciacola.document

/**
 * Lint for loupes that magnify an empty place, because their target is not on the slide.
 *
 * `LOUPE_TARGET_NOT_ON_SLIDE` (warning): after a beat that shows the lens, its target, or a container
 * around the target, is not on the slide. The target keeps its place in the layout, so the lens still
 * goes there. Each loupe gets one warning, for the first such beat.
 *
 * A glass loupe with an `anchor` takes its place from the anchor, not from the target, so it is fine.
 */
internal object LoupeTargetPresenceValidation {

    const val CODE: String = "LOUPE_TARGET_NOT_ON_SLIDE"

    fun validate(slide: SlideSpec, issues: MutableList<DocumentIssue>) {
        // A skipped slide does not play, and a return slide shows its hub, which has its own warnings.
        if (slide.skipped || slide.reprise != null) return
        val entries = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes)
        for (entry in entries) {
            val node = entry.node
            if (node.loupe == null) continue
            val (beat, target) = slide.beats.indices.firstNotNullOfOrNull { beat ->
                absentTarget(entry, entries, beat)?.let { beat to it }
            } ?: continue
            issues += DocumentIssue(
                severity = IssueSeverity.LintWarning,
                code = CODE,
                address = "${slide.id}/${node.id}",
                message = "Loupe '${node.id}' magnifies '${target.id}', which is not on the slide on beat $beat.",
                nodeId = node.id,
                beat = beat,
            )
        }
    }

    /** The target of [loupeEntry] when the lens shows on [beat] at the place of that target and the target does not. */
    private fun absentTarget(
        loupeEntry: SegmentStaggerOrdering.FlatNodeEntry,
        entries: List<SegmentStaggerOrdering.FlatNodeEntry>,
        beat: Int,
    ): NodeSpec? {
        if (!isVisibleAtBeat(loupeEntry, beat)) return null
        val loupe = resolvedAtBeatOrNull(loupeEntry.node, beat)?.loupe ?: return null
        if (loupe.isGlass && loupe.anchor != null) return null
        val target = entries.firstOrNull { it.node.id == loupe.target } ?: return null
        // The builds of a loupe drive its lens. What it holds stays on the slide, also when it is a target.
        val isOnSlide = isPresentWithContainers(target) { it.kind == NodeKind.Loupe || JsonMergePatch.isNodePresentAtBeat(it, beat) }
        return target.node.takeUnless { isOnSlide }
    }
}

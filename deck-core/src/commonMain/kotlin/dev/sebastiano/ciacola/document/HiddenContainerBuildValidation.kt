package dev.sebastiano.ciacola.document

/**
 * Lint for animations that nobody can see, because a container around the element is not on the slide.
 *
 * `BUILD_CONTAINER_NOT_ON_SLIDE` (warning): an `enter`, `exit` or `emphasis` build plays on a beat for
 * which a stack, row or column around the node is absent the whole time. Such a container enters on a
 * later beat or has already left, and has no `enter` or `exit` of its own on that beat. A `perBeat`
 * build gets one warning, for the first beat it plays on unseen.
 *
 * A loupe is not such a container: its builds drive the lens, not what it magnifies. `change` builds
 * are left out, because one can have a visible effect outside its container: a connector follows the
 * place of its target, for example.
 */
internal object HiddenContainerBuildValidation {

    const val CODE: String = "BUILD_CONTAINER_NOT_ON_SLIDE"

    fun validate(slide: SlideSpec, isFirstNonSkipped: Boolean, effects: BuildEffectRegistry, issues: MutableList<DocumentIssue>) {
        // A skipped slide does not play, and a return slide shows its hub with every build finished.
        if (slide.skipped || slide.reprise != null || slide.settledFromBeat != null) return
        for (entry in SegmentStaggerOrdering.flattenSlideNodes(slide.nodes)) {
            val containers = entry.ancestors.filter { it.kind != NodeKind.Loupe && it.entersOrExits() }
            if (containers.isEmpty()) continue
            val node = entry.node
            for ((index, build) in node.builds.withIndex()) {
                val kind = when (build) {
                    is Build.Enter -> "enter"
                    is Build.Exit -> "exit"
                    is Build.Emphasis -> "emphasis"
                    is Build.Change, is Build.Playback, is Build.Sim -> continue
                }
                // FIRST_SLIDE_BEAT0_ENTER already says that this one does not play.
                if (isFirstNonSkipped && build is Build.Enter && build.beat == 0) continue
                val (beat, container) = SegmentPlanner.beatsOfBuild(node, index, slide.beats.lastIndex, effects)
                    .firstNotNullOfOrNull { beat -> containers.firstOrNull { it.isAbsentThroughout(beat) }?.let { beat to it } }
                    ?: continue
                issues += DocumentIssue(
                    severity = IssueSeverity.LintWarning,
                    code = CODE,
                    address = "${slide.id}/${node.id}#${build.id ?: "builds[$index]"}",
                    message = "The $kind build of '${node.id}' does not show on beat $beat: " +
                        "its container '${container.id}' is not on the slide then.",
                    nodeId = node.id,
                    beat = beat,
                )
            }
        }
    }

    private fun NodeSpec.entersOrExits(): Boolean = builds.any { it is Build.Enter || it is Build.Exit }

    /** Without an `enter` or `exit` on [beat], a node absent after the beat was also absent before it. */
    private fun NodeSpec.isAbsentThroughout(beat: Int): Boolean =
        !JsonMergePatch.isNodePresentAtBeat(this, beat) &&
            builds.none { it.beat == beat && (it is Build.Enter || it is Build.Exit) }
}

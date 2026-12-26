package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonObject

/**
 * Lint for a code node whose code, language or highlighted lines change more than once on a beat. The card
 * shows one code state per beat, so all of it changes with the first of these builds.
 *
 * `CODE_CHANGES_PLAY_TOGETHER`: put them in one `change`. Two `value` changes on a beat are already the
 * error `CODE_MULTIPLE_VALUE_CHANGES_ON_BEAT`, so such a beat gets no warning.
 */
internal object CodeChangeValidation {

    fun validate(node: NodeSpec, addr: String, issues: MutableList<DocumentIssue>) {
        val changesByBeat = node.builds.withIndex()
            .filter { (_, build) -> build is Build.Change && SegmentPlanner.isCodeWarpChange(build.set) }
            .groupBy { it.value.beat }
        for ((beat, changes) in changesByBeat) {
            if (changes.size < 2 || changes.count { "value" in (it.value as Build.Change).set["code"] as JsonObject } > 1) continue
            val (index, build) = changes[1]
            issues += DocumentIssue(
                IssueSeverity.LintWarning,
                "CODE_CHANGES_PLAY_TOGETHER",
                build.id?.let { "$addr#$it" } ?: "$addr#builds[$index]",
                "The ${changes.size} changes to the code, language or highlighted lines of '${node.id}' on beat $beat play together, " +
                    "with the timing of the first. Put them in one 'change' build, or on separate beats.",
            )
        }
    }
}

package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import java.nio.file.Path
import kotlinx.serialization.json.JsonObject

/** One finding that a fix solves: as the list has it, and as it was measured right before the fix. */
internal class SolvedFinding(val listed: DocumentLintIssue, val now: LintFindingNow.Present)

/** What a click on a fix writes: [patch], on step [beat]. [solved] are the findings that this solves. */
internal class LintFixPlan(val beat: Int, val patch: JsonObject, val solved: List<SolvedFinding>)

/**
 * The plan for fix [fixId] of [issue], which is [now] in [document], or `null` when the fix cannot work or
 * needs a new check first.
 *
 * Most elements stay on the slide for several steps, and the check lists a finding for each of them. A fix
 * on a later step only would leave the earlier ones wrong, and would add a move or a color change that
 * nobody asked for. So the fix goes to the first step of the run of steps, up to the one of [issue], that
 * have the same finding in [listed]. It uses the measurements of that step. The run ends where the
 * element does not show, or where it is right.
 *
 * A change on a step of the run can keep the fix of an earlier step from reaching the later ones. Then the
 * fix goes to the first step from which it does what each later step of the run needs. A change of
 * something else, such as the opacity, does not matter.
 *
 * This can lay the slide out for each step, so it is for a click and not for the rows of the list.
 */
internal fun lintFixPlan(
    issue: DocumentLintIssue,
    now: LintFindingNow.Present,
    listed: List<DocumentLintIssue>,
    basis: LintFixBasis,
    document: DeckDocument,
    fixId: String,
    fontsDir: Path?,
): LintFixPlan? {
    val slide = document.slides.firstOrNull { it.id == issue.slideId } ?: return null
    val node = issue.nodeId?.let { DocumentThemeResolver.findNode(slide.nodes, it) } ?: return null
    fun patchFor(found: LintFindingNow.Present) = lintFixPatch(found.issue, document, fixId, fontsDir)
    val ownPatch = patchFor(now) ?: return null

    val run = ArrayDeque(listOf(SolvedFinding(issue, now)))
    val byStep = listed.filter { it.isSameFindingAs(issue) }.associateBy { it.beatIndex }
    for (beat in issue.beatIndex - 1 downTo 0) {
        val earlier = byStep[beat] ?: break
        when (val found = basis.upToDate(earlier, document, fontsDir)) {
            is LintFindingNow.Present -> run.addFirst(SolvedFinding(earlier, found))
            LintFindingNow.Solved -> break
            // Whether the problem starts there or later is not known, so neither is the step to write to.
            LintFindingNow.NeedsCheck -> return null
        }
    }

    val patches = run.map { if (it.listed === issue) ownPatch else patchFor(it.now) }
    for (first in 0 until run.lastIndex) {
        val patch = patches[first] ?: continue
        val beat = lintFixBeat(run[first].now.issue, slide)
        val fixed = JsonMergePatch.applyEditAtBeat(node, beat, patch)
        val helpsAll = (first..run.lastIndex).all { step -> patches[step]?.let { fixed.alreadyHas(it, run[step].listed.beatIndex) } == true }
        if (helpsAll) return LintFixPlan(beat, patch, run.drop(first))
    }
    return LintFixPlan(lintFixBeat(now.issue, slide), ownPatch, listOf(run.last()))
}

/** Whether this is the finding of [other] on this or another step. */
private fun DocumentLintIssue.isSameFindingAs(other: DocumentLintIssue): Boolean =
    code == other.code && slideId == other.slideId && nodeId == other.nodeId && themeName == other.themeName

/** Whether [patch] has nothing left to change on this node as it is on step [beat]. */
private fun NodeSpec.alreadyHas(patch: JsonObject, beat: Int): Boolean {
    val there = JsonMergePatch.resolveNodeAtBeat(this, beat).copy(builds = emptyList())
    return JsonMergePatch.applyEditAtBeat(there, 0, patch) == there
}

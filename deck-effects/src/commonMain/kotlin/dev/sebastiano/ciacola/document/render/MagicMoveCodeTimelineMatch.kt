package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.NodeSpec

/**
 * Code fit modes whose text style never reads the build timeline. Checked in source:
 * - `computeFittedCodeStyle` (WarpCodeAdapter.kt) returns the base style unchanged for every fit
 *   except `shrinkToWidth`, so only `shrinkToWidth` measures the snippets of the timeline.
 * - `resolveDocumentCodeTextStyle` (WarpCodeAdapter.kt) reads only `fit == "compact"`.
 * - The layout in `WarpCodeAdapter` reads only `fit == "fillWidth" || fit == "compact"`.
 *
 * `null` and `"default"` are the default fit (the inspector writes `"default"`). Any other value,
 * `shrinkToWidth` included, is not on this list and keeps the strict rule.
 */
private val TimelineFreeCodeFits: Set<String?> = setOf(null, "default", "fillWidth", "compact")

/**
 * Tells whether two copies of a node feed the static overlay the same build timeline. The caller
 * has already checked that the resolved nodes are equal; [resolvedExit] is one of them.
 *
 * When the fit is in [TimelineFreeCodeFits], the builds and beat counts may differ, but the
 * timeline that `buildCodeStateTimeline` derives from them must still match: the code text, the
 * language and the highlighted lines of every state. The static rows come from `buildDiffList` over those
 * states, so the states themselves, not only the current one, decide what is drawn.
 *
 * For any other fit (for example `shrinkToWidth`) the raw nodes must be equal, builds included,
 * and when there are builds both slides must have the same beat count.
 */
internal fun codePanelTimelinesMatch(
    resolvedExit: NodeSpec,
    rawExit: NodeSpec,
    rawEnter: NodeSpec,
    exitBeatCount: Int,
    enterBeatCount: Int,
): Boolean {
    // The renderer reads the fit from the resolved spec, which the caller already requires to be
    // equal on both sides.
    val resolvedCode = resolvedExit.code
    val timelineFree = resolvedCode != null && resolvedCode.fit in TimelineFreeCodeFits
    if (timelineFree && rawExit.code != null && rawEnter.code != null) {
        val exitTimeline = buildCodeStateTimeline(rawExit, exitBeatCount.coerceAtLeast(1))
        val enterTimeline = buildCodeStateTimeline(rawEnter, enterBeatCount.coerceAtLeast(1))
        return exitTimeline.states == enterTimeline.states &&
            exitTimeline.languagesByState == enterTimeline.languagesByState &&
            exitTimeline.highlightsByState == enterTimeline.highlightsByState
    }
    if (rawExit != rawEnter) return false
    // Without builds the timeline holds one state whatever the beat count.
    return rawExit.builds.isEmpty() || exitBeatCount.coerceAtLeast(1) == enterBeatCount.coerceAtLeast(1)
}

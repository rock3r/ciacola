package dev.sebastiano.ciacola.document

/**
 * Lint for Magic Move per element overrides (`transition.elements`):
 *
 * - `TRANSITION_ELEMENTS_IGNORED`: `elements` only applies to a `magicMove` transition.
 * - `TRANSITION_ELEMENT_UNPAIRED`: the key is not the destination id of a matched pair, so the
 *   override never plays.
 * - `TRANSITION_ELEMENT_BAD_RANGE`: a negative `durationMs`.
 * - `INVALID_MOTION_PATH`: a `path` that does not parse.
 */
internal object MagicMoveElementValidation {

    fun validate(document: DeckDocument, issues: MutableList<DocumentIssue>) {
        val slides = document.slides.filterNot { it.skipped }
        for ((i, slide) in slides.withIndex()) {
            val t = slide.transition ?: continue
            if (t.elements.isEmpty()) continue
            val addr = "${slide.id}/transition/elements"
            if (t.type != TransitionType.MagicMove) {
                issues += DocumentIssue(
                    IssueSeverity.LintWarning,
                    "TRANSITION_ELEMENTS_IGNORED",
                    addr,
                    "'elements' only applies to a 'magicMove' transition.",
                )
                continue
            }
            val next = slides.getOrNull(i + 1)
            val paired = next?.let { CrossSlideGeometry.matchCrossSlidePairs(slide, it, document.stage).pairs }
                .orEmpty()
                .mapTo(HashSet()) { it.nodeId }
            for ((key, element) in t.elements) {
                if (key !in paired) {
                    issues += DocumentIssue(
                        IssueSeverity.LintWarning,
                        "TRANSITION_ELEMENT_UNPAIRED",
                        "$addr/$key",
                        "No element with id '$key' travels in this Magic Move, so its override never plays.",
                    )
                }
                if ((element.durationMs ?: 0) < 0) {
                    issues += DocumentIssue(
                        IssueSeverity.LintError,
                        "TRANSITION_ELEMENT_BAD_RANGE",
                        "$addr/$key/durationMs",
                        "'durationMs' must not be negative (got ${element.durationMs}).",
                    )
                }
                val path = element.path
                if (path != null && MotionPath.parse(path) == null) {
                    issues += DocumentIssue(
                        IssueSeverity.LintError,
                        "INVALID_MOTION_PATH",
                        "$addr/$key/path",
                        "Could not parse the element's SVG motion path.",
                    )
                }
            }
        }
    }
}

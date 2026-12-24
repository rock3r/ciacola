package dev.sebastiano.ciacola.document

/**
 * Lint for Magic Move per element overrides (`transition.elements`):
 *
 * - `TRANSITION_ELEMENTS_IGNORED`: `elements` only applies to a `magicMove` transition.
 * - `TRANSITION_ELEMENT_UNPAIRED`: the key is not the destination id of a matched pair, so the
 *   override never plays.
 * - `INVALID_MOTION_PATH`: a `path` that does not parse, or has a number too large to be finite.
 *
 * Each override's `durationMs` and `curve` get the shared timing checks at load (see
 * `DeckValidationHelpers.validateTransition`), so a negative duration or an out-of-range spring
 * never reaches playback.
 */
internal object MagicMoveElementValidation {

    fun validate(document: DeckDocument, issues: MutableList<DocumentIssue>) {
        // A reprise declares no nodes: it plays with its hub's, so pair those.
        val slides = ZoomNavigation.resolveReprises(document).slides.filterNot { it.skipped }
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

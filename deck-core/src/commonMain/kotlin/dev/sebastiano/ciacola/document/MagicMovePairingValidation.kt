package dev.sebastiano.ciacola.document

/**
 * Lint for Magic Move `match` pairing keys and `fadeUnmatched`:
 *
 * - `MATCH_KEY_BLANK`: a `match` key must not be blank.
 * - `MATCH_KEY_AMBIGUOUS`: two nodes on one slide share a key; the first in document order pairs.
 * - `MATCH_KEY_UNPAIRED`: no node on a Magic Move neighbour carries the key, so the node never travels.
 * - `TRANSITION_FADE_UNMATCHED_IGNORED`: `fadeUnmatched` only applies to Magic Move.
 */
internal object MagicMovePairingValidation {

    fun validate(document: DeckDocument, issues: MutableList<DocumentIssue>) {
        val slides = document.slides.filterNot { it.skipped }
        val themeTransition = (document.defaultTheme?.let { document.themes[it] } ?: document.themes.values.firstOrNull())?.motion?.transition
        fun outgoingIsMagicMove(slide: SlideSpec) = (slide.transition ?: themeTransition)?.type == TransitionType.MagicMove

        for (slide in document.slides) {
            val t = slide.transition
            if (t != null && !t.fadeUnmatched && t.type != TransitionType.MagicMove) {
                issues += lintWarning(
                    "TRANSITION_FADE_UNMATCHED_IGNORED",
                    "${slide.id}/transition/fadeUnmatched",
                    "'fadeUnmatched' only applies to a 'magicMove' transition.",
                )
            }
        }

        val keysBySlide = slides.associate { it.id to keyedNodes(it) }
        for ((i, slide) in slides.withIndex()) {
            val keyed = keysBySlide.getValue(slide.id)
            val seen = HashSet<String>()
            for ((key, node) in keyed) {
                val addr = "${slide.id}/${node.id}/match"
                if (key.isBlank()) {
                    issues += lintError("MATCH_KEY_BLANK", addr, "A 'match' pairing key must not be blank.")
                    continue
                }
                if (!seen.add(key)) {
                    issues += lintWarning(
                        "MATCH_KEY_AMBIGUOUS",
                        addr,
                        "Another node on '${slide.id}' already uses match key '$key'; only the first in document order pairs.",
                    )
                }
            }
            val prev = slides.getOrNull(i - 1)?.takeIf(::outgoingIsMagicMove)
            val next = slides.getOrNull(i + 1)?.takeIf { outgoingIsMagicMove(slide) }
            val neighbourKeys = listOfNotNull(prev, next).flatMap { s -> keysBySlide.getValue(s.id).map { it.first } }.toSet()
            for ((key, node) in keyed) {
                if (key.isBlank() || key in neighbourKeys) continue
                issues += lintWarning(
                    "MATCH_KEY_UNPAIRED",
                    "${slide.id}/${node.id}/match",
                    if (prev == null && next == null) {
                        "Match key '$key' pairs nothing: no Magic Move transition enters or leaves '${slide.id}'."
                    } else {
                        "No node on the neighbouring Magic Move slide uses match key '$key', so '${node.id}' fades instead of travelling."
                    },
                )
            }
        }
    }

    private fun keyedNodes(slide: SlideSpec): List<Pair<String, NodeSpec>> {
        val out = ArrayList<Pair<String, NodeSpec>>()
        fun walk(nodes: List<NodeSpec>) {
            for (n in nodes) {
                n.match?.let { out += it to n }
                walk(n.children)
            }
        }
        walk(slide.nodes)
        return out
    }

    private fun lintError(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintError, code, address, message)

    private fun lintWarning(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintWarning, code, address, message)
}

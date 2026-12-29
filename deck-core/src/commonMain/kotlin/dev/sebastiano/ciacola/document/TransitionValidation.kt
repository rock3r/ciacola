package dev.sebastiano.ciacola.document

/**
 * Lint for slide transition options and Magic Move `match` pairing keys:
 *
 * - `TRANSITION_UNKNOWN_DIRECTION`: a `split` direction other than `verticalOut`, `verticalIn`,
 *   `horizontalOut` or `horizontalIn`, a `scale` direction other than `in` or `out`, or a `flip` /
 *   `cube` direction other than `left`, `right`, `up` or `down`. For `push`, `slide`, `reveal`, `wipe`
 *   and `iris`: a name that [resolveTransitionDirection] does not know.
 * - `TRANSITION_UNKNOWN_EFFECT` / `TRANSITION_UNMATCHED_EFFECT_UNSUPPORTED` /
 *   `TRANSITION_UNMATCHED_EFFECT_IGNORED`: Magic Move `unmatchedExit` / `unmatchedEnter` must name a
 *   layer build effect that plays on enter and exit (not an emphasis-only one), on a fading `magicMove`.
 * - `TRANSITION_SHAPE_IGNORED` / `TRANSITION_COUNT_IGNORED`: `shape` only applies to `wipe`,
 *   `count` only to `bars`; `TRANSITION_COUNT_RANGE`: `count` outside 2..40.
 * - `MATCH_KEY_BLANK`: a `match` key must not be blank.
 * - `MATCH_KEY_AMBIGUOUS`: two nodes on one slide share a key; the first in document order pairs.
 * - `MATCH_KEY_UNPAIRED`: no node on a Magic Move neighbour carries the key, so the node never travels.
 * - `TRANSITION_FADE_UNMATCHED_IGNORED`: `fadeUnmatched` only applies to Magic Move.
 * - `NODE_MAGIC_MOVE_UNKNOWN_EFFECT` / `NODE_MAGIC_MOVE_EFFECT_UNSUPPORTED` / `NODE_MAGIC_MOVE_IGNORED`:
 *   a node's `magicMove.enter` / `exit` must name a layer enter/exit effect (or none, to keep the
 *   transition's), on a slide that a Magic Move enters (for `enter`) or leaves (for `exit`). Its
 *   `delayMs`, `durationMs` and `curve` share the timing checks of builds and phases, and the
 *   `direction` and `args` of its own effect those of builds ([EffectSettingChecks]).
 * - `NODE_MAGIC_MOVE_NESTED`: only a slide's top-level objects play their own `magicMove`; a nested
 *   object leaves and arrives with the container that holds it.
 */
internal object TransitionValidation {

    val SPLIT_DIRECTIONS: Set<String> = setOf("verticalOut", "verticalIn", "horizontalOut", "horizontalIn")

    fun validate(document: DeckDocument, issues: MutableList<DocumentIssue>) {
        val slides = document.slides.filterNot { it.skipped }
        val themeTransition = document.themeTransition(themeName = null)
        fun outgoingIsMagicMove(slide: SlideSpec) = (slide.transition ?: themeTransition)?.type == TransitionType.MagicMove

        for (slide in document.slides) {
            val t = slide.transition ?: continue
            validateOptions(t, "${slide.id}/transition", issues)
            if (!t.fadeUnmatched && t.type != TransitionType.MagicMove) {
                issues += lintWarning(
                    "TRANSITION_FADE_UNMATCHED_IGNORED",
                    "${slide.id}/transition/fadeUnmatched",
                    "'fadeUnmatched' only applies to a 'magicMove' transition.",
                )
            }
        }

        // A theme's own transition plays on every slide without one, so it gets the same checks.
        for ((name, theme) in document.themes) {
            val t = theme.motion?.transition ?: continue
            DeckValidationHelpers.validateTransition(t, "<root>/themes/$name/motion", issues)
            validateOptions(t, "<root>/themes/$name/motion/transition", issues)
        }

        ZoomNavigationValidation.validate(document, issues)
        MagicMoveElementValidation.validate(document, issues)

        // Where each slide's nodes play: on the slide itself, and on every reprise of it. A node that
        // leaves the hub before its last step is not on the reprise.
        val shownSlides = ZoomNavigation.resolveReprises(document).slides.filterNot { it.skipped }
        val nodeIdsAt = shownSlides.map { shown -> buildSet { walkNodes(shown.nodes) { add(it.id) } } }
        val slidesWithNodesOf = slides.indices.groupBy { slides[it].reprise ?: slides[it].id }
        fun placesOf(slideIndex: Int, nodeId: String): List<Int> =
            (slidesWithNodesOf[slides[slideIndex].id] ?: listOf(slideIndex)).filter { nodeId in nodeIdsAt[it] }

        for ((i, slide) in slides.withIndex()) {
            walkNodes(slide.nodes) { node ->
                val motion = node.magicMove ?: return@walkNodes
                val places = placesOf(i, node.id)
                val entersByMagicMove = places.any { p -> slides.getOrNull(p - 1)?.let(::outgoingIsMagicMove) == true }
                val leavesByMagicMove = places.any { p -> outgoingIsMagicMove(slides[p]) && p + 1 < slides.size }
                for ((side, spec, applies) in listOf(
                    Triple("enter", motion.enter, entersByMagicMove),
                    Triple("exit", motion.exit, leavesByMagicMove),
                )) {
                    if (spec == null) continue
                    val addr = "${slide.id}/${node.id}/magicMove/$side"
                    DeckValidationHelpers.validateTimingFields(spec.delayMs, spec.durationMs, spec.curve, addr, issues)
                    val decl = spec.effect?.let(BuildEffectRegistry.Standard::find)
                    when {
                        spec.effect != null && decl == null ->
                            issues += lintError("NODE_MAGIC_MOVE_UNKNOWN_EFFECT", "$addr/effect", "Unknown build effect '${spec.effect}'.")
                        decl != null && !decl.carriesUnmatchedObjects -> issues += lintWarning(
                            "NODE_MAGIC_MOVE_EFFECT_UNSUPPORTED",
                            "$addr/effect",
                            "'${spec.effect}' cannot carry a whole unmatched object (only layer enter/exit effects can); it fades instead.",
                        )
                        !applies -> issues += lintWarning(
                            "NODE_MAGIC_MOVE_IGNORED",
                            addr,
                            "No Magic Move ${if (side == "enter") "enters" else "leaves"} '${slide.id}', so this '$side' motion never plays.",
                        )
                        !MagicMoveUnmatchedTiming.playsOwnMotion(slide, node.id) -> issues += lintWarning(
                            "NODE_MAGIC_MOVE_NESTED",
                            addr,
                            "'${node.id}' is inside a container, which carries it in and out of a Magic Move; " +
                                "only top-level objects play their own '$side' motion.",
                        )
                        // Without an effect of its own, the object plays the effect of whichever transition runs.
                        decl != null -> EffectSettingChecks.validate(decl, spec.direction, spec.args, addr, issues)
                    }
                }
            }
        }

        val keysAt = shownSlides.map(::keyedNodes)
        for ((i, slide) in slides.withIndex()) {
            val keyed = keyedNodes(slide)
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
            for ((key, node) in keyed) {
                if (key.isBlank()) continue
                // An override of a reprise can give the node another key there.
                val places = placesOf(i, node.id).filter { p -> keysAt[p].any { it.first == key && it.second.id == node.id } }
                val neighbours = places.flatMap { p ->
                    listOfNotNull(
                        (p - 1).takeIf { it >= 0 && outgoingIsMagicMove(slides[it]) },
                        (p + 1).takeIf { it < slides.size && outgoingIsMagicMove(slides[p]) },
                    )
                }
                if (neighbours.any { n -> keysAt[n].any { it.first == key } }) continue
                issues += lintWarning(
                    "MATCH_KEY_UNPAIRED",
                    "${slide.id}/${node.id}/match",
                    if (neighbours.isEmpty()) {
                        "Match key '$key' pairs nothing: no Magic Move transition enters or leaves '${slide.id}'."
                    } else {
                        "No node on the neighbouring Magic Move slide uses match key '$key', so '${node.id}' fades instead of travelling."
                    },
                )
            }
        }
    }

    private fun validateOptions(t: TransitionSpec, addr: String, issues: MutableList<DocumentIssue>) {
        if (t.type == TransitionType.Split && t.direction != null && t.direction !in SPLIT_DIRECTIONS) {
            issues += lintWarning(
                "TRANSITION_UNKNOWN_DIRECTION",
                "$addr/direction",
                "Split direction '${t.direction}' is not one of ${SPLIT_DIRECTIONS.joinToString()}; it plays 'verticalOut'.",
            )
        }
        if (t.type == TransitionType.Scale && t.direction != null && t.direction !in setOf("in", "out")) {
            issues += lintWarning(
                "TRANSITION_UNKNOWN_DIRECTION",
                "$addr/direction",
                "Scale direction '${t.direction}' is not 'in' or 'out'; it plays 'in'.",
            )
        }
        if ((t.type == TransitionType.Flip || t.type == TransitionType.Cube) && t.direction != null && t.direction !in setOf("left", "right", "up", "down")) {
            issues += lintWarning(
                "TRANSITION_UNKNOWN_DIRECTION",
                "$addr/direction",
                "${t.type.name} turns 'left', 'right', 'up' or 'down' (got '${t.direction}').",
            )
        }
        if (t.direction != null && !isKnownTransitionDirection(t.type, t.direction)) {
            val names = if (t.type == TransitionType.Iris) "'in' or 'out'" else "'left', 'right', 'up' or 'down'"
            issues += lintWarning(
                "TRANSITION_UNKNOWN_DIRECTION",
                "$addr/direction",
                "Unknown ${t.type.name.lowercase()} direction '${t.direction}'; it plays '${resolveTransitionDirection(t.type, t.direction)?.first}'. Use $names.",
            )
        }
        if (t.shape != null && t.type != TransitionType.Wipe) {
            issues += lintWarning("TRANSITION_SHAPE_IGNORED", "$addr/shape", "'shape' only applies to a 'wipe' transition.")
        }
        for ((field, effectId) in listOf("unmatchedExit" to t.unmatchedExit, "unmatchedEnter" to t.unmatchedEnter)) {
            if (effectId == null) continue
            val decl = BuildEffectRegistry.Standard.find(effectId)
            when {
                t.type != TransitionType.MagicMove ->
                    issues += lintWarning("TRANSITION_UNMATCHED_EFFECT_IGNORED", "$addr/$field", "'$field' only applies to a 'magicMove' transition.")
                !t.fadeUnmatched ->
                    issues += lintWarning("TRANSITION_UNMATCHED_EFFECT_IGNORED", "$addr/$field", "'$field' is ignored while 'fadeUnmatched' is false (unmatched objects cut).")
                decl == null ->
                    issues += lintError("TRANSITION_UNKNOWN_EFFECT", "$addr/$field", "Unknown build effect '$effectId'.")
                !decl.carriesUnmatchedObjects ->
                    issues += lintWarning(
                        "TRANSITION_UNMATCHED_EFFECT_UNSUPPORTED",
                        "$addr/$field",
                        if (decl.isEmphasis) {
                            "'$effectId' is an emphasis effect and cannot carry an unmatched object in or out; it fades instead."
                        } else {
                            "'$effectId' cannot play on a whole unmatched object (only layer effects can); it fades instead."
                        },
                    )
            }
        }
        val count = t.count ?: return
        if (t.type != TransitionType.Wipe || t.shape != WipeShape.Bars) {
            issues += lintWarning("TRANSITION_COUNT_IGNORED", "$addr/count", "'count' only applies to a 'wipe' with shape 'bars'.")
        } else if (count !in 2..40) {
            issues += lintWarning("TRANSITION_COUNT_RANGE", "$addr/count", "'count' must be 2..40 (got $count); it is clamped.")
        }
    }

    private fun walkNodes(nodes: List<NodeSpec>, visit: (NodeSpec) -> Unit) {
        for (node in nodes) {
            visit(node)
            walkNodes(node.children, visit)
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

/**
 * The transition a slide with none of its own plays: the one in the motion defaults of [themeName],
 * or of the deck's default theme when it is `null`.
 */
internal fun DeckDocument.themeTransition(themeName: String?): TransitionSpec? =
    ((themeName ?: defaultTheme)?.let { themes[it] } ?: themes.values.firstOrNull())?.motion?.transition

package dev.sebastiano.ciacola.document

/**
 * Lint for zoom navigation (see [ZoomNavigation] and `docs/ZOOM-NAVIGATION.md`):
 *
 * - `REPRISE_UNKNOWN` / `REPRISE_CHAIN` / `REPRISE_HAS_NODES` / `REPRISE_OVERRIDE_UNKNOWN`: a reprise
 *   must name an existing slide that is not itself a reprise, declare no nodes of its own, and
 *   override only nodes the hub has.
 * - `REPRISE_OVERRIDE_INVALID` and value checks of what an override sets: see [RepriseOverrideChecks].
 * - `UNKNOWN_FONT`: an override names a font family that the deck does not declare.
 * - `ZOOM_TARGET_UNKNOWN`: a zoom node's target slide does not exist or is skipped.
 * - `ZOOM_VIA_UNKNOWN`: a `zoom` transition's `via` is not a top-level zoom node with an explicit
 *   frame on the hub side (this slide zooming in, the next one zooming out).
 * - `ZOOM_TARGET_MISMATCH`: a zoom-in's next slide is not the via node's target.
 * - `ZOOM_RETURN_MISSING`: a hub that zooms into its sections, but no slide that plays reprises it.
 */
internal object ZoomNavigationValidation {

    fun validate(document: DeckDocument, issues: MutableList<DocumentIssue>) {
        val byId = document.slides.associateBy { it.id }
        val declaredFonts = document.fonts.mapTo(HashSet()) { it.family }
        for (slide in document.slides) {
            val hubId = slide.reprise ?: continue
            val addr = "${slide.id}/reprise"
            val hub = byId[hubId]
            when {
                hub == null -> issues += lintError("REPRISE_UNKNOWN", addr, "Reprise of '$hubId', which is not a slide in this deck.")
                hub.reprise != null -> issues += lintError("REPRISE_CHAIN", addr, "'$hubId' is itself a reprise; reprise '${hub.reprise}' directly.")
                else -> {
                    val hubIds = HashSet<String>()
                    fun collect(nodes: List<NodeSpec>) = nodes.forEach { n -> hubIds += n.id; collectChildren(n, hubIds) }
                    collect(hub.nodes)
                    for (key in slide.overrides.keys) {
                        if (key !in hubIds) {
                            issues += lintWarning("REPRISE_OVERRIDE_UNKNOWN", "${slide.id}/overrides/$key", "'$hubId' has no node '$key' to override.")
                        }
                    }
                    RepriseOverrideChecks.validate(slide, hub, issues)
                }
            }
            // As for the fonts of any other slide, a deck without fonts is not checked.
            if (declaredFonts.isNotEmpty()) {
                for (font in DeckFontReferences.ofOverrides(slide, byId)) {
                    if (font.family !in declaredFonts) issues += lintError("UNKNOWN_FONT", font.address, font.message)
                }
            }
            if (slide.nodes.isNotEmpty()) {
                issues += lintError("REPRISE_HAS_NODES", "${slide.id}/nodes", "A reprise shows '$hubId''s nodes; it cannot declare its own (use 'overrides').")
            }
        }

        val resolved = ZoomNavigation.resolveReprises(document)
        val playing = resolved.slides.filterNot { it.skipped }
        val playingIds = playing.mapTo(HashSet()) { it.id }
        for (slide in document.slides) {
            fun walk(nodes: List<NodeSpec>) {
                for (n in nodes) {
                    val zoom = n.zoom
                    if (zoom != null && zoom.target !in playingIds) {
                        issues += lintError(
                            "ZOOM_TARGET_UNKNOWN",
                            "${slide.id}/${n.id}/zoom/target",
                            "Zoom target '${zoom.target}' is not a slide that plays (missing or skipped).",
                        )
                    }
                    walk(n.children)
                }
            }
            walk(slide.nodes)
        }

        val zoomedHubs = LinkedHashSet<String>()
        for ((i, slide) in playing.withIndex()) {
            val t = slide.transition ?: continue
            if (t.type != TransitionType.Zoom) continue
            val addr = "${slide.id}/transition"
            val outward = t.direction?.trim().equals("out", ignoreCase = true)
            if (t.direction != null && t.direction.trim().lowercase() !in setOf("in", "out")) {
                issues += lintWarning("TRANSITION_UNKNOWN_DIRECTION", "$addr/direction", "Zoom direction '${t.direction}' is not 'in' or 'out'; it zooms in.")
            }
            // Without `via` the zoom flies through the middle of the stage: nothing to check.
            if (t.via == null) continue
            val next = playing.getOrNull(i + 1)
            val hub = if (outward) next else slide
            val via = hub?.nodes?.firstOrNull { it.id == t.via && it.zoom != null }
            val framed = via?.frame?.let { f -> f.x != null && f.y != null && (f.w ?: 0.0) > 0.0 && (f.h ?: 0.0) > 0.0 } == true
            if (via == null || !framed) {
                issues += lintWarning(
                    "ZOOM_VIA_UNKNOWN",
                    "$addr/via",
                    "'via' must name a top-level zoom node with an explicit, non-empty frame on ${if (outward) "the next slide" else "this slide"}; it dissolves instead.",
                )
                continue
            }
            // The flight follows the node as the hub is shown (last beat zooming in, first zooming
            // out); a rectangle cannot follow a rotated or mirrored node.
            val shownBeat = if (outward) 0 else hub.beats.lastIndex.coerceAtLeast(0)
            // Zooming out, the hub is still arriving: a node with an enter build has not entered yet.
            if (!JsonMergePatch.isNodePresentAtBeat(via, if (outward) ClipPlayback.BEFORE_FIRST_BEAT else shownBeat)) {
                issues += lintWarning(
                    "ZOOM_VIA_HIDDEN",
                    "$addr/via",
                    if (outward) {
                        "'${via.id}' enters with a build, so it is not on screen yet when the zoom out arrives at '${hub.id}'; it dissolves instead."
                    } else {
                        "'${via.id}' is not on screen when the zoom flies through it (beat $shownBeat of '${hub.id}'); it dissolves instead."
                    },
                )
            }
            // A `set` patch on the node that does not decode is reported once, as `SET_INVALID_PATCH`;
            // skip this check for it.
            val shown = try {
                JsonMergePatch.resolveNodeAtBeat(via, shownBeat)
            } catch (_: Exception) {
                null
            }
            if (shown != null &&
                (shown.rotation % 360.0 != 0.0 || (shown.scale?.scaleX ?: 1.0) <= 0.0 || (shown.scale?.scaleY ?: 1.0) <= 0.0)
            ) {
                issues += lintWarning(
                    "ZOOM_VIA_ROTATED",
                    "$addr/via",
                    "'${via.id}' is rotated or mirrored where the zoom flies through it; it dissolves instead.",
                )
            }
            if (!outward) {
                zoomedHubs += document.slides.firstOrNull { it.id == slide.id }?.reprise ?: slide.id
                val target = ZoomNavigation.whenLeaving(slide, via).zoom?.target
                if (next != null && target != null && next.id != target) {
                    issues += lintWarning(
                        "ZOOM_TARGET_MISMATCH",
                        "$addr/via",
                        "Zooms through '${via.id}' (target '$target') but the next slide is '${next.id}'.",
                    )
                }
            }
        }
        val reprised = document.slides.filterNot { it.skipped }.mapNotNullTo(HashSet()) { it.reprise }
        for (hubId in zoomedHubs) {
            if (hubId !in reprised) {
                issues += lintWarning(
                    "ZOOM_RETURN_MISSING",
                    "$hubId/transition",
                    "'$hubId' zooms into a section, but no slide that plays reprises it to return; add a reprise after the section (Studio: Return to hub), or stop skipping the one it has.",
                )
            }
        }
    }

    private fun collectChildren(node: NodeSpec, out: MutableSet<String>) {
        for (c in node.children) {
            out += c.id
            collectChildren(c, out)
        }
    }

    private fun lintError(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintError, code, address, message)

    private fun lintWarning(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintWarning, code, address, message)
}

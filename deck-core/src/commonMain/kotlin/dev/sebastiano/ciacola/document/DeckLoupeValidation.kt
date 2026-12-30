package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/** `loupe` node checks for [DeckDocumentCodec.validate]: target, mode fields, glass geometry and optics. */
internal object DeckLoupeValidation {
    fun validateLoupePayload(
        loupeNode: NodeSpec,
        loupe: LoupePayload,
        addr: String,
        issues: MutableList<DocumentIssue>,
    ) {
        val states = loupeStates(loupeNode, loupe, addr)
        validateValues(loupeNode, listOf(LoupeState(loupe, beat = null, addr)) + states, issues)
        if (hasKnownMode(loupe)) validateLoupeModeFields(loupeNode, loupe, states, addr, issues)
        if (loupe.target == loupeNode.id) {
            issues += loadError("LOUPE_TARGET_SELF", addr, "Loupe '${loupeNode.id}' cannot target itself.")
            return
        }
        val strictDescendants = hashSetOf<String>()
        fun collectDescendants(children: List<NodeSpec>) {
            for (child in children) {
                strictDescendants += child.id
                collectDescendants(child.children)
            }
        }
        collectDescendants(loupe.children)
        if (loupe.target !in strictDescendants) {
            issues += loadError(
                "LOUPE_TARGET_NOT_DESCENDANT",
                addr,
                "Loupe '${loupeNode.id}' target '${loupe.target}' must be a strict descendant.",
            )
        }
    }

    private fun hasKnownMode(loupe: LoupePayload): Boolean = loupe.mode == null || loupe.mode in LoupeModes.ALL

    /**
     * Reports the values that cannot be drawn in [states], the first of which is the loupe as it is stored. Each
     * wrong value is reported once, for the first state that has it. Only a stored zoom stops the deck from loading.
     */
    private fun validateValues(loupeNode: NodeSpec, states: List<LoupeState>, issues: MutableList<DocumentIssue>) {
        val reported = HashSet<String>()
        states.forEachIndexed { index, state ->
            for ((code, message) in wrongValues(loupeNode.id, state.loupe)) {
                if (!reported.add(message)) continue
                issues += DocumentIssue(
                    severity = if (index == 0 && code == "INVALID_LOUPE_ZOOM") IssueSeverity.LoadError else IssueSeverity.LintError,
                    code = code,
                    address = state.address,
                    message = message,
                    nodeId = loupeNode.id,
                    beat = state.beat,
                )
            }
        }
    }

    /** The code and the message for each value of [loupe] that cannot be drawn. */
    private fun wrongValues(id: String, loupe: LoupePayload): List<Pair<String, String>> = buildList {
        val zoom = loupe.zoom
        if (zoom != null && zoom <= 0.0) add("INVALID_LOUPE_ZOOM" to "Loupe zoom must be > 0, got $zoom.")
        if (!hasKnownMode(loupe)) {
            add("INVALID_LOUPE_MODE" to "Loupe '$id' mode must be one of ${LoupeModes.ALL.joinToString()}, got '${loupe.mode}'.")
            return@buildList
        }
        if (loupe.shape != null && loupe.shape !in LoupeShapes.ALL) {
            add("INVALID_LOUPE_SHAPE" to "Loupe '$id' shape must be one of ${LoupeShapes.ALL.joinToString()}, got '${loupe.shape}'.")
        }
        if (loupe.bitmapSampling != null && loupe.bitmapSampling !in LoupeBitmapSampling.ALL) {
            add(
                "INVALID_LOUPE_BITMAP_SAMPLING" to
                    "Loupe '$id' bitmapSampling must be one of ${LoupeBitmapSampling.ALL.joinToString()}, got '${loupe.bitmapSampling}'.",
            )
        }
        if (!loupe.isGlass) return@buildList
        loupe.lift?.let { if (!(it in 0.0..1.0)) add("INVALID_LOUPE_LIFT" to "Loupe '$id' lift must be in 0..1, got $it.") }
        for ((name, value) in listOf(
            "size" to loupe.size,
            "aspectRatio" to loupe.aspectRatio,
            "maxZoom" to loupe.maxZoom,
            "baseSize" to loupe.baseSize,
        )) {
            if (value != null && (!(value > 0.0) || value.isInfinite())) {
                add("INVALID_LOUPE_GEOMETRY" to "Loupe '$id' $name must be a finite number > 0, got $value.")
            }
        }
        loupe.cornerRadius?.let {
            if (it < 0.0 || it.isInfinite()) {
                add("INVALID_LOUPE_GEOMETRY" to "Loupe '$id' cornerRadius must be a finite number >= 0, got $it.")
            }
        }
        loupe.thickness?.let { if (!(it in 0.0..1.0)) add("INVALID_LOUPE_OPTICS" to "Loupe '$id' thickness must be in 0..1, got $it.") }
        loupe.ior?.let {
            if (!(it >= 1.0) || it.isInfinite()) add("INVALID_LOUPE_OPTICS" to "Loupe '$id' ior must be a finite number >= 1, got $it.")
        }
        loupe.dispersion?.let {
            if (!(it >= 0.0) || it.isInfinite()) {
                add("INVALID_LOUPE_OPTICS" to "Loupe '$id' dispersion must be a finite number >= 0, got $it.")
            }
        }
    }

    /** Fields that only the other mode or shape reads are warnings, because they would be silently ignored. */
    private fun validateLoupeModeFields(
        loupeNode: NodeSpec,
        loupe: LoupePayload,
        states: List<LoupeState>,
        addr: String,
        issues: MutableList<DocumentIssue>,
    ) {
        validateZoomCeiling(loupeNode, states, issues)
        // A field that a change puts to use is not ignored, so only one that no state uses is reported.
        val wrongModeFields = if (states.any { it.loupe.isGlass != loupe.isGlass }) {
            emptyList()
        } else if (loupe.isGlass) {
            listOfNotNull(
                "align".takeIf { loupe.align != null },
                "diameter".takeIf { loupe.diameter != null },
            )
        } else {
            listOfNotNull(
                "shape".takeIf { loupe.shape != null },
                "cornerRadius".takeIf { loupe.cornerRadius != null },
                "size".takeIf { loupe.size != null },
                "aspectRatio".takeIf { loupe.aspectRatio != null },
                "anchor".takeIf { loupe.anchor != null },
                "maxZoom".takeIf { loupe.maxZoom != null },
                "bitmapSampling".takeIf { loupe.bitmapSampling != null },
                "thickness".takeIf { loupe.thickness != null },
                "ior".takeIf { loupe.ior != null },
                "dispersion".takeIf { loupe.dispersion != null },
                "lift".takeIf { loupe.lift != null },
                "baseSize".takeIf { loupe.baseSize != null },
            )
        }
        validateLoupeGlassBuilds(loupeNode, loupe, addr, issues)
        if (wrongModeFields.isNotEmpty()) {
            val modeName = if (loupe.isGlass) LoupeModes.GLASS else LoupeModes.CALLOUT
            val hint = if (loupe.isGlass) {
                "Use size for the lens width and anchor for its center."
            } else {
                "Set \"mode\": \"glass\" to use them."
            }
            issues += lintWarning(
                "LOUPE_FIELD_WRONG_MODE",
                addr,
                "Loupe '${loupeNode.id}' is a $modeName loupe, which ignores ${wrongModeFields.joinToString()}. $hint",
            )
        }
        val glassStates = states.filter { it.loupe.isGlass }
        if (glassStates.isNotEmpty() && glassStates.none { it.loupe.shape == LoupeShapes.ROUNDED_RECT }) {
            val rectOnly = listOfNotNull(
                "cornerRadius".takeIf { loupe.cornerRadius != null },
                "aspectRatio".takeIf { loupe.aspectRatio != null },
            )
            if (rectOnly.isNotEmpty()) {
                issues += lintWarning(
                    "LOUPE_FIELD_WRONG_MODE",
                    addr,
                    "Loupe '${loupeNode.id}' is a circle, which ignores ${rectOnly.joinToString()}. " +
                        "Set \"shape\": \"roundedRect\" to use them.",
                )
            }
        }
    }

    /** The settings of a loupe on its first beat ([beat] is `null`) or after a change build on a later [beat]. */
    private class LoupeState(val loupe: LoupePayload, val beat: Int?, val address: String)

    /**
     * [loupe] as it rests on the first beat, then after each later change build that sets something on it, in
     * the order they play. The changes of beat 0 do not play: together they are how the loupe starts.
     */
    private fun loupeStates(loupeNode: NodeSpec, loupe: LoupePayload, addr: String): List<LoupeState> {
        val changes = loupeNode.builds.withIndex().filter { (_, build) -> build is Build.Change && build.beat > 0 && "loupe" in build.set }
        val atStart = runCatching { JsonMergePatch.resolveNodeAtBeat(loupeNode, 0).loupe }.getOrNull() ?: loupe
        return listOf(LoupeState(atStart, beat = null, addr)) + changes.sortedBy { it.value.beat }.mapNotNull { (index, build) ->
            // A change that does not decode has its own error (`SET_INVALID_PATCH`).
            val changed = runCatching { JsonMergePatch.resolveNodeAfterBuild(loupeNode, index).loupe }.getOrNull() ?: return@mapNotNull null
            LoupeState(changed, build.beat, build.id?.let { "$addr#$it" } ?: "$addr#builds[$index]")
        }
    }

    /** Warns once, for the first state whose own zoom is above the ceiling that the lens stops at. */
    private fun validateZoomCeiling(loupeNode: NodeSpec, states: List<LoupeState>, issues: MutableList<DocumentIssue>) {
        for (state in states) {
            val loupe = state.loupe
            val zoom = loupe.zoom ?: continue
            val ceiling = loupe.resolvedMaxZoom
            if (!loupe.isGlass || !(ceiling > 0.0) || zoom <= ceiling) continue
            val where = state.beat?.let { " on beat $it" }.orEmpty()
            val limit = if (loupe.maxZoom != null) "its maxZoom $ceiling" else "the default maxZoom $ceiling"
            issues += DocumentIssue(
                severity = IssueSeverity.LintWarning,
                code = "LOUPE_ZOOM_ABOVE_MAX",
                address = state.address,
                message = "Loupe '${loupeNode.id}' zoom $zoom$where is above $limit; it renders at $ceiling.",
                nodeId = loupeNode.id,
                beat = state.beat,
            )
            return
        }
    }

    /**
     * `emerge` / `melt` only exist for glass loupes, and a `change` build can switch the mode; `lift`
     * needs a `maxZoom` to know how far it zooms; and a lift that both `zoom` and `size` override everywhere does nothing.
     */
    private fun validateLoupeGlassBuilds(
        loupeNode: NodeSpec,
        loupe: LoupePayload,
        addr: String,
        issues: MutableList<DocumentIssue>,
    ) {
        val glassEffects = loupeNode.builds.mapNotNull { build ->
            when (build) {
                is Build.Enter -> build.effect
                is Build.Exit -> build.effect
                else -> null
            }?.takeIf { it in LoupeGlass.GLASS_EFFECTS && !LoupeBuilds.isGlassDuring(loupeNode, build.beat) }
        }.distinct()
        if (glassEffects.isNotEmpty()) {
            val message = "Loupe '${loupeNode.id}' uses ${glassEffects.joinToString()} on a step where it is not a glass loupe, " +
                "so its lens only fades. Set \"mode\": \"glass\" or use another effect."
            // A loupe that starts as glass and changes later had no issue before, so it gets only a warning.
            issues += if (loupe.isGlass) lintWarning("LOUPE_GLASS_ONLY_BUILD", addr, message) else lintError("LOUPE_GLASS_ONLY_BUILD", addr, message)
        }
        if (!loupe.isGlass) return
        val changes = loupeNode.builds.filterIsInstance<Build.Change>().mapNotNull { it.set["loupe"] as? JsonObject }
        val usesLift = loupe.lift != null || changes.any { it["lift"].let { v -> v != null && v !is JsonNull } }
        if (!usesLift) return
        if (loupe.maxZoom == null && changes.none { it["maxZoom"].let { v -> v != null && v !is JsonNull } }) {
            issues += lintWarning(
                "LOUPE_LIFT_WITHOUT_MAX_ZOOM",
                addr,
                "Loupe '${loupeNode.id}' animates lift without a maxZoom, so a full lift zooms to the default " +
                    "${LoupeGlass.DEFAULT_MAX_ZOOM}×. Set maxZoom to choose how far it magnifies.",
            )
        }
        fun overriddenThroughout(key: String, atRest: Any?): Boolean =
            atRest != null && changes.none { it[key] is JsonNull }
        if (overriddenThroughout("zoom", loupe.zoom) && overriddenThroughout("size", loupe.size)) {
            issues += lintWarning(
                "LOUPE_LIFT_NO_EFFECT",
                addr,
                "Loupe '${loupeNode.id}' sets both zoom and size and never clears them, so lift changes nothing. " +
                    "Drop one of them (or set it to null in a change build) to let lift drive it.",
            )
        }
    }

    private fun loadError(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LoadError, code, address, message)

    private fun lintError(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintError, code, address, message)

    private fun lintWarning(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintWarning, code, address, message)
}

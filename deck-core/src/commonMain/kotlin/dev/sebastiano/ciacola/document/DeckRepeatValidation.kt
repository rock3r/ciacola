package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonObject

/**
 * Lint for a node's `repeat` and for the repeater presets (`depthStack`, `letterField`):
 *
 * - `REPEAT_UNKNOWN_LAYOUT` (error): `layout` is not `line` or `grid`; it draws as a line.
 * - `REPEAT_BAD_RANGE` (error): a negative `count`, `columns` or `rows` below 1, a scale at or
 *   below 0, an opacity outside 0..1, or a value that is not finite. The renderer clamps it.
 * - `REPEAT_BAD_COLOR` (error): a colour ramp end that is neither `#RRGGBB`/`#AARRGGBB` nor a token.
 * - `REPEAT_OVER_BUDGET` (warning): more copies than [RepeatDefaults.COPY_BUDGET], the count
 *   measured to hold 60 fps; the renderer never draws more than [RepeatDefaults.COPY_HARD_CAP].
 * - `REPEAT_FIELD_IGNORED` (warning): a field the layout does not read (`count` or `step` on a
 *   grid, `columns`, `rows` or `spacing` on a line).
 * A `repeat` that a `change` build sets is checked the same way, at `…/set/repeat`.
 *
 * - `REPEAT_PRESET_WITHOUT_REPEAT` (warning): a repeater preset on a node without `repeat` (and with
 *   no `change` that sets one). The
 *   preset then draws its own default copies, which show only while the build plays.
 */
internal object DeckRepeatValidation {
    private val COLOR_TOKEN: Regex = Regex("^@?[A-Za-z][A-Za-z0-9._-]*$")

    fun validate(node: NodeSpec, addr: String, issues: MutableList<DocumentIssue>) {
        node.repeat?.let { validateSpec(it, "$addr/repeat", issues) }
        // A `change` that sets `repeat` draws the repeat it produces from its beat on, so lint that one too.
        var changeAddsRepeat = false
        for ((index, build) in node.builds.withIndex()) {
            if (build !is Build.Change || build.set["repeat"] !is JsonObject) continue
            changeAddsRepeat = true
            // A patch (this one or an earlier one on the node) that does not decode is reported once,
            // as `SET_INVALID_PATCH`, by the patch validator; skip the repeat checks for it here.
            val after = try {
                JsonMergePatch.resolveNodeAfterBuild(node, index).repeat
            } catch (_: Exception) {
                null
            } ?: continue
            val buildAddr = build.id?.let { "$addr#$it" } ?: "$addr#builds[$index]"
            validateSpec(after, "$buildAddr/set/repeat", issues)
        }
        if (node.repeat != null || changeAddsRepeat) return
        for ((index, build) in node.builds.withIndex()) {
            val effect = when (build) {
                is Build.Enter -> build.effect
                is Build.Exit -> build.effect
                is Build.Emphasis -> build.effect
                else -> continue
            }
            if (effect !in MotionPresetDeclarations.REPEATER_PRESETS) continue
            val buildAddr = build.id?.let { "$addr#$it" } ?: "$addr#builds[$index]"
            issues += lintWarning(
                "REPEAT_PRESET_WITHOUT_REPEAT",
                buildAddr,
                "'$effect' animates the node's 'repeat', and this node has none: it draws its own default copies, " +
                    "which show only while the build plays. Add a 'repeat' to keep them on screen.",
            )
        }
    }

    fun validateSpec(spec: RepeatSpec, addr: String, issues: MutableList<DocumentIssue>) {
        val isGrid = spec.layout == RepeatLayouts.GRID
        if (spec.layout !in RepeatLayouts.ALL) {
            issues += lintError(
                "REPEAT_UNKNOWN_LAYOUT",
                "$addr/layout",
                "Unknown repeat layout '${spec.layout}'; expected one of ${RepeatLayouts.ALL}. It draws as a line.",
            )
        }
        spec.count?.let { if (it < 0) issues += lintError("REPEAT_BAD_RANGE", "$addr/count", "count must be >= 0, got $it.") }
        spec.columns?.let { if (it < 1) issues += lintError("REPEAT_BAD_RANGE", "$addr/columns", "columns must be >= 1, got $it.") }
        spec.rows?.let { if (it < 1) issues += lintError("REPEAT_BAD_RANGE", "$addr/rows", "rows must be >= 1, got $it.") }
        checkFinite(spec.step, "$addr/step", issues)
        checkFinite(spec.spacing, "$addr/spacing", issues)
        spec.phase?.let { if (!it.isFinite()) issues += lintError("REPEAT_BAD_RANGE", "$addr/phase", "phase must be a finite number.") }
        spec.scale?.let { ramp ->
            for ((end, v) in listOf("from" to ramp.from, "to" to ramp.to)) {
                if (v != null && !(v > 0.0 && v.isFinite())) {
                    issues += lintError("REPEAT_BAD_RANGE", "$addr/scale/$end", "Scale must be a finite number > 0, got $v.")
                }
            }
        }
        spec.opacity?.let { ramp ->
            for ((end, v) in listOf("from" to ramp.from, "to" to ramp.to)) {
                if (v != null && v !in 0.0..1.0) {
                    issues += lintError("REPEAT_BAD_RANGE", "$addr/opacity/$end", "Opacity must be in 0..1, got $v.")
                }
            }
        }
        spec.rotation?.let { ramp ->
            for ((end, v) in listOf("from" to ramp.from, "to" to ramp.to)) {
                if (v != null && !v.isFinite()) {
                    issues += lintError("REPEAT_BAD_RANGE", "$addr/rotation/$end", "Rotation must be a finite number.")
                }
            }
        }
        spec.colors?.let { ramp ->
            for ((end, v) in listOf("from" to ramp.from, "to" to ramp.to)) {
                if (!DeckJsonScanner.isValidHexColor(v) && !COLOR_TOKEN.matches(v)) {
                    issues += lintError(
                        "REPEAT_BAD_COLOR",
                        "$addr/colors/$end",
                        "'$v' is not a colour: use #RRGGBB, #AARRGGBB or a theme token.",
                    )
                }
            }
        }
        val copies = RepeaterMath.copyCount(spec)
        if (copies > RepeatDefaults.COPY_BUDGET) {
            issues += lintWarning(
                "REPEAT_OVER_BUDGET",
                addr,
                "$copies copies is over the ${RepeatDefaults.COPY_BUDGET} copy budget measured to hold 60 fps " +
                    "at 1920x1080; it may drop frames" +
                    (if (copies > RepeatDefaults.COPY_HARD_CAP) ", and only ${RepeatDefaults.COPY_HARD_CAP} are drawn." else "."),
            )
        }
        val ignored = if (isGrid) {
            listOfNotNull("count".takeIf { spec.count != null }, "step".takeIf { spec.step != null })
        } else {
            listOfNotNull(
                "columns".takeIf { spec.columns != null },
                "rows".takeIf { spec.rows != null },
                "spacing".takeIf { spec.spacing != null },
            )
        }
        for (field in ignored) {
            issues += lintWarning(
                "REPEAT_FIELD_IGNORED",
                "$addr/$field",
                "A '${spec.layout}' repeat does not read '$field'.",
            )
        }
    }

    private fun checkFinite(v: Vec2?, addr: String, issues: MutableList<DocumentIssue>) {
        if (v != null && !(v.x.isFinite() && v.y.isFinite())) {
            issues += lintError("REPEAT_BAD_RANGE", addr, "x and y must be finite numbers.")
        }
    }

    private fun lintError(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintError, code, address, message)

    private fun lintWarning(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintWarning, code, address, message)
}

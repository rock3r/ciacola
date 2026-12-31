package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Font-aware lint for static `axes` declared on theme typography roles, text nodes, inline text
 * runs, and `change` builds that set any of them. Malformed tags are reported by [DeckDocumentCodec.validate]; this pass checks each
 * well-formed tag against the resolved face's `fvar` axes.
 *
 * Every finding is a warning because rendering stays safe: unsupported tags are ignored and
 * out-of-range values are clamped to the axis range.
 */
object DeckFontAxisLint {

    const val CODE_AXES_IGNORED: String = "FONT_AXES_IGNORED"
    const val CODE_UNSUPPORTED_AXIS: String = "UNSUPPORTED_FONT_AXIS"
    const val CODE_AXIS_OUT_OF_RANGE: String = "FONT_AXIS_OUT_OF_RANGE"
    const val CODE_AXIS_EFFECT_STATIC_FONT: String = "AXIS_EFFECT_NEEDS_VARIABLE_FONT"

    /** `true` iff any build in [document] plays an effect that drives a font axis ([AxisEffects]). */
    fun usesAxisEffects(document: DeckDocument): Boolean {
        var found = false
        for (slide in document.slides) {
            forEachNode(slide.nodes) { node ->
                if (node.builds.any { effectOf(it) in AxisEffects.IDS }) found = true
            }
            if (found) return true
        }
        return false
    }

    /**
     * Warns about builds that play an axis effect ([AxisEffects]) on text whose face, under any
     * theme, has no variable axis of that tag. Such a build still plays, but its axis changes nothing,
     * so Studio keeps it and only flags it. The text then does not move, unless the build also moves
     * something else ([movesWithoutAxis]). It also warns when the text is already at the end of the axis
     * that the effect moves to ([AxisEffectLimitLint]). [resolver] is the same as for [validate].
     */
    fun validateAxisEffects(document: DeckDocument, resolver: DeckFontResolver?): List<DocumentIssue> {
        val catalog = FontAxisCatalog { family, italic ->
            if (resolver == null || family.isNullOrBlank()) emptyList() else resolver.variationAxes(family, italic)
        }
        val themes: List<DeckThemeSpec?> = document.themes.values.toList().ifEmpty { listOf(null) }
        val issues = LinkedHashMap<String, DocumentIssue>()
        for (slide in document.slides) {
            forEachNode(slide.nodes) { node ->
                if (node.text == null) return@forEachNode
                node.builds.forEachIndexed { index, build ->
                    val effect = effectOf(build)?.takeIf { it in AxisEffects.IDS } ?: return@forEachIndexed
                    val args = argsOf(build)
                    // A change that does not decode has its own error.
                    val atBuild = runCatching { JsonMergePatch.resolveNodeBeforeBuild(node, index) }.getOrNull() ?: return@forEachIndexed
                    val blocked = themes.any { theme ->
                        AxisEffects.unavailableReason(effect, AxisEffects.textFaces(atBuild, theme), catalog, args) != null
                    }
                    val axis = AxisEffects.requiredAxis(effect, args)
                    // A channel of the author on the same axis replaces the motion of the effect.
                    val limit = if (blocked || resolver == null || channelsOf(build).any { MotionChannelNames.axisTagOrNull(it) == axis }) {
                        null
                    } else {
                        AxisEffectLimitLint.limitOf(effect, args, atBuild, themes, resolver)
                    }
                    if (!blocked && limit == null) return@forEachIndexed
                    val address = "${slide.id}/${node.id}"
                    val faces = themes.flatMap { theme -> AxisEffects.textFaces(atBuild, theme) }
                    val hasAxis = { tag: String -> faces.any { (family, italic) -> catalog.axesFor(family, italic).any { it.tag == tag } } }
                    val result = if (movesWithoutAxis(build, effect, axis, hasAxis)) {
                        "so only the rest of the animation plays"
                    } else {
                        "so the text does not move"
                    }
                    val start = "Build ${index + 1} of '${node.id}' plays '$effect', which drives font axis '$axis', but the "
                    val issue = if (limit != null) {
                        val (end, other, sign) = when (limit) {
                            AxisEffectLimitLint.Limit.Maximum -> Triple("maximum", "lower", "negative")
                            AxisEffectLimitLint.Limit.Minimum -> Triple("minimum", "higher", "positive")
                        }
                        warning(
                            AxisEffectLimitLint.CODE,
                            address,
                            start + "text is already at the font's $end for it, $result. Give the text a $other value, or set a $sign 'amount'.",
                        )
                    } else {
                        warning(
                            CODE_AXIS_EFFECT_STATIC_FONT,
                            address,
                            start + "text's font has no such variable axis, $result. Use a variable font.",
                        )
                    }
                    issues.putIfAbsent("$address|$index", issue)
                }
            }
        }
        return issues.values.toList()
    }

    /**
     * Whether [build] moves the text also in a font without [axis]: `axisRise` lifts the text into place,
     * and the author can add a channel to any effect, such as a rotation or another axis that a font of the
     * text has ([hasAxis]).
     */
    private fun movesWithoutAxis(build: Build, effect: String, axis: String?, hasAxis: (String) -> Boolean): Boolean =
        effect !in AxisEffects.AXIS_ONLY_IDS || channelsOf(build).any { channel ->
            val tag = MotionChannelNames.axisTagOrNull(channel)
            tag == null || (tag != axis && hasAxis(tag))
        }

    private fun channelsOf(build: Build): Set<String> = when (build) {
        is Build.Enter -> build.channels.keys
        is Build.Exit -> build.channels.keys
        is Build.Emphasis -> build.channels.keys
        else -> emptySet()
    }

    private fun effectOf(build: Build): String? = when (build) {
        is Build.Enter -> build.effect
        is Build.Exit -> build.effect
        is Build.Emphasis -> build.effect
        else -> null
    }

    private fun argsOf(build: Build): Map<String, JsonElement> = when (build) {
        is Build.Enter -> build.args
        is Build.Exit -> build.args
        is Build.Emphasis -> build.args
        else -> emptyMap()
    }

    /** `true` iff any theme role, text node, text run, or `change` build in [document] declares `axes`. */
    fun declaresAxes(document: DeckDocument): Boolean {
        if (rolesDeclareAxes(document)) return true
        var found = false
        for (slide in document.slides) {
            forEachNode(slide.nodes) { node ->
                if (node.text?.let(::textDeclaresAxes) == true || node.builds.any(::buildDeclaresAxes)) found = true
            }
            if (found) return true
        }
        return false
    }

    private fun rolesDeclareAxes(document: DeckDocument): Boolean =
        document.themes.values.any { theme -> theme.typography.values.any { it.axes.isNotEmpty() } }

    private fun textDeclaresAxes(text: TextPayload): Boolean =
        text.axes.isNotEmpty() || (text.value as? RichTextValue.Runs)?.runs.orEmpty().any { it.axes.isNotEmpty() }

    private fun buildDeclaresAxes(build: Build): Boolean {
        val patch = textPatch(build) ?: return false
        fun hasAxes(level: JsonElement) = ((level as? JsonObject)?.get("axes") as? JsonObject).orEmpty().isNotEmpty()
        return hasAxes(patch) || (patch["value"] as? JsonArray).orEmpty().any(::hasAxes)
    }

    private fun textPatch(build: Build): JsonObject? = (build as? Build.Change)?.set?.get("text") as? JsonObject

    /**
     * Returns axis warnings for [document]. [resolver] is the document's font resolver, or `null`
     * when the document declares no fonts (in which case any declared axes are ignored).
     *
     * A text is checked as it is on its slide at first, and after each step that changes its axes, its
     * font or its words. A problem is reported once, for the first of these states that has it. A
     * problem that starts on a later step names that step and its node.
     */
    fun validate(document: DeckDocument, resolver: DeckFontResolver?): List<DocumentIssue> {
        val issues = LinkedHashMap<String, DocumentIssue>()
        fun add(issue: DocumentIssue) {
            issues.putIfAbsent("${issue.code}|${issue.address}|${issue.message}", issue)
        }

        for ((themeName, theme) in document.themes) {
            for ((role, style) in theme.typography) {
                if (style.axes.isEmpty()) continue
                checkAxes(resolver, style.font, style.axes, style.italic == true) { problem ->
                    add(warning(problem.code, "<root>/themes/$themeName/$role", "Theme typography role '$role' ${problem.detail}"))
                }
            }
        }

        val themes: List<DeckThemeSpec?> = document.themes.values.toList().ifEmpty { listOf(null) }
        val rolesDeclareAxes = rolesDeclareAxes(document)
        for (slide in document.slides) {
            forEachNode(slide.nodes) { node ->
                val earlier = HashSet<String>()
                for (state in textStates(node, slide.beats.lastIndex, rolesDeclareAxes)) {
                    val current = HashSet<String>()
                    for (theme in themes) {
                        checkText(node.id, state.text, theme, resolver) { level, subject, problem ->
                            val keys = problem.keys.map { "$level|${problem.code}|$it" }
                            current += keys
                            if (earlier.containsAll(keys)) return@checkText
                            val issue = warning(problem.code, "${slide.id}/${node.id}", "$subject ${problem.detail}")
                            add(if (state.beat == null) issue else issue.copy(nodeId = node.id, beat = state.beat))
                        }
                    }
                    earlier += current
                }
            }
        }
        return issues.values.toList()
    }

    /** A text as it is after [beat], or, with `null`, as it is on the slide at first. */
    private class TextState(val beat: Int?, val text: TextPayload)

    /**
     * The different states of the text of [node] that can have axis problems, in the order of their steps.
     * Resolving a step decodes the node, so this does it only for changes that matter here, and only for a
     * text that can have axes. A change that does not decode has its own error, so its step is left out.
     */
    private fun textStates(node: NodeSpec, lastBeat: Int, rolesDeclareAxes: Boolean): List<TextState> {
        val text = node.text ?: return emptyList()
        val changes = node.builds.filter { build -> textPatch(build)?.keys.orEmpty().any { it in AXIS_TEXT_KEYS } }
        if (changes.isEmpty() || !(rolesDeclareAxes || textDeclaresAxes(text) || changes.any(::buildDeclaresAxes))) {
            return listOf(TextState(null, text))
        }
        // A change on the first step is part of how the slide starts.
        val atFirst = if (changes.any { it.beat == 0 }) resolvedAtBeatOrNull(node, 0)?.text ?: text else text
        val later = changes.map { it.beat }.filter { it in 1..lastBeat }.distinct().sorted().mapNotNull { beat ->
            resolvedAtBeatOrNull(node, beat)?.text?.let { TextState(beat, it) }
        }
        return listOf(TextState(null, atFirst)) + later
    }

    /** Checks [text] of the node [nodeId] under [theme]. [report] gets the level, `node` or `run`, the subject and the problem. */
    private fun checkText(
        nodeId: String,
        text: TextPayload,
        theme: DeckThemeSpec?,
        resolver: DeckFontResolver?,
        report: (level: String, subject: String, problem: AxisProblem) -> Unit,
    ) {
        val role = theme?.typography?.forStyle(text.style)
        val nodeFamily = text.font ?: role?.font
        val nodeItalic = text.italic ?: role?.italic ?: false
        // Check the coordinates the renderer actually applies: inherited axes count
        // whenever a level switches to a different font than the one they were set for.
        val nodeAxes = FontAxes.merge(role?.axes.orEmpty(), text.axes, text.weight)
        val nodeSwitchesFont = text.font != null && text.font != role?.font
        if (text.axes.isNotEmpty() || (nodeSwitchesFont && nodeAxes.isNotEmpty())) {
            checkAxes(resolver, nodeFamily, nodeAxes, nodeItalic) { report("node", "Text node '$nodeId'", it) }
        }
        val nodeDrawsWeightAxis = FontAxes.WEIGHT in nodeAxes && hasWeightAxis(resolver, nodeFamily, nodeItalic)
        for (run in (text.value as? RichTextValue.Runs)?.runs.orEmpty()) {
            val runFamily = run.font ?: nodeFamily
            val runItalic = run.italic ?: nodeItalic
            val merged = FontAxes.merge(nodeAxes, run.axes, run.weight)
            // The text around the run is drawn at its `wght`, and the run takes over that weight. In a font
            // with no weight axis it is a plain weight, so the coordinate is not ignored.
            val keepsWeight = nodeDrawsWeightAxis && FontAxes.WEIGHT !in run.axes && !hasWeightAxis(resolver, runFamily, runItalic)
            val runAxes = if (keepsWeight) merged - FontAxes.WEIGHT else merged
            val runSwitchesFont = run.font != null && run.font != nodeFamily
            if (run.axes.isEmpty() && !(runSwitchesFont && runAxes.isNotEmpty())) continue
            checkAxes(resolver, runFamily, runAxes, runItalic) {
                report("run", "Text run '${run.text.take(RUN_PREVIEW_CHARS)}' in '$nodeId'", it)
            }
        }
    }

    private fun hasWeightAxis(resolver: DeckFontResolver?, familyName: String?, italic: Boolean): Boolean =
        resolver != null && familyName != null && resolver.variationAxes(familyName, italic).any { it.tag == FontAxes.WEIGHT }

    /**
     * What is wrong with some axes. [detail] follows the name of what declares them. [keys] tell whether two
     * problems with the same [code] are the same one: there is one for each axis, with its font.
     */
    private class AxisProblem(val code: String, val detail: String, val keys: List<String>)

    private fun checkAxes(
        resolver: DeckFontResolver?,
        familyName: String?,
        axes: Map<String, Double>,
        italic: Boolean,
        report: (AxisProblem) -> Unit,
    ) {
        val validAxes = axes.filterKeys { FontAxes.isValidTag(it) }
        if (validAxes.isEmpty()) return
        val tags = validAxes.keys.sorted()
        fun ignored(reason: String) =
            AxisProblem(CODE_AXES_IGNORED, "declares axes $tags but $reason; axes are ignored.", tags.map { "$familyName|$it" })
        if (resolver == null || familyName.isNullOrBlank()) {
            report(ignored("does not use a declared deck font"))
            return
        }
        // Unknown families are reported as UNKNOWN_FONT by static validation.
        val resolution = resolver.resolveAxes(familyName, validAxes, italic) ?: return
        val family = resolver.resolveFamily(familyName)
        val isVariable = family?.faces?.any { it.inspection?.variationAxes?.isNotEmpty() == true } == true
        if (!isVariable) {
            report(ignored("font '$familyName' has no variation axes"))
            return
        }
        for (tag in resolution.unsupported) {
            report(
                AxisProblem(
                    CODE_UNSUPPORTED_AXIS,
                    "sets axis '$tag', which font '$familyName' does not support; it is ignored.",
                    listOf("$familyName|$tag"),
                ),
            )
        }
        for (clamped in resolution.clamped) {
            report(
                AxisProblem(
                    CODE_AXIS_OUT_OF_RANGE,
                    "sets axis '${clamped.tag}' to ${formatNumber(clamped.requested)}, outside font " +
                        "'$familyName' range [${formatNumber(clamped.min)}, ${formatNumber(clamped.max)}]; " +
                        "clamped to ${formatNumber(clamped.applied)}.",
                    listOf("$familyName|${clamped.tag}|${clamped.requested}"),
                ),
            )
        }
    }

    private fun forEachNode(nodes: List<NodeSpec>, visit: (NodeSpec) -> Unit) {
        for (node in nodes) {
            visit(node)
            val children = node.stack?.children ?: node.row?.children ?: node.column?.children ?: node.loupe?.children
            if (children != null) forEachNode(children, visit)
        }
    }

    private fun formatNumber(value: Double): String {
        val asLong = value.toLong()
        return if (value == asLong.toDouble()) asLong.toString() else value.toString()
    }

    private fun warning(code: String, address: String, message: String) =
        DocumentIssue(IssueSeverity.LintWarning, code, address, message)

    private const val RUN_PREVIEW_CHARS = 24

    /** The fields of `text` that decide which axes its words have, and in which font. */
    private val AXIS_TEXT_KEYS = setOf("value", "style", "font", "weight", "italic", "axes")
}

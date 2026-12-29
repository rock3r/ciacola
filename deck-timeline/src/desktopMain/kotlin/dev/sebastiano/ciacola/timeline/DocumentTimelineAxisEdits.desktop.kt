package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import dev.sebastiano.ciacola.document.AxisEffects
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.EmphasisPresetDeclarations
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.document.forStyle
import dev.sebastiano.ciacola.theme.DeckThemes
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.abs

/**
 * Document edits behind the Animate inspector's variable font axis controls: target coordinates of
 * a `change` build (`set.text.axes`) and the axis arguments of the `axisWave` / `axisRise` presets.
 */
internal object DocumentTimelineAxisEdits {

    /** The font family and italic flag [node]'s text resolves to under [themeName], or `null` for non-text nodes. */
    fun textFace(doc: DeckDocument, themeName: String?, node: NodeSpec): Pair<String?, Boolean>? {
        val text = node.text ?: return null
        val role = roleStyle(doc, themeName, text.style)
        return (text.font ?: role?.font) to (text.italic ?: role?.italic ?: false)
    }

    /**
     * [node] as it stands where build [buildIndex] runs: after it for a `change` build (whose own
     * patch may switch the face its axis targets apply to), before it for any other build.
     */
    fun nodeAtBuild(node: NodeSpec, buildIndex: Int): NodeSpec = when {
        buildIndex !in node.builds.indices -> node
        node.builds[buildIndex] is Build.Change -> JsonMergePatch.resolveNodeAfterBuild(node, buildIndex)
        else -> JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex)
    }

    /**
     * The coordinates that the stage draws [node]'s text at, for [node] as [nodeAtBuild] resolves it: the
     * `wght` implied by the weight (the role's default included), then the theme role's axes, then the
     * node's own axes. A node with its own weight does not inherit the role's `wght`.
     */
    fun drawnAxes(doc: DeckDocument, themeName: String?, node: NodeSpec): Map<String, Double> {
        val text = node.text ?: return emptyMap()
        val role = roleStyle(doc, themeName, text.style)
        return buildMap {
            (text.weight ?: role?.weight ?: DeckThemes.defaultRoleWeight(text.style))?.let { put(FontAxes.WEIGHT, it.toDouble()) }
            putAll(FontAxes.merge(role?.axes.orEmpty(), text.axes, text.weight))
        }
    }

    /**
     * Whether [build] itself sets axis [tag], in `set.text.axes`. For `wght`, a `set.text.weight` counts
     * too: Bold on a Build Step writes one, and the text is drawn at it.
     */
    fun setsAxis(build: Build.Change, tag: String): Boolean {
        val text = build.set["text"] as? JsonObject ?: return false
        return tag in (text["axes"] as? JsonObject).orEmpty() || (tag == FontAxes.WEIGHT && "weight" in text)
    }

    /**
     * Sets (or with a `null` [value], removes) the `change` build's target for axis [tag]. For `wght` the
     * build's own weight goes away too, so the build keeps one value for how bold the text is.
     */
    fun setChangeAxisTarget(
        doc: DeckDocument,
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        tag: String,
        value: Double?,
    ): DeckDocument = updateBuild(doc, slideId, nodeId, buildIndex) { build ->
        if (build !is Build.Change) return@updateBuild build
        val text = build.set["text"] as? JsonObject ?: JsonObject(emptyMap())
        val axes = LinkedHashMap(text["axes"] as? JsonObject ?: JsonObject(emptyMap()))
        if (value == null) axes.remove(tag) else axes[tag] = JsonPrimitive(value)
        val nextText = LinkedHashMap<String, JsonElement>(text)
        if (tag == FontAxes.WEIGHT) nextText.remove("weight")
        if (axes.isEmpty()) nextText.remove("axes") else nextText["axes"] = JsonObject(axes)
        val nextSet = LinkedHashMap<String, JsonElement>(build.set)
        if (nextText.isEmpty()) nextSet.remove("text") else nextSet["text"] = JsonObject(nextText)
        build.copy(set = JsonObject(nextSet))
    }

    /** `true` when [effectId] is a preset whose `axis` argument names the variable axis it drives. */
    fun isAxisPreset(effectId: String?): Boolean = effectId in AxisEffects.IDS

    /** Names of the [effectId] arguments measured in axis units, which the inspector ranges by the axis span. */
    fun axisUnitArgs(effectId: String?): List<String> = when (effectId) {
        MotionPresetDeclarations.AXIS_WAVE -> listOf("amplitude", "offset")
        MotionPresetDeclarations.AXIS_RISE -> listOf("axisFrom")
        EmphasisPresetDeclarations.WEIGHT_PULSE -> listOf("amount")
        else -> emptyList()
    }

    /**
     * Short slider label for axis-unit argument [name], so it fits the inspector's label column;
     * the declared label (which spells out the unit) goes in the tooltip.
     */
    fun axisUnitArgLabel(name: String): String = when (name) {
        "amplitude" -> "Swing"
        "offset" -> "Bias"
        "axisFrom" -> "Start offset"
        "amount" -> "Swell"
        else -> name
    }

    /** The declared argument spec of [effectId] named [name]. */
    fun argSpec(effectId: String, name: String): ParamSpec<*>? =
        MotionPresetDeclarations.all.firstOrNull { it.id == effectId }?.args?.firstOrNull { it.name == name }

    /** The axis a preset build drives: its `axis` argument, or the declared default (`wght`). */
    fun presetAxis(build: Build): String {
        val raw = (effectArgs(build)?.get("axis") as? JsonPrimitive)?.content
        val default = (argSpec(effectOf(build).orEmpty(), "axis") as? ParamSpec.StringParam)?.defaultValue ?: "wght"
        return raw?.takeIf { FontAxes.isValidTag(it) } ?: default
    }

    /** The numeric value of [build]'s argument [name], falling back to the declared default. */
    fun numericArg(build: Build, name: String): Double {
        val raw = (effectArgs(build)?.get(name) as? JsonPrimitive)?.doubleOrNull
        if (raw != null) return raw
        return ((argSpec(effectOf(build).orEmpty(), name) as? ParamSpec.FloatParam)?.defaultValue ?: 0f).toDouble()
    }

    /**
     * Slider range for an axis-unit argument: the full span of [axis] either way, so a swing or a
     * starting offset can reach from one end of the axis to the other.
     */
    fun axisUnitRange(axis: VariationAxisRange): ClosedFloatingPointRange<Float> {
        val span = abs(axis.maxValue - axis.minValue).coerceAtLeast(1f)
        return -span..span
    }

    /** Sets (or with a `null` [value], removes) argument [name] on an enter, exit or emphasis build. */
    fun setEffectArg(
        doc: DeckDocument,
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        name: String,
        value: JsonElement?,
    ): DeckDocument = updateBuild(doc, slideId, nodeId, buildIndex) { build ->
        val args = effectArgs(build) ?: return@updateBuild build
        val next = LinkedHashMap(args)
        if (value == null) next.remove(name) else next[name] = value
        when (build) {
            is Build.Enter -> build.copy(args = next)
            is Build.Exit -> build.copy(args = next)
            is Build.Emphasis -> build.copy(args = next)
            else -> build
        }
    }

    fun effectOf(build: Build): String? = when (build) {
        is Build.Enter -> build.effect
        is Build.Exit -> build.effect
        is Build.Emphasis -> build.effect
        else -> null
    }

    private fun effectArgs(build: Build): Map<String, JsonElement>? = when (build) {
        is Build.Enter -> build.args
        is Build.Exit -> build.args
        is Build.Emphasis -> build.args
        else -> null
    }

    /** The theme's override for typography role [style]; text without a style takes none, as in the renderer. */
    private fun roleStyle(doc: DeckDocument, themeName: String?, style: String?) =
        (doc.themes[themeName ?: doc.defaultTheme] ?: doc.themes.values.firstOrNull())?.typography?.forStyle(style)

    /** Replaces build [buildIndex] of [nodeId] on [slideId] with [transform] of it. */
    internal fun updateBuild(
        doc: DeckDocument,
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        transform: (Build) -> Build,
    ): DeckDocument = DocumentTimelineMutationSupport.updateNodeOnSlide(doc, slideId, nodeId) { node ->
        if (buildIndex !in node.builds.indices) return@updateNodeOnSlide node
        val builds = node.builds.toMutableList()
        builds[buildIndex] = transform(builds[buildIndex])
        node.copy(builds = builds)
    }
}

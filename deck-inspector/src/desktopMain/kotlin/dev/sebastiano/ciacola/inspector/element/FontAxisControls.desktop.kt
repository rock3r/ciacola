package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.core.fonts.DrawnFontWeights
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.core.fonts.FontOrigin
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.forStyle
import dev.sebastiano.ciacola.document.render.createDocumentFontResolver
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.theme.DeckThemes
import dev.sebastiano.ciacola.ui.CompactSliderRow
import dev.sebastiano.ciacola.ui.formatInspectorNumber
import dev.sebastiano.ciacola.ui.InspectorTooltip
import java.nio.file.Path
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlinx.serialization.json.JsonPrimitive

/**
 * A [FontAxisCatalog] backed by the same shared font resolver the renderer uses for the document
 * [document] returns and the deck directory [deckDir] returns. Both are read on every lookup, so
 * the catalog follows font declaration edits and deck switches.
 */
fun documentFontAxisCatalog(document: () -> DeckDocument, deckDir: () -> Path?): FontAxisCatalog = object : FontAxisCatalog {
    override fun axesFor(familyName: String?, italic: Boolean): List<VariationAxisRange> = knownAxesFor(familyName, italic).orEmpty()

    /** `null` for a family that the deck does not declare, for a system font, and for a font whose file did not load. */
    override fun knownAxesFor(familyName: String?, italic: Boolean): List<VariationAxisRange>? {
        if (familyName.isNullOrBlank()) return null
        val resolver = createDocumentFontResolver(document(), deckDir()?.toAbsolutePath()?.toString()) ?: return null
        val family = resolver.resolveFamily(familyName)?.takeIf { it.origin == FontOrigin.Bundled } ?: return null
        return resolver.variationAxes(family.familyName, italic)
    }
}

/** The weights that the renderer draws the deck's fonts at, with the same font files as [documentFontAxisCatalog]. */
fun documentDrawnFontWeights(document: () -> DeckDocument, deckDir: () -> Path?): DrawnFontWeights =
    DrawnFontWeights { familyName, weight, axes, italic ->
        if (familyName == null) {
            weight
        } else {
            createDocumentFontResolver(document(), deckDir()?.toAbsolutePath()?.toString())?.drawnWeight(familyName, weight, axes, italic) ?: weight
        }
    }

/** One axis slider: the axis, its label and tooltip, the value it shows, and its snapping. */
@Immutable
internal data class FontAxisSliderModel(
    val axis: VariationAxisRange,
    val label: String,
    val tooltip: String,
    val value: Double,
    val modified: Boolean,
    val decimals: Int,
) {
    val tag: String get() = axis.tag
    val range: ClosedFloatingPointRange<Float> get() = minOf(axis.minValue, axis.maxValue)..maxOf(axis.minValue, axis.maxValue)

    /** Snaps a raw slider position to this axis's display precision, inside its range. */
    fun snap(raw: Float): Double {
        val scale = 10.0.pow(decimals)
        val clamped = raw.coerceIn(range.start, range.endInclusive).toDouble()
        return (clamped * scale).roundToLong() / scale
    }

    fun format(value: Double): String = formatInspectorNumber(value, decimals)
}

/**
 * Slider rows for the editable [axes] of a face. [values] holds the coordinates in effect (an axis
 * missing from it shows the font's default) and [modifiedTags] the tags set at the level being
 * edited, which get a reset dot.
 */
internal fun fontAxisSliderModels(
    axes: List<VariationAxisRange>,
    values: Map<String, Double>,
    modifiedTags: Set<String>,
): List<FontAxisSliderModel> = FontAxes.editableAxes(axes).map { axis ->
    val span = abs(axis.maxValue - axis.minValue)
    val decimals = when {
        span >= 100f -> 0
        span >= 10f -> 1
        else -> 2
    }
    val lo = minOf(axis.minValue, axis.maxValue).toDouble()
    val hi = maxOf(axis.minValue, axis.maxValue).toDouble()
    val fmt = { v: Float -> formatInspectorNumber(v.toDouble(), decimals) }
    FontAxisSliderModel(
        axis = axis,
        label = FontAxes.displayName(axis),
        tooltip = "${fmt(axis.minValue)} to ${fmt(axis.maxValue)}, default ${fmt(axis.defaultValue)}",
        value = (values[axis.tag] ?: axis.defaultValue.toDouble()).coerceIn(lo, hi),
        modified = axis.tag in modifiedTags,
        decimals = decimals,
    )
}

/** The axis coordinates [text] renders with: `wght` from its weight, then its role's and its own axes ([FontAxes.merge]). */
internal fun textAxisValues(text: TextPayload, role: TextStyleOverride?): Map<String, Double> = buildMap {
    (text.weight ?: role?.weight ?: DeckThemes.defaultRoleWeight(text.style))?.let { put(FontAxes.WEIGHT, it.toDouble()) }
    putAll(FontAxes.merge(role?.axes.orEmpty(), text.axes, text.weight))
}

/** The axis sliders of [text]'s own face, with the values it renders with. */
internal fun DocumentElementInspectorController.textAxisModels(
    text: TextPayload,
    typography: Map<String, TextStyleOverride>,
): List<FontAxisSliderModel> {
    val role = typography.forStyle(text.style)
    val axes = fontAxisCatalog.axesFor(text.font ?: role?.font, text.italic ?: role?.italic ?: false)
    return fontAxisSliderModels(axes, textAxisValues(text, role), modifiedTags = emptySet())
}

/**
 * Sets the axis [tag] of the texts [ids] to [value], in the slider drag that is open. A text that showed
 * [value] when the drag started stays as it was, so a drag back to the start leaves an unset axis unset.
 */
internal fun DocumentElementInspectorController.dragTextAxis(
    ids: List<String>,
    tag: String,
    value: Double,
    typography: Map<String, TextStyleOverride>,
) {
    val at = nodeEditTarget(ids) ?: return
    val patch = JsonMergePatch.nestedPatch(listOf("text", "axes", tag), JsonPrimitive(value))
    // Every change of a drag edits the document from the start of the drag.
    applyMutation("Edit text axes", useActiveGesture = true, at = at) { doc ->
        val nodes = doc.slides.firstOrNull { it.id == at.slideId }?.nodes.orEmpty()
        val moved = ids.filter { id ->
            val text = DocumentThemeResolver.findNode(nodes, id)?.let { JsonMergePatch.resolveNodeAtBeat(it, at.beat).text }
            val shown = text?.let { textAxisModels(it, typography) }?.find { it.tag == tag }
            shown?.snap(shown.value.toFloat()) != value
        }
        patchNodesTransform(moved.associateWith { patch }, at)?.invoke(doc) ?: doc
    }
}

/**
 * Font-driven axis sliders: one row per axis the selected face exposes, labelled for humans with
 * the range and default in a tooltip (never the OpenType tag, #180). Renders nothing for static
 * fonts. Each drag runs inside one gesture
 * ([onGestureStart] / [onGestureEnd]) so it commits as a single undo step. An axis in [mixedTags] has
 * different values in the selected texts: its row reads `Mixed`. [editTarget] is what the rows edit.
 */
@Composable
internal fun FontAxisSliders(
    axes: List<VariationAxisRange>,
    values: Map<String, Double>,
    modifiedTags: Set<String>,
    tagPrefix: String,
    onGestureStart: (tag: String, label: String) -> Unit,
    onChange: (tag: String, value: Double) -> Unit,
    onGestureEnd: () -> Unit,
    onReset: (tag: String) -> Unit,
    mixedTags: Set<String> = emptySet(),
    editTarget: Any? = null,
) {
    val models = fontAxisSliderModels(axes, values, modifiedTags)
    if (models.isEmpty()) return
    Column(Modifier.fillMaxWidth().testTag("ciacola-$tagPrefix-axes")) {
        for (model in models) {
            val tag = model.tag.trimEnd()
            val mixed = model.tag in mixedTags
            InspectorTooltip(model.tooltip) {
                CompactSliderRow(
                    label = model.label,
                    value = model.value.toFloat(),
                    valueRange = model.range,
                    valueText = if (mixed) MIXED_VALUE_PLACEHOLDER else model.format(model.value),
                    tagPrefix = "$tagPrefix-axis-$tag",
                    modified = model.modified,
                    onReset = { onReset(model.tag) },
                    onGestureStart = { onGestureStart(model.tag, model.label) },
                    onChange = { raw ->
                        val snapped = model.snap(raw)
                        if (mixed || snapped != model.value) onChange(model.tag, snapped)
                    },
                    onGestureEnd = onGestureEnd,
                    editTarget = editTarget,
                )
            }
        }
    }
}

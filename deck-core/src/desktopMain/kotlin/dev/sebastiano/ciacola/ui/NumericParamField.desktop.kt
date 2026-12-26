package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.sebastiano.ciacola.document.ParamResolver
import dev.sebastiano.ciacola.document.ParamSpec
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonElement

/**
 * How a numeric [ParamSpec] reads in an [InspectorNumberField]: the [label] without a trailing unit,
 * the [unit] shown after the value, the arrow and scrub [step], the [decimals] the field keeps, the
 * [range] it accepts, and the [maxDigits] of a typed whole part, enough for every value in [range].
 */
data class NumericParamFormat(
    val label: String,
    val unit: String,
    val step: Double,
    val decimals: Int,
    val range: ClosedFloatingPointRange<Double>,
    val maxDigits: Int = wholeDigitsFor(range),
)

/**
 * The whole-part digits a field needs to accept every value in [range], without the sign: the
 * default for a range inside it, and more only for a wider range (`Int.MIN_VALUE..Int.MAX_VALUE`
 * needs 10).
 */
fun wholeDigitsFor(range: ClosedFloatingPointRange<Double>): Int {
    val widest = maxOf(abs(range.start), abs(range.endInclusive))
    val digits = if (widest < 1.0) 1 else floor(log10(widest)).toInt() + 1
    return maxOf(DEFAULT_NUMBER_FIELD_DIGITS, digits)
}

/**
 * The [NumericParamFormat] of a float or int [spec]; `null` for any other parameter.
 *
 * - The unit is the spec's own, else a short unit written at the end of its label, as in
 *   `Distance (em)` or `Tilt (deg)`; the label then drops it.
 * - The step is the spec's own. Without one, a float steps by a round number near a hundredth of its
 *   range (`0..1920` steps by 20, `0..1` by 0.01), so arrows and drags cover the range at a usable pace.
 * - A float keeps the decimals of its step; one without its own step keeps one more, so a value
 *   between steps can still be typed.
 */
fun numericParamFormat(spec: ParamSpec<*>): NumericParamFormat? {
    val (label, labelUnit) = splitLabelUnit(spec.label)
    return when (spec) {
        is ParamSpec.FloatParam -> {
            val range = spec.range.start.toDouble()..spec.range.endInclusive.toDouble()
            val own = spec.step?.toDouble()?.takeIf { it > 0.0 }
            val step = own ?: roundStep((range.endInclusive - range.start) / 100.0)
            val decimals = (decimalsOf(step) + if (own == null) 1 else 0).coerceAtMost(4)
            NumericParamFormat(label, spec.unit ?: labelUnit, step, decimals, range)
        }
        is ParamSpec.IntParam -> NumericParamFormat(
            label = label,
            unit = spec.unit ?: labelUnit,
            step = spec.step.coerceAtLeast(1).toDouble(),
            decimals = 0,
            range = spec.range.first.toDouble()..spec.range.last.toDouble(),
        )
        else -> null
    }
}

/** Units a label may end with, as `(em)`, and how the field shows them. */
private val LABEL_UNITS = mapOf("em" to "em", "deg" to "°", "px" to "px", "ms" to "ms", "%" to "%")

private fun splitLabelUnit(label: String): Pair<String, String> {
    val match = Regex("""^(.*\S)\s*\(([^()]+)\)$""").matchEntire(label.trim()) ?: return label to ""
    val unit = LABEL_UNITS[match.groupValues[2].trim()] ?: return label to ""
    return match.groupValues[1] to unit
}

/** The nearest of 1, 2 and 5 times a power of ten to [raw] (at least 0.001). */
internal fun roundStep(raw: Double): Double {
    if (raw <= 0.001) return 0.001
    val magnitude = 10.0.pow(floor(log10(raw)))
    val nice = listOf(1.0, 2.0, 5.0, 10.0).minBy { abs(it * magnitude - raw) }
    return nice * magnitude
}

/** How many decimals [step] needs: 20 → 0, 0.5 → 1, 0.05 → 2. */
internal fun decimalsOf(step: Double): Int {
    for (d in 0..4) {
        val scaled = step * 10.0.pow(d)
        if (abs(scaled - scaled.roundToInt()) < 1e-6) return d
    }
    return 4
}

/**
 * One float or int effect argument as a typed numeric field: label (drag it to scrub), the value,
 * and the unit, with the modified dot before the label (click it to reset). A scrub is one gesture;
 * a typed entry is one edit, and so is a held arrow or a quick run of arrow steps ([InspectorNumberField]).
 * Typed values outside the range are flagged, not
 * clamped into the document.
 */
@Composable
internal fun NumericParamRow(
    spec: ParamSpec<*>,
    raw: JsonElement?,
    editor: ParamRowEditor,
    tag: String,
    editTarget: Any?,
    textInputModifier: Modifier,
    mixed: Boolean,
) {
    val format = numericParamFormat(spec) ?: return
    val value = when (spec) {
        is ParamSpec.FloatParam -> ParamResolver.resolve(spec, raw).value.toDouble()
        is ParamSpec.IntParam -> ParamResolver.resolve(spec, raw).value.toDouble()
        else -> return
    }
    InspectorNumberField(
        value = value,
        mixed = mixed,
        onValueChange = { v, inGesture ->
            when (spec) {
                is ParamSpec.FloatParam -> editor.setFloat(spec, v.toFloat(), inGesture)
                is ParamSpec.IntParam -> editor.setInt(spec, v.roundToInt(), inGesture)
                else -> Unit
            }
        },
        tag = tag,
        modifier = Modifier.fillMaxWidth(),
        label = format.label,
        accessibleName = format.label.ifBlank { spec.name },
        step = format.step,
        range = format.range,
        decimals = format.decimals,
        suffix = format.unit,
        trimTrailingZeros = true,
        // A label the column cuts shows its full name in a tooltip (see [InspectorRowLabel]).
        leading = { ModifiedDot(editor.isModified(spec.name), spec.label, "ciacola-$tag") { editor.reset(spec.name) } },
        onBeginGesture = { editor.beginGesture("Adjust ${format.label}") },
        onCommitGesture = editor::commitGesture,
        textInputModifier = textInputModifier,
        editTarget = editTarget,
        maxDigits = format.maxDigits,
    )
}


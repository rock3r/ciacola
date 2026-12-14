package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

/**
 * How the inspector shows one kind of number (#504). Every number field and every read-only number
 * in the Design tab takes its decimals and its unit from one of these, so a value that means the
 * same thing always reads the same way:
 *
 * - right-aligned tabular digits in the body style;
 * - at most [decimals] decimals, without trailing zeros when [trimTrailingZeros] (`12`, `12.5`);
 * - a minus sign only below zero (`-0.04` with no decimals reads `0`, not `-0`);
 * - the [unit] right after the digits, in the muted caption style, with [InspectorNumberDefaults.UnitGap]
 *   between them (`120.5px`, `-12.5°`, `80%`).
 *
 * Use the named formats ([Length], [Angle], [Percent], [Duration], [Count]) for those kinds of
 * value; use [plain] or [forStep] for a value with no unit, such as a ratio or a strength.
 */
@Immutable
data class InspectorNumberFormat(
    val unit: String = "",
    val decimals: Int = 0,
    val trimTrailingZeros: Boolean = true,
) {
    init {
        require(decimals in 0..MAX_DECIMALS) { "decimals must be in 0..$MAX_DECIMALS, was $decimals" }
    }

    /** [value] as digits only, without the unit. */
    fun format(value: Double): String = formatInspectorNumber(value, decimals, trimTrailingZeros)

    /** [value] with its unit, for text that has no separate unit slot (tooltips, spoken values). */
    fun formatWithUnit(value: Double): String = format(value) + unit

    /**
     * [range] with both ends rounded to the decimals this format shows, so the bounds a field checks
     * are the bounds it shows. A bound computed in floating point, such as `0.05f * 100` for a 5%
     * minimum (`5.000000074505806`), would otherwise reject a typed `5`.
     */
    fun snapRange(range: ClosedFloatingPointRange<Double>): ClosedFloatingPointRange<Double> {
        fun snap(v: Double) = if (v.isFinite()) format(v).toDouble() else v
        return snap(range.start)..snap(range.endInclusive)
    }

    companion object {
        /** The most decimals a format keeps. */
        const val MAX_DECIMALS: Int = 4

        /** A position or size on the stage: frame, padding, radius, stroke, type size. Half units show. */
        val Length: InspectorNumberFormat = InspectorNumberFormat(unit = "px", decimals = 1)

        /** A rotation or a direction, in degrees. */
        val Angle: InspectorNumberFormat = InspectorNumberFormat(unit = "°", decimals = 1)

        /** A scale or an opacity, as a percentage of the full value. */
        val Percent: InspectorNumberFormat = InspectorNumberFormat(unit = "%", decimals = 0)

        /** A time, in whole milliseconds. */
        val Duration: InspectorNumberFormat = InspectorNumberFormat(unit = "ms", decimals = 0)

        /** A whole count, such as copies, rows or a seed. */
        val Count: InspectorNumberFormat = InspectorNumberFormat(unit = "", decimals = 0)

        /** A value with no unit, shown with up to [decimals] decimals. */
        fun plain(decimals: Int): InspectorNumberFormat = InspectorNumberFormat(unit = "", decimals = decimals)

        /** A value with [unit] that steps by [step], with as many decimals as the step needs (`0.05` → 2). */
        fun forStep(step: Double, unit: String = ""): InspectorNumberFormat =
            InspectorNumberFormat(unit = unit, decimals = decimalsForStep(step))
    }
}

/**
 * [value] with at most [decimals] decimals in `Locale.US` (a point, never a comma, so the text parses
 * back), rounded half up. With [trimTrailingZeros], zeros after the point and a bare point go. A value
 * that rounds to zero never shows a minus sign.
 */
fun formatInspectorNumber(value: Double, decimals: Int, trimTrailingZeros: Boolean = true): String {
    if (value.isNaN()) return ""
    if (value.isInfinite()) return if (value > 0) "∞" else "-∞"
    val text = String.format(Locale.US, "%.${decimals}f", value)
    val trimmed = if (trimTrailingZeros && '.' in text) text.trimEnd('0').trimEnd('.') else text
    return if (trimmed.startsWith('-') && trimmed.drop(1).all { it == '0' || it == '.' }) trimmed.drop(1) else trimmed
}

/** How many decimals a value that steps by [step] needs: 20 → 0, 0.5 → 1, 0.05 → 2. */
fun decimalsForStep(step: Double): Int {
    for (d in 0..InspectorNumberFormat.MAX_DECIMALS) {
        val scaled = step * 10.0.pow(d)
        val whole = scaled.roundToInt()
        if (whole != 0 && abs(scaled - whole) < 1e-6) return d
    }
    return InspectorNumberFormat.MAX_DECIMALS
}

/** Shared metrics of [InspectorNumberFormat] text. */
object InspectorNumberDefaults {
    /**
     * The space between a number and its unit, in a field and in a read-only value alike. A field's
     * own caret room adds to it, so a read-only value adds that room here to line up.
     */
    val UnitGap: Dp = 2.dp

    /**
     * The extra room a read-only value leaves where a field keeps room for its caret. None: measured in
     * real-window captures, a field's unit already sits [UnitGap] from its digits.
     */
    internal val ReadoutCaretRoom: Dp = 0.dp
}

/**
 * A read-only number in the inspector, such as the value next to a slider: [text] in right-aligned
 * tabular digits, then [unit] muted, exactly as an [InspectorNumberField] shows a value and its unit.
 * [text] is usually [InspectorNumberFormat.format]; a placeholder such as `Mixed` shows without a unit.
 */
@Composable
fun InspectorNumberText(
    text: String,
    unit: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tag: String? = null,
) {
    val colors = JewelTheme.globalColors
    Row(
        // One node for assistive tech: the value and its unit are read together.
        modifier = modifier.semantics(mergeDescendants = true) {}.then(if (tag != null) Modifier.testTag(tag) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
    ) {
        Text(
            text = text,
            style = inspectorBodyStyle(),
            color = if (enabled) colors.text.normal else colors.text.disabled,
            textAlign = TextAlign.End,
            maxLines = 1,
        )
        if (unit.isNotEmpty()) {
            Text(
                text = unit,
                style = inspectorCaptionStyle(),
                color = if (enabled) colors.text.info else colors.text.disabled,
                maxLines = 1,
                modifier = Modifier.padding(start = InspectorNumberDefaults.UnitGap + InspectorNumberDefaults.ReadoutCaretRoom),
            )
        }
    }
}

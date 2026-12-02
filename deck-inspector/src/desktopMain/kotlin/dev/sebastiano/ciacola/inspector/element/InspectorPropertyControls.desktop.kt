package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.selectAll
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isAltPressed as isPointerAltPressed
import androidx.compose.ui.input.pointer.isShiftPressed as isPointerShiftPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rovingFocusItem
import dev.sebastiano.ciacola.ui.InspectorTooltip
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.ModifiedDot
import dev.sebastiano.ciacola.ui.inspectorAccent
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import java.awt.Cursor
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

/** Placeholder shown in numeric fields when a multi-selection has differing values. */
const val MIXED_VALUE_PLACEHOLDER: String = "Mixed"

/** Formats a number with up to [decimals] decimals and no trailing zeros, using `Locale.US`. */
internal fun formatCompactNumber(value: Double, decimals: Int = 1): String {
    val factor = Math.pow(10.0, decimals.toDouble())
    val rounded = (value * factor).roundToLong() / factor
    return if (abs(rounded - rounded.roundToLong()) < 1e-9) {
        rounded.roundToLong().toString()
    } else {
        String.format(Locale.US, "%.${decimals}f", rounded).trimEnd('0').trimEnd('.')
    }
}

/**
 * Returns the shared value of [values], or `null` ("Mixed") when they differ by more than
 * [tolerance]. An empty list yields `null`.
 */
internal fun sharedValueOrMixed(values: List<Double>, tolerance: Double = 1e-6): Double? {
    val first = values.firstOrNull() ?: return null
    return if (values.all { abs(it - first) <= tolerance }) first else null
}

/** Compact 3×3 transform-origin anchor grid (`0, 0.5, 1` on each axis). */
@Composable
internal fun AnchorGrid(
    originX: Double?,
    originY: Double?,
    tag: String,
    onPick: (Double, Double) -> Unit,
) {
    val editable = LocalInspectorEnabled.current
    val colors = JewelTheme.globalColors
    val accent = inspectorAccent()
    val stops = listOf(0.0, 0.5, 1.0)
    val shape = RoundedCornerShape(InspectorTokens.Corner)
    val roving = rememberRovingFocusState()
    val ring = rememberAccessibleFocusRingColor()
    fun cellName(x: Double, y: Double): String = "${anchorName(y, vertical = true)} ${anchorName(x, vertical = false)}".trim()
    fun selectedIndex(): Int {
        if (originX == null || originY == null) return 4
        val col = stops.indexOfFirst { abs(originX - it) < 0.01 }
        val row = stops.indexOfFirst { abs(originY - it) < 0.01 }
        return if (col < 0 || row < 0) 4 else row * 3 + col
    }
    androidx.compose.foundation.layout.Column(
        modifier = Modifier
            .size(48.dp)
            .clip(shape)
            .border(1.dp, if (editable) colors.borders.normal else colors.borders.disabled, shape)
            .rovingFocusGroup(
                state = roving,
                count = 9,
                name = "Origin",
                columns = 3,
                enabled = editable,
                startIndex = ::selectedIndex,
                itemLabel = { cellName(stops[it % 3], stops[it / 3]) },
            ) { index, _ -> onPick(stops[index % 3], stops[index / 3]) }
            .padding(3.dp)
            .testTag(tag),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        for (y in stops) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (x in stops) {
                    val selected = originX != null && originY != null && abs(originX - x) < 0.01 && abs(originY - y) < 0.01
                    val name = cellName(x, y)
                    val index = stops.indexOf(y) * 3 + stops.indexOf(x)
                    Box(
                        modifier = Modifier
                            .size(13.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .rovingFocusItem(roving, index, ring, cornerRadius = 2.dp)
                            .clickable(enabled = editable) {
                                roving.current = index
                                onPick(x, y)
                            }
                            .semantics {
                                role = Role.RadioButton
                                contentDescription = "Origin $name"
                                stateDescription = if (selected) "Selected" else "Not selected"
                            }
                            .testTag("$tag-${(x * 2).toInt()}-${(y * 2).toInt()}"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .size(if (selected) 7.dp else 4.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        !editable -> colors.text.disabled
                                        selected -> accent
                                        else -> colors.text.info.copy(alpha = 0.7f)
                                    },
                                ),
                        )
                    }
                }
            }
        }
    }
}

private fun anchorName(v: Double, vertical: Boolean): String = when {
    v < 0.25 -> if (vertical) "Top" else "Left"
    v > 0.75 -> if (vertical) "Bottom" else "Right"
    else -> "Center"
}

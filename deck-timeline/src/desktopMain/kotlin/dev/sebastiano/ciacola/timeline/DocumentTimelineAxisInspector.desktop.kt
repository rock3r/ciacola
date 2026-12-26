package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.ui.InspectorRowDefaults
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.ModifiedDot
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Slider
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

// ── Controller edits ─────────────────────────────────────────────────────────────────────────────

/** Sets or resets the target of axis [tag]; the undo label names it by [axisName], never by its OpenType tag (#180). */
internal fun DocumentTimelineController.setChangeAxisTarget(
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
    tag: String,
    axisName: String,
    value: Double?,
    useActiveGesture: Boolean = false,
): Boolean = applyDocumentMutation(
    if (value == null) "Reset ${axisName.lowercase(Locale.US)} target" else "Set ${axisName.lowercase(Locale.US)} target",
    useActiveGesture,
) { doc ->
    DocumentTimelineAxisEdits.setChangeAxisTarget(doc, ref.slideId, ref.nodeId, ref.buildIndex, tag, value)
}

/** Sets or resets effect argument [name]; the undo label uses [label], the name the inspector shows. */
internal fun DocumentTimelineController.setAxisPresetArg(
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
    name: String,
    value: JsonPrimitive?,
    useActiveGesture: Boolean = false,
    label: String = TimelineDisplayNames.humanizeId(name),
): Boolean = applyDocumentMutation(
    if (value == null) "Reset ${label.lowercase(Locale.US)}" else "Set ${label.lowercase(Locale.US)}",
    useActiveGesture,
) { doc ->
    DocumentTimelineAxisEdits.setEffectArg(doc, ref.slideId, ref.nodeId, ref.buildIndex, name, value)
}

// ── UI ───────────────────────────────────────────────────────────────────────────────────────────

/**
 * `Axes` section of the Animate inspector for a build on a text node whose face has variable axes:
 * per-axis targets for a `change` build, or the driven axis and its axis-unit range for `axisWave`
 * and `axisRise`. Shows nothing for static fonts or other builds.
 */
@Composable
internal fun BuildAxesInspectorSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
) {
    // The node without its builds' delays, so a bar drag recomposes nothing here. Only an axis
    // animation reads the document itself.
    val node = rememberInspectedNode(controller, ref.slideId, ref.nodeId) ?: return
    val build = node.builds.getOrNull(ref.buildIndex) ?: return
    val isChange = build is Build.Change
    val effect = DocumentTimelineAxisEdits.effectOf(build)
    if (!isChange && !DocumentTimelineAxisEdits.isAxisPreset(effect)) return
    val doc = controller.store.document
    val themeName = controller.activeThemeName
    val nodeAtBuild = DocumentTimelineAxisEdits.nodeAtBuild(node, ref.buildIndex)
    val (family, italic) = DocumentTimelineAxisEdits.textFace(doc, themeName, nodeAtBuild) ?: return
    val allAxes = remember(family, italic, doc.id, doc.fonts) { controller.fontAxisCatalog.axesFor(family, italic) }
    val axes = FontAxes.editableAxes(allAxes)
    if (axes.isEmpty()) return
    val readOnly = controller.store.isReadOnly

    if (build is Build.Change) {
        val drawn = DocumentTimelineAxisEdits.drawnAxes(doc, themeName, nodeAtBuild)
        InspectorSection(title = "Axis targets", testTag = "ciacola-animate-section-track-axes") {
            for (axis in axes) {
                val lowest = minOf(axis.minValue, axis.maxValue)
                val highest = maxOf(axis.minValue, axis.maxValue)
                AxisSliderRow(
                    axis = axis,
                    label = FontAxes.displayName(axis),
                    // The stage draws a value outside the font's range at the nearest end of it.
                    value = (drawn[axis.tag] ?: axis.defaultValue.toDouble()).coerceIn(lowest.toDouble(), highest.toDouble()),
                    valueRange = lowest..highest,
                    modified = DocumentTimelineAxisEdits.setsAxis(build, axis.tag),
                    enabled = !readOnly,
                    tag = "track-axis-${axis.tag.trimEnd()}",
                    onBegin = { controller.beginGesture("Animate ${FontAxes.displayName(axis)}") },
                    onChange = { v -> controller.setChangeAxisTarget(ref, axis.tag, FontAxes.displayName(axis), v, useActiveGesture = true) },
                    onCommit = { controller.commitActiveGesture() },
                    onReset = { controller.setChangeAxisTarget(ref, axis.tag, FontAxes.displayName(axis), null) },
                )
            }
            Text(
                text = "Set targets interpolate along this animation's curve from the coordinates in effect before it.",
                style = studioCaptionStyle(),
                color = JewelTheme.globalColors.text.normal.copy(alpha = 0.78f),
            )
        }
        return
    }

    val effectId = effect ?: return
    val axisTag = DocumentTimelineAxisEdits.presetAxis(build)
    val driven = axes.firstOrNull { it.tag == axisTag }
    InspectorSection(title = "Axis", testTag = "ciacola-animate-section-track-axis-preset") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Axis", style = studioLabelStyle(), color = JewelTheme.globalColors.text.normal)
            InspectorMenuComboBox(
                labelContent = {
                Text(
                    text = driven?.let { FontAxes.displayName(it) } ?: "$axisTag (not in this font)",
                    style = studioLabelStyle(),
                )
                },
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier.width(160.dp).testTag("ciacola-track-axis-dropdown"),
                content = {
                    for (axis in axes) {
                        selectableItem(
                            selected = axis.tag == axisTag,
                            onClick = { if (!readOnly) controller.setAxisPresetArg(ref, "axis", JsonPrimitive(axis.tag)) },
                        ) { Text(FontAxes.displayName(axis), style = studioLabelStyle()) }
                    }
                },
            )
        }
        if (driven != null) {
            for (name in DocumentTimelineAxisEdits.axisUnitArgs(effectId)) {
                val spec = DocumentTimelineAxisEdits.argSpec(effectId, name)
                val raw = (build as? Build.Enter)?.args?.get(name)
                    ?: (build as? Build.Exit)?.args?.get(name)
                    ?: (build as? Build.Emphasis)?.args?.get(name)
                AxisSliderRow(
                    axis = driven,
                    label = DocumentTimelineAxisEdits.axisUnitArgLabel(name),
                    description = spec?.label,
                    value = DocumentTimelineAxisEdits.numericArg(build, name),
                    valueRange = DocumentTimelineAxisEdits.axisUnitRange(driven),
                    modified = raw != null,
                    enabled = !readOnly,
                    tag = "track-axis-arg-$name",
                    onBegin = { controller.beginGesture("Adjust ${spec?.label ?: DocumentTimelineAxisEdits.axisUnitArgLabel(name).lowercase(Locale.US)}") },
                    onChange = { v ->
                        controller.setAxisPresetArg(ref, name, JsonPrimitive(v), useActiveGesture = true, label = DocumentTimelineAxisEdits.axisUnitArgLabel(name))
                    },
                    onCommit = { controller.commitActiveGesture() },
                    onReset = { controller.setAxisPresetArg(ref, name, null, label = DocumentTimelineAxisEdits.axisUnitArgLabel(name)) },
                )
            }
        }
    }
}

/**
 * The tooltip of a font axis slider: what the axis does ([description], when known) and its range.
 * The OpenType axis tag (`wght`) stays out of it: the row label already names the axis (#180).
 */
internal fun axisSliderTooltip(description: String?, min: String, max: String, default: String): String {
    val range = "From $min to $max, default $default"
    return if (description != null) "$description. $range" else range
}

/** Slider + value readout for one axis quantity, snapped to the axis's display precision, with its range in a tooltip. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AxisSliderRow(
    axis: VariationAxisRange,
    label: String,
    value: Double,
    description: String? = null,
    valueRange: ClosedFloatingPointRange<Float>,
    modified: Boolean,
    enabled: Boolean,
    tag: String,
    onBegin: () -> Unit,
    onChange: (Double) -> Unit,
    onCommit: () -> Unit,
    onReset: () -> Unit,
) {
    val drag = rememberSliderGesture(tag, onBegin, onCommit)
    val span = abs(axis.maxValue - axis.minValue)
    val decimals = when {
        span >= 100f -> 0
        span >= 10f -> 1
        else -> 2
    }
    val scale = 10.0.pow(decimals)
    fun fmt(v: Double): String = String.format(Locale.US, "%.${decimals}f", v)
    Tooltip(
        tooltip = {
            Text(axisSliderTooltip(description, fmt(axis.minValue.toDouble()), fmt(axis.maxValue.toDouble()), fmt(axis.defaultValue.toDouble())))
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().testTag("ciacola-$tag"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ModifiedLabel(label = label, modified = modified, enabled = enabled, tag = "ciacola-$tag", onReset = onReset)
            Slider(
                value = value.toFloat().coerceIn(valueRange.start, valueRange.endInclusive),
                valueRange = valueRange,
                enabled = enabled,
                onValueChange = { raw ->
                    if (!drag.onChange()) return@Slider
                    val snapped = (raw.coerceIn(valueRange.start, valueRange.endInclusive) * scale).roundToLong() / scale
                    if (snapped != value) onChange(snapped)
                },
                onValueChangeFinished = drag::finish,
                modifier = Modifier.weight(1f).endsWithKeyFocus(drag).testTag("ciacola-$tag-slider"),
            )
            Text(
                text = fmt(value),
                style = studioLabelStyle(),
                color = JewelTheme.globalColors.text.normal,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.width(44.dp).testTag("ciacola-$tag-value"),
            )
            if (modified && enabled) {
                CompactTextButton("Reset", onReset, "ciacola-$tag-reset")
            }
        }
    }
}

/**
 * The 88 dp label of an Axis or Tint row: the inspector's [ModifiedDot] when [modified] (click to
 * reset), then the [label]. The dot keeps its column when the value is unset, so labels line up (#201).
 */
@Composable
internal fun ModifiedLabel(label: String, modified: Boolean, enabled: Boolean, tag: String, onReset: () -> Unit) {
    Row(
        modifier = Modifier.width(88.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(InspectorRowDefaults.Gap),
    ) {
        ModifiedDot(modified = modified, label = label, tag = tag, onReset = if (enabled) onReset else null)
        Text(
            text = label,
            style = studioLabelStyle(),
            color = JewelTheme.globalColors.text.normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

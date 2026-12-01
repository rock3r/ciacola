package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.ParamResolver
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.document.SpecimenDeclaration
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.inspector.design.FlatCollapsibleSection
import dev.sebastiano.ciacola.inspector.design.InspectorSegmented
import dev.sebastiano.ciacola.inspector.design.InspectorTokens
import dev.sebastiano.ciacola.inspector.design.humanizeTokenKey
import dev.sebastiano.ciacola.inspector.design.inspectorBodyStyle
import dev.sebastiano.ciacola.inspector.design.inspectorSecondaryTextColor
import dev.sebastiano.ciacola.inspector.design.toHexString
import dev.sebastiano.ciacola.inspector.document.DOCUMENT_TYPOGRAPHY_ROLES
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import dev.sebastiano.ciacola.theme.DeckThemes
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Checkbox
import org.jetbrains.jewel.ui.component.Dropdown
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextArea
import org.jetbrains.jewel.ui.component.TextField

/** Text alignment values written to `text.align`, with their readable labels and glyphs. */
internal enum class TextAlignOption(val value: String, val label: String, val glyph: InspectorGlyph) {
    Left("start", "Align left", InspectorGlyph.TextLeft),
    Center("center", "Align center", InspectorGlyph.TextCenter),
    Right("end", "Align right", InspectorGlyph.TextRight),
}

/** Labelled 24dp row: 72dp caption column + flexible control. */
@Composable
internal fun InspectorLabeledRow(label: String, content: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        ModifiedDot(modified = false, label = label, tag = "", onReset = null)
        Text(label, style = inspectorBodyStyle(), color = inspectorSecondaryTextColor(), modifier = Modifier.width(72.dp), maxLines = 1)
        Row(Modifier.weight(1f)) { content() }
    }
}

private fun textProperty(
    label: String,
    tag: String,
    field: String,
    step: Double,
    decimals: Int,
    emptyPlaceholder: String? = null,
    read: (EditTarget) -> Double?,
) = GridProperty(
    label = label,
    tag = tag,
    undoLabel = "Edit $label",
    keyPath = listOf("text", field),
    labelWidth = 72.dp,
    step = step,
    format = { formatCompactNumber(it, decimals) },
    emptyPlaceholder = emptyPlaceholder,
    read = { _, t -> read(t) },
    write = { v -> buildJsonObject { put("text", buildJsonObject { put(field, (v * 10).roundToInt() / 10.0) }) } },
)

/** `true` when 2+ selected text nodes carry different copy (the Text field then reads `Mixed`). */
internal fun isMixedText(values: List<String?>): Boolean = values.size > 1 && values.distinct().size > 1

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DocumentTextSection(
    controller: DocumentElementInspectorController,
    node: NodeSpec,
    targets: List<EditTarget> = controller.editTargets(),
) {
    val textPayload = node.text ?: return
    val textTargets = targets.filter { it.resolved.text != null }
    // Not keyed on the node: a Layers click changes the selection without moving focus out of the field.
    var isFocused by remember { mutableStateOf(false) }
    // Multi-selection with differing copy: show a read-only `Mixed` placeholder. A live edit types
    // into every selected text node, so it never turns its own selection mixed mid-edit.
    val mixedText = !(isFocused && controller.isLiveTextEditOpen) &&
        isMixedText(textTargets.map { it.resolved.text?.value?.plainText })
    val currentText = if (mixedText) "" else textPayload.value.plainText
    val textFieldState = rememberTextFieldState(initialText = currentText)
    val beat = controller.activeBeat
    val themeSpec = DocumentThemeResolver.resolveThemeSpec(controller.store.document)
    val deckTheme = remember(controller.store.document.themes, controller.store.document.defaultTheme) {
        resolveDeckTheme(controller.store.document)
    }
    val metrics = resolveTextMetrics(textPayload, deckTheme, themeSpec.typography)

    // Typing edits live: the first change opens one gesture, each later one replaces its text, and
    // blur or Ctrl/Cmd+Enter commits it while Esc cancels it. The text at focus is what Esc restores.
    // The controller also commits it when the selection, slide or beat changes, or another gesture
    // or undo starts, so it always lands on the node it was typed into.
    var textAtFocus by remember { mutableStateOf<String?>(null) }
    fun applyLiveEdit() {
        val original = textAtFocus ?: return
        val typed = textFieldState.text.toString()
        if (mixedText || (!controller.isLiveTextEditOpen && typed == original)) return
        controller.applyWholeTextReplacement(typed, live = true, nodeIds = textTargets.map { it.id })
    }
    // The collector outlives recompositions, so it calls the latest closure (current targets).
    val applyLatestLiveEdit by rememberUpdatedState({ applyLiveEdit() })
    LaunchedEffect(textFieldState) {
        snapshotFlow { textFieldState.text.toString() }.collect { applyLatestLiveEdit() }
    }
    // The one invariant: unless its own live edit is open, the field mirrors the document, focused
    // or not (undo, redo, stage edits, reloads, a new selection), and that text is what Esc restores.
    LaunchedEffect(node.id, beat, currentText, mixedText, controller.isLiveTextEditOpen) {
        if (controller.isLiveTextEditOpen) return@LaunchedEffect
        if (textFieldState.text.toString() != currentText) textFieldState.setTextAndPlaceCursorAtEnd(currentText)
        if (isFocused) textAtFocus = currentText
    }
    // A deck that turns read-only cannot take the edit, so drop it rather than leave it pending.
    val readOnly = controller.store.isReadOnly
    LaunchedEffect(readOnly) { if (readOnly) controller.cancelLiveTextEdit() }
    fun commitLiveEdit() {
        // Catch up on a keystroke the collector has not applied yet, then commit.
        applyLiveEdit()
        controller.commitLiveTextEdit()
        textAtFocus = textFieldState.text.toString()
    }
    fun cancelLiveEdit() {
        val original = textAtFocus ?: return
        controller.cancelLiveTextEdit()
        textFieldState.setTextAndPlaceCursorAtEnd(original)
    }

    fun modified(field: String) = textTargets.any { t ->
        if (beat > 0) isKeyPatchedAtBeat(t.base, beat, listOf("text", field)) else false
    }

    FlatCollapsibleSection(
        title = "Text",
        testTag = "ciacola-doc-inspector-text-section",
        headerTrailing = {
            IconActionButton(
                enabled = LocalInspectorEnabled.current,
                key = AllIconsKeys.Actions.Edit,
                contentDescription = "Edit on stage",
                onClick = { controller.startInlineTextEdit(node.id) },
                modifier = Modifier.testTag("ciacola-doc-text-inline-edit-button"),
                tooltip = { Text("Edit on stage") },
            )
        },
    ) {
        // Collapsing the section, switching inspector tabs or closing the inspector commits the edit.
        DisposableEffect(controller) { onDispose { controller.commitLiveTextEdit() } }
        TextArea(
            enabled = LocalInspectorEnabled.current,
            state = textFieldState,
            lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 6),
            readOnly = mixedText || readOnly,
            placeholder = if (mixedText) {
                { Text("Mixed", style = inspectorBodyStyle(), modifier = Modifier.testTag("ciacola-doc-text-mixed")) }
            } else {
                null
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp, max = 120.dp)
                .onFocusChanged { state ->
                    val wasFocused = isFocused
                    isFocused = state.hasFocus
                    controller.textInputHasFocus = state.hasFocus
                    if (!wasFocused && state.hasFocus) textAtFocus = textFieldState.text.toString()
                    if (wasFocused && !state.hasFocus) {
                        commitLiveEdit()
                        textAtFocus = null
                    }
                }
                .onPreviewKeyEvent { ev ->
                    when {
                        // Esc cancels the edit and stays in the field, so the selection is kept.
                        ev.key == Key.Escape -> {
                            if (ev.type == KeyEventType.KeyDown) cancelLiveEdit()
                            true
                        }
                        // Ctrl/Cmd+Enter commits; plain Enter still inserts a newline.
                        (ev.key == Key.Enter || ev.key == Key.NumPadEnter) && (ev.isCtrlPressed || ev.isMetaPressed) -> {
                            if (ev.type == KeyEventType.KeyDown) commitLiveEdit()
                            true
                        }
                        else -> false
                    }
                }
                .trackAuthoringTextInputFocus()
                .testTag("ciacola-doc-text-value-input"),
        )

        InspectorLabeledRow("Style") {
            Dropdown(
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight).testTag("ciacola-doc-text-style-dropdown"),
                menuContent = {
                    for (role in DOCUMENT_TYPOGRAPHY_ROLES) {
                        selectableItem(
                            selected = textPayload.style == role,
                            onClick = { controller.setTextProperty("style", JsonPrimitive(role)) },
                        ) { Text(humanizeTokenKey(role), style = inspectorBodyStyle()) }
                    }
                },
            ) { Text(humanizeTokenKey(textPayload.style ?: "body"), style = inspectorBodyStyle()) }
        }

        // The deck's own fonts (the renderer resolves only these), plus the node's font if it is not one of them.
        val deckFonts = controller.store.document.fonts
        val fontOptions = remember(deckFonts, textPayload.font) {
            buildList {
                addAll(deckFonts.map { it.family }.distinct())
                textPayload.font?.let { if (it !in this) add(it) }
            }
        }
        InspectorLabeledRow("Font") {
            Dropdown(
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight).testTag("ciacola-doc-text-font-dropdown"),
                menuContent = {
                    selectableItem(
                        selected = textPayload.font == null,
                        onClick = { controller.setTextProperty("font", JsonNull) },
                    ) { Text(THEME_DEFAULT_FONT, style = inspectorBodyStyle()) }
                    if (fontOptions.isNotEmpty()) separator()
                    for (fontName in fontOptions) {
                        selectableItem(
                            selected = textPayload.font == fontName,
                            onClick = { controller.setTextProperty("font", JsonPrimitive(fontName)) },
                        ) { Text(fontName, style = inspectorBodyStyle()) }
                    }
                },
            ) { Text(textPayload.font ?: THEME_DEFAULT_FONT, style = inspectorBodyStyle()) }
        }

        val roleStyle = textPayload.style?.let { themeSpec.typography[it] }
        val axisFamily = textPayload.font ?: roleStyle?.font
        val axisItalic = textPayload.italic ?: roleStyle?.italic ?: false
        val nodeAxes = remember(axisFamily, axisItalic, controller.store.document.fonts) {
            controller.fontAxisCatalog.axesFor(axisFamily, axisItalic)
        }
        // When every selected node's face has a variable `wght` axis, the Weight axis slider below
        // replaces the picker, so the two never show different weights. A selection that includes a
        // static face keeps the picker, since the axis would not reach that node.
        val everyFaceHasWght = textTargets.all { t ->
            val text = t.resolved.text ?: return@all false
            val role = text.style?.let { themeSpec.typography[it] }
            FontAxes.editableAxes(
                controller.fontAxisCatalog.axesFor(text.font ?: role?.font, text.italic ?: role?.italic ?: false),
            ).any { it.tag == "wght" }
        }
        if (!everyFaceHasWght) {
            val weights = remember { listOf(300, 400, 500, 600, 700, 800, 900) }
            InspectorLabeledRow("Weight") {
                Dropdown(
                    enabled = LocalInspectorEnabled.current,
                    modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight).testTag("ciacola-doc-text-weight-dropdown"),
                    menuContent = {
                        for (w in weights) {
                            selectableItem(
                                selected = metrics.weight == w,
                                onClick = { controller.setTextProperty("weight", JsonPrimitive(w)) },
                            ) { Text("$w", style = inspectorBodyStyle()) }
                        }
                    },
                ) { Text("${metrics.weight}", style = inspectorBodyStyle()) }
            }
        }

        val sizeProperty = remember(themeSpec, deckTheme) {
            textProperty("Size", "ciacola-doc-text-size", "size", step = 1.0, decimals = 1) { t ->
                t.resolved.text?.let { resolveTextMetrics(it, deckTheme, themeSpec.typography).size }
            }
        }
        GridPropertyField(controller, sizeProperty, textTargets, Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val lineHeight = remember(themeSpec, deckTheme) {
                // `null` is the font's natural line height, shown as Auto.
                textProperty("Line height", "ciacola-doc-text-line-height", "lineHeight", step = 1.0, decimals = 1, emptyPlaceholder = "Auto") { t ->
                    t.resolved.text?.let { resolveTextMetrics(it, deckTheme, themeSpec.typography).lineHeight }
                }
            }
            GridPropertyField(controller, lineHeight, textTargets, Modifier.fillMaxWidth())
        }
        val tracking = remember {
            textProperty("Tracking", "ciacola-doc-text-tracking", "tracking", step = 0.1, decimals = 1) { t ->
                t.resolved.text?.let { it.tracking ?: 0.0 }
            }
        }
        GridPropertyField(controller, tracking, textTargets, Modifier.fillMaxWidth())

        InspectorColorRow(
            label = "Color",
            currentValue = textPayload.color ?: "foreground",
            controller = controller,
            tagPrefix = "doc-text-color",
            modified = modified("color") || (beat == 0 && textPayload.color != null),
            onChanged = { value, inGesture ->
                if (value == null) {
                    controller.resetPropertyAtCurrentBeat("Reset text color", listOf("text", "color"))
                } else {
                    controller.setTextProperty("color", JsonPrimitive(value), useActiveGesture = inGesture)
                }
            },
            onReset = { controller.resetPropertyAtCurrentBeat("Reset text color", listOf("text", "color")) },
        )

        Row(
            modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val currentAlign = TextAlignOption.entries.firstOrNull { it.value == (textPayload.align ?: "start") } ?: TextAlignOption.Left
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for (option in TextAlignOption.entries) {
                    ToolbarGlyphButton(
                        glyph = option.glyph,
                        tooltip = option.label,
                        tag = "ciacola-doc-text-align-${option.value}",
                        enabled = !controller.store.isReadOnly,
                        selected = option == currentAlign,
                        isToggle = true,
                        onClick = { controller.setTextProperty("align", JsonPrimitive(option.value)) },
                    )
                }
            }
            Row(
                modifier = Modifier.testTag("ciacola-doc-text-italic"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Checkbox(
                    enabled = LocalInspectorEnabled.current,
                    checked = textPayload.italic == true,
                    onCheckedChange = { controller.setTextProperty("italic", JsonPrimitive(it)) },
                    modifier = Modifier.semantics { contentDescription = "Italic" },
                )
                Text("Italic", style = inspectorBodyStyle())
            }
        }

        // Variable font axes: one slider per `fvar` axis of the node's face (none for static fonts).
        // At a build beat the sliders author the beat's change patch, which animates along its curve.
        val weightInEffect = (textPayload.weight ?: roleStyle?.weight ?: DeckThemes.defaultRoleWeight(textPayload.style))?.toDouble()
        val axisValues = buildMap {
            if (weightInEffect != null) put("wght", weightInEffect)
            putAll(roleStyle?.axes.orEmpty())
            putAll(textPayload.axes)
        }
        val modifiedAxes = nodeAxes.mapNotNullTo(HashSet()) { axis ->
            axis.tag.takeIf { tag ->
                textTargets.any { t ->
                    if (beat > 0) {
                        isKeyPatchedAtBeat(t.base, beat, listOf("text", "axes", tag))
                    } else {
                        t.base.text?.axes?.containsKey(tag) == true
                    }
                }
            }
        }
        FontAxisSliders(
            axes = nodeAxes,
            values = axisValues,
            modifiedTags = modifiedAxes,
            tagPrefix = "doc-text",
            onGestureStart = { _, label -> controller.beginGesture("Adjust text $label") },
            onChange = { tag, value ->
                controller.setTextProperty("axes", buildJsonObject { put(tag, value) }, useActiveGesture = true)
            },
            onGestureEnd = { controller.commitGesture() },
            onReset = { tag -> controller.resetPropertyAtCurrentBeat("Reset text axis $tag", listOf("text", "axes", tag)) },
        )

        Text("Morph by", style = inspectorBodyStyle(), color = inspectorSecondaryTextColor())
        val currentGranularity = TextMorphGranularity.entries.firstOrNull { it.morphBy == textPayload.morph?.by }
            ?: TextMorphGranularity.Whole
        InspectorSegmented(
            options = listOf(
                TextMorphGranularity.Whole,
                TextMorphGranularity.Paragraph,
                TextMorphGranularity.Word,
                TextMorphGranularity.Character,
            ),
            selected = currentGranularity,
            label = { it.label },
            testTag = { "ciacola-doc-text-morph-${it.name.lowercase()}" },
            onSelect = { controller.setTextMorphGranularity(it) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun DocumentFillStrokeSurfaceSection(
    controller: DocumentElementInspectorController,
    node: NodeSpec,
) {
    val kind = node.kind ?: return
    val shape = node.shape
    val surface = node.text?.surface ?: node.code?.surface ?: node.stack?.surface ?: node.row?.surface ?: node.column?.surface
    val supportsSurface = kind in setOf(NodeKind.Text, NodeKind.Code, NodeKind.Stack, NodeKind.Row, NodeKind.Column)
    if (shape == null && !supportsSurface) return
    val beat = controller.activeBeat
    val base = controller.selectedBaseNode()
    fun patched(vararg path: String) = base != null && beat > 0 && isKeyPatchedAtBeat(base, beat, path.toList())

    FlatCollapsibleSection(
        title = if (shape != null) "Fill & Stroke" else "Surface",
        testTag = "ciacola-doc-inspector-surface-section",
    ) {
        if (shape != null) {
            InspectorColorRow(
                label = "Fill",
                currentValue = (shape.fill as? Fill.Solid)?.color,
                controller = controller,
                tagPrefix = "doc-shape-fill",
                modified = patched("shape", "fill"),
                onChanged = { v, inGesture -> controller.setShapeFill(v, useActiveGesture = inGesture) },
                onReset = { controller.resetPropertyAtCurrentBeat("Reset fill", listOf("shape", "fill")) },
            )
            val stroke = shape.stroke
            InspectorColorRow(
                label = "Stroke",
                currentValue = stroke?.color,
                controller = controller,
                tagPrefix = "doc-shape-stroke",
                modified = patched("shape", "stroke"),
                onChanged = { c, inGesture ->
                    controller.setShapeStroke(c?.let { StrokeSpec(color = it, width = stroke?.width ?: 2.0) }, useActiveGesture = inGesture)
                },
                onReset = { controller.resetPropertyAtCurrentBeat("Reset stroke", listOf("shape", "stroke")) },
            )
            if (stroke != null) {
                val widthProperty = remember(stroke.color) {
                    GridProperty(
                        label = "Stroke width",
                        tag = "ciacola-doc-shape-stroke-width",
                        undoLabel = "Edit stroke width",
                        keyPath = listOf("shape", "stroke"),
                        labelWidth = 72.dp,
                        step = 0.5,
                        read = { _, t -> t.resolved.shape?.stroke?.width },
                        write = { v ->
                            buildJsonObject {
                                put("shape", buildJsonObject {
                                    put("stroke", buildJsonObject { put("color", stroke.color); put("width", v.coerceAtLeast(0.0)) })
                                })
                            }
                        },
                    )
                }
                GridPropertyField(controller, widthProperty, controller.editTargets().filter { it.resolved.shape != null })
            }
        } else {
            InspectorColorRow(
                label = "Fill",
                currentValue = (surface?.fill as? Fill.Solid)?.color,
                controller = controller,
                tagPrefix = "doc-surface-fill",
                modified = patched(kind.payloadKey, "surface", "fill"),
                onChanged = { v, inGesture -> controller.setSurfaceFill(kind, v, useActiveGesture = inGesture) },
                onReset = { controller.resetPropertyAtCurrentBeat("Reset surface fill", listOf(kind.payloadKey, "surface", "fill")) },
            )
            CompactSliderRow(
                label = "Radius",
                value = (surface?.cornerRadius ?: 0.0).toFloat(),
                valueRange = 0f..64f,
                valueText = formatCompactNumber(surface?.cornerRadius ?: 0.0, 0),
                tagPrefix = "doc-surface-radius",
                modified = patched(kind.payloadKey, "surface", "cornerRadius") || (beat == 0 && surface?.cornerRadius != null),
                onReset = { controller.resetPropertyAtCurrentBeat("Reset corner radius", listOf(kind.payloadKey, "surface", "cornerRadius")) },
                onGestureStart = { controller.beginGesture("Adjust corner radius") },
                onChange = { v -> controller.setSurfaceCornerRadius(kind, v.roundToInt().toDouble(), useActiveGesture = true) },
                onGestureEnd = { controller.commitGesture() },
            )
            val paddingProperty = remember(kind) {
                GridProperty(
                    label = "Padding",
                    tag = "ciacola-doc-surface-padding",
                    undoLabel = "Edit padding",
                    keyPath = listOf(kind.payloadKey, "surface", "padding"),
                    labelWidth = 72.dp,
                    read = { _, t ->
                        val r = t.resolved
                        (r.text?.surface ?: r.code?.surface ?: r.stack?.surface ?: r.row?.surface ?: r.column?.surface)?.padding?.left ?: 0.0
                    },
                    write = { v ->
                        buildJsonObject {
                            put(kind.payloadKey, buildJsonObject { put("surface", buildJsonObject { put("padding", v.coerceAtLeast(0.0).roundToInt().toDouble()) }) })
                        }
                    },
                )
            }
            GridPropertyField(controller, paddingProperty, controller.editTargets().filter { it.resolved.kind == kind })
        }
    }
}

/**
 * Declared specimen **Parameters**: shader uniforms and other declared parameters share one
 * flat section. Float/int parameters use a compact slider row; every parameter shows a modified
 * dot (click to reset).
 */
@Composable
internal fun DocumentSpecimenParamsSection(
    controller: DocumentElementInspectorController,
    node: NodeSpec,
    declaration: SpecimenDeclaration,
) {
    if (declaration.params.isEmpty()) return
    val paramsMap = node.specimen?.params.orEmpty()
    val base = controller.selectedBaseNode()
    val beat = controller.activeBeat
    fun isModified(name: String): Boolean = when {
        base == null -> false
        beat > 0 -> isKeyPatchedAtBeat(base, beat, listOf("specimen", "params", name))
        else -> base.specimen?.params?.containsKey(name) == true
    }
    val ordered = declaration.params.sortedBy { if (it is ParamSpec.FloatParam && it.isUniform) 0 else 1 }

    FlatCollapsibleSection(
        title = "Parameters · ${declaration.label}",
        testTag = "ciacola-doc-specimen-params-section",
    ) {
        for (spec in ordered) {
            when (spec) {
                is ParamSpec.FloatParam -> {
                    val resolved = ParamResolver.resolve(spec, paramsMap[spec.name]).value
                    DocumentSliderControl(
                        label = spec.label,
                        value = resolved,
                        valueRange = spec.range,
                        valueLabel = formatSteppedFloatLabel(resolved, spec.step),
                        tagPrefix = "specimen-param-${spec.name}",
                        controller = controller,
                        step = spec.step,
                        formatValue = { formatSteppedFloatLabel(it, spec.step) },
                        onChanged = { v, inTx -> controller.setSpecimenFloatParam(spec, v, useActiveGesture = inTx) },
                        onReset = { controller.resetSpecimenParam(spec.name) },
                        onApplyAll = null,
                        modified = isModified(spec.name),
                    )
                }
                is ParamSpec.IntParam -> {
                    val resolved = ParamResolver.resolve(spec, paramsMap[spec.name]).value
                    DocumentSliderControl(
                        label = spec.label,
                        value = resolved.toFloat(),
                        valueRange = spec.range.first.toFloat()..spec.range.last.toFloat(),
                        valueLabel = "$resolved",
                        tagPrefix = "specimen-param-${spec.name}",
                        controller = controller,
                        step = spec.step.coerceAtLeast(1).toFloat(),
                        formatValue = { "${it.roundToInt()}" },
                        onChanged = { v, inTx -> controller.setSpecimenIntParam(spec, v.roundToInt(), useActiveGesture = inTx) },
                        onReset = { controller.resetSpecimenParam(spec.name) },
                        onApplyAll = null,
                        modified = isModified(spec.name),
                    )
                }
                is ParamSpec.BooleanParam -> {
                    val resolved = ParamResolver.resolve(spec, paramsMap[spec.name]).value
                    Row(
                        modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        ModifiedDot(isModified(spec.name), spec.label, "ciacola-specimen-param-${spec.name}") { controller.resetSpecimenParam(spec.name) }
                        Checkbox(
                            enabled = LocalInspectorEnabled.current,
                            checked = resolved,
                            onCheckedChange = { controller.setSpecimenBooleanParam(spec, it) },
                            modifier = Modifier
                                .semantics { contentDescription = spec.label }
                                .testTag("ciacola-specimen-param-${spec.name}"),
                        )
                        Text(spec.label, style = inspectorBodyStyle())
                    }
                }
                is ParamSpec.ColorParam -> {
                    val resolvedColor = ParamResolver.resolve(spec, paramsMap[spec.name]).value
                    val currentStr = (paramsMap[spec.name] as? JsonPrimitive)?.content ?: resolvedColor.toHexString()
                    InspectorColorRow(
                        label = spec.label,
                        currentValue = currentStr,
                        controller = controller,
                        tagPrefix = "specimen-param-${spec.name}",
                        modified = isModified(spec.name),
                        allowClear = false,
                        onChanged = { v, inGesture -> if (v != null) controller.setSpecimenColorParam(spec, v, useActiveGesture = inGesture) },
                        onReset = { controller.resetSpecimenParam(spec.name) },
                    )
                }
                is ParamSpec.ChoiceParam -> {
                    val resolved = ParamResolver.resolve(spec, paramsMap[spec.name]).value
                    Row(
                        modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        ModifiedDot(isModified(spec.name), spec.label, "ciacola-specimen-param-${spec.name}") { controller.resetSpecimenParam(spec.name) }
                        Text(spec.label, style = inspectorBodyStyle(), color = inspectorSecondaryTextColor(), modifier = Modifier.width(72.dp))
                        Dropdown(
                            enabled = LocalInspectorEnabled.current,
                            modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-specimen-param-${spec.name}"),
                            menuContent = {
                                for (choice in spec.choices) {
                                    selectableItem(
                                        selected = resolved == choice,
                                        onClick = { controller.setSpecimenChoiceParam(spec, choice) },
                                    ) { Text(humanizeTokenKey(choice), style = inspectorBodyStyle()) }
                                }
                            },
                        ) { Text(humanizeTokenKey(resolved), style = inspectorBodyStyle()) }
                    }
                }
                is ParamSpec.StringParam -> {
                    val resolved = ParamResolver.resolve(spec, paramsMap[spec.name]).value
                    val tfState = rememberTextFieldState(initialText = resolved)
                    LaunchedEffect(node.id, beat, resolved) {
                        if (tfState.text.toString() != resolved) tfState.setTextAndPlaceCursorAtEnd(resolved)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        ModifiedDot(isModified(spec.name), spec.label, "ciacola-specimen-param-${spec.name}") { controller.resetSpecimenParam(spec.name) }
                        Text(spec.label, style = inspectorBodyStyle(), color = inspectorSecondaryTextColor(), modifier = Modifier.width(72.dp))
                        TextField(
                            enabled = LocalInspectorEnabled.current,
                            state = tfState,
                            modifier = Modifier
                                .weight(1f)
                                .onFocusChanged { st ->
                                    controller.textInputHasFocus = st.isFocused
                                    if (!st.isFocused) {
                                        val v = tfState.text.toString()
                                        if (v != resolved) controller.setSpecimenStringParam(spec, v)
                                    }
                                }
                                .trackAuthoringTextInputFocus()
                                .testTag("ciacola-specimen-param-${spec.name}"),
                        )
                    }
                }
            }
        }
    }
}

internal fun snapSliderValue(
    raw: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    step: Float?,
): Float {
    val clamped = raw.coerceIn(valueRange.start, valueRange.endInclusive)
    if (step == null || step <= 0f) return clamped
    val steps = ((clamped - valueRange.start) / step).roundToInt()
    return (valueRange.start + steps * step).coerceIn(valueRange.start, valueRange.endInclusive)
}

internal fun formatSteppedFloatLabel(value: Float, step: Float?): String {
    if (step != null && step >= 1f && step % 1f == 0f) {
        return "%.0f".format(java.util.Locale.US, value)
    }
    return "%.2f".format(java.util.Locale.US, value)
}

/**
 * Compact 24dp slider row (label · slider · readout) backed by one coalesced gesture transaction.
 * The legacy per-row `All` button is gone ([onApplyAll] is ignored; the section-level
 * `This build | All builds` toggle owns that) and `Reset` is the modified dot.
 */
@Composable
internal fun DocumentSliderControl(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueLabel: String,
    tagPrefix: String,
    controller: DocumentElementInspectorController,
    onChanged: (value: Float, inGesture: Boolean) -> Unit,
    onReset: (() -> Unit)?,
    @Suppress("UNUSED_PARAMETER") onApplyAll: (() -> Unit)?,
    step: Float? = null,
    formatValue: ((Float) -> String)? = null,
    modified: Boolean = false,
) {
    val clampedExternal = snapSliderValue(value, valueRange, step)
    var dragging by remember(tagPrefix) { mutableStateOf(false) }
    var dragValue by remember(tagPrefix) { mutableStateOf(clampedExternal) }
    var lastEmitted by remember(tagPrefix) { mutableStateOf(clampedExternal) }
    val shown = if (dragging && formatValue != null) formatValue(dragValue) else valueLabel
    CompactSliderRow(
        label = label,
        value = clampedExternal,
        valueRange = valueRange,
        valueText = shown,
        tagPrefix = tagPrefix,
        modified = modified,
        onReset = onReset,
        onGestureStart = {
            dragging = true
            lastEmitted = clampedExternal
            controller.beginGesture("Adjust $label")
        },
        onChange = { raw ->
            val snapped = snapSliderValue(raw, valueRange, step)
            dragValue = snapped
            if (snapped != lastEmitted) {
                lastEmitted = snapped
                onChanged(snapped, true)
            }
        },
        onGestureEnd = {
            dragging = false
            controller.commitGesture()
        },
    )
}

private const val THEME_DEFAULT_FONT = "Theme default"

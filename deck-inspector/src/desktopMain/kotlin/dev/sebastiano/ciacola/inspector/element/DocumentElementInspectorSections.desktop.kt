@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rovingFocusItem
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorRow
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.FontFamilySource
import dev.sebastiano.ciacola.inspector.design.BROWSE_GOOGLE_FONTS_LABEL
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.SpecimenDeclaration
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.effectiveStroke
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.inspector.design.humanizeTokenKey
import dev.sebastiano.ciacola.inspector.document.DOCUMENT_TYPOGRAPHY_ROLES
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorNumberFormat
import dev.sebastiano.ciacola.ui.InspectorRowDefaults
import dev.sebastiano.ciacola.ui.wholeDigitsFor
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.ModifiedDot
import dev.sebastiano.ciacola.ui.fontFamilyItems
import dev.sebastiano.ciacola.ui.ParamRowEditor
import dev.sebastiano.ciacola.ui.ParamSpecRows
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.shortcut.saveEditShortcut
import dev.sebastiano.ciacola.ui.multiLineTextFieldTabKeys
import dev.sebastiano.ciacola.ui.RegisterPendingTextEdit
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import dev.sebastiano.ciacola.ui.LineFeedsOnly
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextArea
import org.jetbrains.jewel.ui.component.TriStateCheckboxRow
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.foundation.shortcut.shortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioActions

/** Text alignment values written to `text.align`, with their readable labels and icons. */
internal enum class TextAlignOption(val value: String, val label: String, val icon: IconKey) {
    Left("start", "Align left", InspectorIcons.TextAlignLeft),
    Center("center", "Align center", InspectorIcons.TextAlignCenter),
    Right("end", "Align right", InspectorIcons.TextAlignRight),
}

/** The button for [align], read as the renderer reads it. `null` for justified text, which has no button. */
private fun shownAlign(align: String?): TextAlignOption? = when (align?.lowercase()) {
    "center" -> TextAlignOption.Center
    "end", "right" -> TextAlignOption.Right
    "justify" -> null
    else -> TextAlignOption.Left
}

/** The surface of a text, code or container element. */
internal fun surfaceOf(node: NodeSpec): SurfaceSpec? =
    node.text?.surface ?: node.code?.surface ?: node.stack?.surface ?: node.row?.surface ?: node.column?.surface

/**
 * The Design pane's labelled 24dp row: [InspectorRow] with the modified dot before the label, so its
 * control starts in the same column as every number field's box.
 */
@Composable
internal fun InspectorLabeledRow(
    label: String,
    modifier: Modifier = Modifier,
    modified: Boolean = false,
    dotTag: String = "",
    onReset: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    InspectorRow(
        label = label,
        modifier = modifier.height(InspectorTokens.RowHeight),
        labelStyle = inspectorBodyStyle(),
        leading = { ModifiedDot(modified = modified, label = label, tag = dotTag, onReset = onReset) },
        content = content,
    )
}

private fun textProperty(
    label: String,
    tag: String,
    field: String,
    step: Double,
    emptyPlaceholder: String? = null,
    range: ClosedFloatingPointRange<Double> = -1e6..1e6,
    writeFor: ((DocumentElementInspectorController, Double, EditTarget) -> JsonObject)? = null,
    read: (EditTarget) -> Double?,
) = GridProperty(
    label = label,
    tag = tag,
    undoLabel = "Edit $label",
    keyPath = listOf("text", field),
    labelWidth = 72.dp,
    step = step,
    // Size, line height and tracking are stage lengths, like the frame (#504).
    format = InspectorNumberFormat.Length,
    range = range,
    emptyPlaceholder = emptyPlaceholder,
    read = { _, t -> read(t) },
    write = { v -> textPatch(field, (v * 10).roundToInt() / 10.0) },
    writeFor = writeFor,
)

private fun textPatch(field: String, value: Double): JsonObject =
    buildJsonObject { put("text", buildJsonObject { put(field, value) }) }

/** A stored line height under this is a multiplier of the text size, not a length (see [resolveTextMetrics]). */
internal const val MIN_LINE_HEIGHT_LENGTH = 6.0

/**
 * Saves the line height [length]. A multiplier on small text can give a length under the minimum of the
 * field, and a step can leave it there. Saved as a length it would be read as a multiplier, so it stays one.
 */
private fun lineHeightPatch(length: Double, size: Double): JsonObject {
    val rounded = (length * 10).roundToInt() / 10.0
    if (rounded >= MIN_LINE_HEIGHT_LENGTH) return textPatch("lineHeight", rounded)
    // Text of size 0 has no multiplier that gives this length.
    val multiplier = if (size > 0.0) (length / size * 1e4).roundToInt() / 1e4 else MIN_LINE_HEIGHT_LENGTH
    return textPatch("lineHeight", minOf(multiplier, MIN_LINE_HEIGHT_LENGTH))
}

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
    // While the stage editor owns the text session, this field mirrors its live text read-only and never writes.
    // Read fresh on each call: the field's callbacks outlive the composition that created them.
    fun stageOwnsText() = controller.inlineEditingNodeId != null
    fun inspectorEditOpen() = controller.liveTextOwner == LiveTextOwner.Inspector && controller.isLiveTextEditOpen
    // Multi-selection with differing copy: show a read-only `Mixed` placeholder. A live edit types
    // into every selected text node, so it never turns its own selection mixed mid-edit.
    val mixedText = !(isFocused && inspectorEditOpen()) &&
        isMixedText(textTargets.map { it.resolved.text?.value?.plainText })
    val currentText = if (mixedText) "" else textPayload.value.plainText
    val textFieldState = rememberTextFieldState(initialText = currentText)
    val beat = controller.activeBeat
    val themeName = controller.stageThemeName()
    val themeSpec = DocumentThemeResolver.resolveThemeSpec(controller.store.document, themeName)
    val deckTheme = remember(controller.store.document.themes, controller.store.document.defaultTheme, themeName) {
        resolveDeckTheme(controller.store.document, themeName)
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
        if (stageOwnsText() || mixedText || (!inspectorEditOpen() && typed == original)) return
        controller.applyWholeTextReplacement(typed, live = true, nodeIds = textTargets.map { it.id })
    }
    // The collector outlives recompositions, so it calls the latest closure (current targets).
    val applyLatestLiveEdit by rememberUpdatedState({ applyLiveEdit() })
    LaunchedEffect(textFieldState) {
        snapshotFlow { textFieldState.text.toString() }.collect { applyLatestLiveEdit() }
    }
    // The one invariant: unless its own live edit is open, the field mirrors the document, focused
    // or not (undo, redo, stage edits, reloads, a new selection), and that text is what Esc restores.
    LaunchedEffect(node.id, beat, currentText, mixedText, inspectorEditOpen()) {
        if (inspectorEditOpen()) return@LaunchedEffect
        if (textFieldState.text.toString() != currentText) textFieldState.setTextAndPlaceCursorAtEnd(currentText)
        if (isFocused) textAtFocus = currentText
    }
    // The field stays when the selection moves, but its undo history belongs to the text it was typed
    // in: undo in the field must not write another element's text into this one.
    LaunchedEffect(controller.activeSlideId, textTargets.map { it.id }, beat) { textFieldState.undoState.clearHistory() }
    // A deck that turns read-only cannot take the edit, so drop it rather than leave it pending.
    val readOnly = controller.store.isReadOnly
    LaunchedEffect(readOnly) { if (readOnly && !stageOwnsText()) controller.cancelLiveTextEdit() }
    fun commitLiveEdit() {
        // Catch up on a keystroke the collector has not applied yet, then commit.
        applyLiveEdit()
        controller.commitLiveTextEdit()
        textAtFocus = textFieldState.text.toString()
    }
    fun cancelLiveEdit() {
        val original = textAtFocus ?: return
        if (!stageOwnsText()) controller.cancelLiveTextEdit() // Never the stage editor's preview.
        textFieldState.setTextAndPlaceCursorAtEnd(original)
    }
    // Undo from the App Bar or a menu while typing here acts as ⌘Z in the field: the typed text goes
    // away and no undo step is added. Redo saves the typed text first, as leaving the field would.
    RegisterPendingTextEdit(
        flush = { if (isFocused) commitLiveEdit() },
        revert = {
            val typed = isFocused && !stageOwnsText() && (inspectorEditOpen() || textFieldState.text.toString() != textAtFocus)
            if (typed) cancelLiveEdit()
            typed
        },
    )

    /** Whether the selected texts show different values in a row. */
    fun mixed(shown: (TextPayload) -> Any?) = textTargets.mapNotNull { it.resolved.text }.distinctBy(shown).size > 1

    fun modified(field: String) = textTargets.any { t ->
        if (beat > 0) isKeyPatchedAtBeat(t.base, beat, listOf("text", field)) else false
    }

    InspectorSection(
        title = "Text",
        testTag = "ciacola-doc-inspector-text-section",
        trailing = {
            IconActionButton(
                enabled = LocalInspectorEnabled.current,
                key = AllIconsKeys.Actions.Edit,
                contentDescription = "Edit on stage",
                onClick = { controller.startInlineTextEdit(node.id) },
                modifier = Modifier.testTag("ciacola-doc-text-inline-edit-button").clipDisabledFilter(),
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
            readOnly = mixedText || readOnly || stageOwnsText(),
            inputTransformation = LineFeedsOnly,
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
                // ⌘⏎ / Ctrl+Enter commits; plain Enter still inserts a newline.
                .saveEditShortcut { commitLiveEdit() }
                // Esc cancels the edit and stays in the field, so the selection is kept.
                .shortcut(StudioActions.Cancel) { cancelLiveEdit() }
                .trackAuthoringTextInputFocus()
                // Tab leaves the field like any other; ⌥Tab types a tab character (#513).
                .multiLineTextFieldTabKeys(textFieldState)
                .semantics { contentDescription = "Text" }
                .testTag("ciacola-doc-text-value-input"),
        )

        val mixedStyle = mixed { it.style }
        InspectorLabeledRow("Style") {
            InspectorMenuComboBox(
                labelContent = {
                    Text(if (mixedStyle) MIXED_VALUE_PLACEHOLDER else textStyleLabel(textPayload.style), style = inspectorBodyStyle())
                },
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight).testTag("ciacola-doc-text-style-dropdown"),
                content = {
                    selectableItem(
                        selected = !mixedStyle && textPayload.style == null,
                        onClick = { controller.setTextChoice<String?>("style", JsonNull, null) { it.style } },
                    ) { Text(NO_TEXT_STYLE, style = inspectorBodyStyle()) }
                    separator()
                    for (role in DOCUMENT_TYPOGRAPHY_ROLES) {
                        selectableItem(
                            selected = !mixedStyle && textPayload.style == role,
                            onClick = { controller.setTextChoice("style", JsonPrimitive(role), role) { it.style } },
                        ) { Text(humanizeTokenKey(role), style = inspectorBodyStyle()) }
                    }
                },
            )
        }

        // The deck's own fonts (the renderer resolves only these), the node's font if it is not one
        // of them, then the built-in families: picking one also declares it, in the same undo step.
        val deckFonts = controller.store.document.fonts
        val deckFamilies = remember(deckFonts) { DeckFontFamilyChoices.declaredFamilies(deckFonts) }
        val sheets = controller.fontSheets.takeIf { LocalInspectorEnabled.current }
        // Words can have their own font, and the row shows the fonts that the texts really have.
        val shownFonts = textTargets.mapNotNull { it.resolved.text }.flatMap { text ->
            toolbarValuesFor(controller.store.document, text, 0, text.value.plainText.length, themeName = controller.stageThemeName()).ownFonts
        }.distinct()
        val mixedFont = shownFonts.size > 1
        val shownFont = shownFonts.singleOrNull()
        fun sheetTarget() = controller.textFontSheetTarget(
            textPayload.style,
            family = textPayload.font ?: DocumentThemeResolver.resolveTextStyle(textPayload.style, themeSpec).font,
        )
        InspectorLabeledRow("Font") {
            InspectorMenuComboBox(
                labelContent = { Text(if (mixedFont) MIXED_VALUE_PLACEHOLDER else shownFont ?: THEME_DEFAULT_FONT, style = inspectorBodyStyle()) },
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight).testTag("ciacola-doc-text-font-dropdown"),
                content = {
                    fontFamilyItems(
                        defaultLabel = THEME_DEFAULT_FONT,
                        current = shownFont,
                        mixed = mixedFont,
                        declaredFamilies = deckFamilies,
                        onPick = { family, source ->
                            val declare = if (source == FontFamilySource.BuiltIn && family != null) DeckFontFamilyChoices.builtInDeclarations(family) else emptyList()
                            controller.setTextFont(family, declare)
                        },
                        tagPrefix = "ciacola-doc-text-font-item",
                        onBrowseGoogleFonts = sheets?.let { { it.browseGoogleFonts(sheetTarget()) } },
                        browseGoogleFontsLabel = BROWSE_GOOGLE_FONTS_LABEL,
                        onPairFonts = sheets?.let { { it.pairFonts(sheetTarget()) } },
                    )
                },
            )
        }

        val roleStyle = textPayload.style?.let { themeSpec.typography[it] }
        val axisFamily = textPayload.font ?: roleStyle?.font
        val axisItalic = textPayload.italic ?: roleStyle?.italic ?: false
        val nodeAxes = remember(axisFamily, axisItalic, controller.store.document.id, controller.store.document.fonts) {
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
            val mixedWeight = mixed { resolveTextMetrics(it, deckTheme, themeSpec.typography).weight }
            InspectorLabeledRow("Weight") {
                InspectorMenuComboBox(
                    labelContent = { Text(if (mixedWeight) MIXED_VALUE_PLACEHOLDER else "${metrics.weight}", style = inspectorBodyStyle()) },
                    enabled = LocalInspectorEnabled.current,
                    modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight).testTag("ciacola-doc-text-weight-dropdown"),
                    content = {
                        for (w in weights) {
                            selectableItem(
                                selected = !mixedWeight && metrics.weight == w,
                                onClick = {
                                    controller.setTextChoice("weight", JsonPrimitive(w), w) { resolveTextMetrics(it, deckTheme, themeSpec.typography).weight }
                                },
                            ) { Text("$w", style = inspectorBodyStyle()) }
                        }
                    },
                )
            }
        }

        val sizeProperty = remember(themeSpec, deckTheme) {
            textProperty("Size", "ciacola-doc-text-size", "size", step = 1.0, range = 0.0..1e6) { t ->
                t.resolved.text?.let { resolveTextMetrics(it, deckTheme, themeSpec.typography).size }
            }
        }
        GridPropertyField(controller, sizeProperty, textTargets, Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val lineHeight = remember(themeSpec, deckTheme) {
                // `null` is the font's natural line height, shown as Auto.
                textProperty(
                    "Line height",
                    "ciacola-doc-text-line-height",
                    "lineHeight",
                    step = 1.0,
                    emptyPlaceholder = "Auto",
                    range = MIN_LINE_HEIGHT_LENGTH..1e6,
                    writeFor = { _, v, t ->
                        val size = t.resolved.text?.let { resolveTextMetrics(it, deckTheme, themeSpec.typography).size } ?: 0.0
                        lineHeightPatch(v, size)
                    },
                ) { t ->
                    t.resolved.text?.let { resolveTextMetrics(it, deckTheme, themeSpec.typography).lineHeight }
                }
            }
            GridPropertyField(controller, lineHeight, textTargets, Modifier.fillMaxWidth())
        }
        val tracking = remember(themeSpec, deckTheme) {
            textProperty("Tracking", "ciacola-doc-text-tracking", "tracking", step = 0.1) { t ->
                t.resolved.text?.let { resolveTextMetrics(it, deckTheme, themeSpec.typography).tracking }
            }
        }
        GridPropertyField(controller, tracking, textTargets, Modifier.fillMaxWidth())

        val mixedColor = mixed { resolveTextMetrics(it, deckTheme, themeSpec.typography).color ?: "foreground" }
        InspectorColorRow(
            label = "Color",
            currentValue = metrics.color ?: "foreground",
            mixed = mixedColor,
            controller = controller,
            tagPrefix = "doc-text-color",
            modified = modified("color") || (beat == 0 && textTargets.any { it.resolved.text?.color != null }),
            onChanged = { value, inGesture ->
                if (value == null) {
                    controller.applyPatchAtCurrentBeat("Reset text color", JsonMergePatch.nestedPatch(listOf("text", "color"), JsonNull))
                } else {
                    controller.setTextChoice("color", JsonPrimitive(value), value, inGesture) {
                        resolveTextMetrics(it, deckTheme, themeSpec.typography).color ?: "foreground"
                    }
                }
            },
            onReset = { controller.resetPropertyAtCurrentBeat("Reset text color", listOf("text", "color")) },
        )

        Row(
            modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val mixedAlign = mixed { shownAlign(resolveTextMetrics(it, deckTheme, themeSpec.typography).align) }
            TextAlignButtons(
                current = if (mixedAlign) null else shownAlign(metrics.align),
                enabled = !controller.store.isReadOnly,
                onSelect = { option ->
                    controller.setTextChoice("align", JsonPrimitive(option.value), option) {
                        shownAlign(resolveTextMetrics(it, deckTheme, themeSpec.typography).align)
                    }
                },
            )
            Row(
                modifier = Modifier.testTag("ciacola-doc-text-italic"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                fun italic(text: TextPayload) = resolveTextMetrics(text, deckTheme, themeSpec.typography).italic
                val state = sharedToggleState(textTargets.mapNotNull { it.resolved.text?.let(::italic) })
                TriStateCheckboxRow(
                    text = "Italic",
                    state = state,
                    onClick = {
                        val checked = state != ToggleableState.On
                        controller.setTextChoice("italic", JsonPrimitive(checked), checked, shown = ::italic)
                    },
                    enabled = LocalInspectorEnabled.current,
                    textStyle = inspectorBodyStyle(),
                )
            }
        }

        TextLayoutControls(controller, textTargets)

        // Variable font axes: one slider per `fvar` axis of the node's face (none for static fonts).
        // At a build beat the sliders author the beat's change patch, which animates along its curve.
        // Each selected text has the axes of its own face: a slider shows and edits the texts that have its axis.
        val axisModels = textTargets.associate { t -> t.id to t.resolved.text?.let { controller.textAxisModels(it, themeSpec.typography) }.orEmpty() }
        val mixedAxes = nodeAxes.mapNotNullTo(HashSet()) { axis ->
            axis.tag.takeIf { tag -> axisModels.values.mapNotNull { models -> models.find { it.tag == tag }?.value }.distinct().size > 1 }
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
            values = textAxisValues(textPayload, roleStyle),
            modifiedTags = modifiedAxes,
            mixedTags = mixedAxes,
            tagPrefix = "doc-text",
            editTarget = controller.nodeEditTarget(textTargets.map { it.id }),
            onGestureStart = { _, label -> controller.beginGesture("Adjust text $label") },
            onChange = { tag, value ->
                controller.applyPatchAtCurrentBeat(
                    label = "Edit text axes",
                    patch = JsonMergePatch.nestedPatch(listOf("text", "axes", tag), JsonPrimitive(value)),
                    useActiveGesture = true,
                    at = controller.nodeEditTarget(axisModels.filterValues { models -> models.any { it.tag == tag } }.keys.toList()),
                )
            },
            onGestureEnd = { controller.commitGesture() },
            onReset = { tag ->
                val name = nodeAxes.firstOrNull { it.tag == tag }?.let(FontAxes::displayName) ?: "axis"
                controller.resetPropertyAtCurrentBeat("Reset text $name", listOf("text", "axes", tag))
            },
        )
    }
}

/**
 * The **Fill & Stroke** section of the shapes in [targets], or the **Surface** section of the elements
 * that can have a surface: [node], the first selected element, says which one. A row shows and edits
 * every element in [targets] that has its property.
 */
@Composable
internal fun DocumentFillStrokeSurfaceSection(
    controller: DocumentElementInspectorController,
    node: NodeSpec,
    targets: List<EditTarget>,
) {
    val shape = node.shape
    val surfaceKind = node.surfaceKind
    if (shape == null && surfaceKind == null) return
    val beat = controller.activeBeat
    fun List<EditTarget>.patched(path: (EditTarget) -> List<String>) = beat > 0 && any { isKeyPatchedAtBeat(it.base, beat, path(it)) }

    InspectorSection(
        title = if (shape != null) "Fill & Stroke" else "Surface",
        testTag = "ciacola-doc-inspector-surface-section",
    ) {
        if (shape != null) {
            // A line has no area: it draws only with its stroke, so it shows no fill and its
            // stroke can't be removed. Without a stroke it draws with the default line stroke.
            val shapeTargets = targets.filter { it.resolved.shape != null }
            val shapes = shapeTargets.mapNotNull { it.resolved.shape }
            val filled = shapeTargets.filter { it.resolved.shape?.drawsFill == true }
            if (filled.isNotEmpty()) {
                val fills = filled.map { it.resolved.shape?.fill }.distinct()
                InspectorColorRow(
                    label = "Fill",
                    currentValue = (fills.firstOrNull() as? Fill.Solid)?.color,
                    fill = fills.singleOrNull(),
                    mixed = fills.size > 1,
                    controller = controller,
                    tagPrefix = "doc-shape-fill",
                    modified = filled.patched { listOf("shape", "fill") },
                    onChanged = { v, inGesture -> controller.setShapeFill(v, useActiveGesture = inGesture) },
                    onReset = {
                        controller.resetPropertyAtCurrentBeat("Reset fill", listOf("shape", "fill"), nodeIds = controller.shapeTargetIds { it.drawsFill })
                    },
                )
            }
            val strokeColors = shapes.map { it.effectiveStroke?.color }.distinct()
            InspectorColorRow(
                label = "Stroke",
                currentValue = strokeColors.firstOrNull(),
                mixed = strokeColors.size > 1,
                controller = controller,
                tagPrefix = "doc-shape-stroke",
                modified = shapeTargets.patched { listOf("shape", "stroke") },
                onChanged = { c, inGesture ->
                    val ids = if (c == null) controller.shapeTargetIds { it.drawsFill } else controller.targetsFor(null)
                    // A line without a stroke shows the default one: picking its colour adds no change.
                    val at = controller.choiceTarget(c, ids) { it.shape?.effectiveStroke?.color }
                    if (c == null) {
                        controller.clearShapeStroke("Edit stroke", at, useActiveGesture = inGesture)
                    } else {
                        controller.setShapeStrokeColor(c, at, useActiveGesture = inGesture)
                    }
                },
                onReset = { controller.clearShapeStroke("Reset stroke", controller.nodeEditTarget(controller.targetsFor(null))) },
                allowClear = filled.isNotEmpty(),
            )
            val stroke = shapes.firstNotNullOfOrNull { it.effectiveStroke }
            if (stroke != null) {
                val widthProperty = remember(stroke.color) {
                    GridProperty(
                        label = "Stroke width",
                        tag = "ciacola-doc-shape-stroke-width",
                        undoLabel = "Edit stroke width",
                        keyPath = listOf("shape", "stroke", "width"),
                        labelWidth = 72.dp,
                        step = 0.5,
                        format = InspectorNumberFormat.Length,
                        range = 0.0..1e6,
                        read = { _, t -> t.resolved.shape?.effectiveStroke?.width },
                        write = { v ->
                            buildJsonObject {
                                put("shape", buildJsonObject {
                                    put("stroke", buildJsonObject { put("color", stroke.color); put("width", v.coerceAtLeast(0.0)) })
                                })
                            }
                        },
                        // Only the width changes, on each build that draws a stroke.
                        apply = { c, label, values, inGesture, at ->
                            val edits = values.mapValues { (_, v) -> { s: StrokeSpec -> s.copy(width = v.coerceAtLeast(0.0)) } }
                            c.editShapeStrokes(label, edits, useActiveGesture = inGesture, at = at)
                        },
                        offsetNode = { node, delta, anchorBeats ->
                            withStrokeEdit(node, onlyBeat = null, { s -> s.copy(width = (0.0..1e6).offset(s.width, delta)) }, anchorBeats)
                        },
                        reset = { c, label, ids -> c.resetStrokeWidths(label, "shape", ids) { it.shape?.stroke } },
                    )
                }
                GridPropertyField(controller, widthProperty, shapeTargets)
                val endStrokes = shapes.filter { it.hasEnds }.mapNotNull { it.effectiveStroke }
                if (endStrokes.isNotEmpty()) ShapeStrokeCapRow(controller, endStrokes)
            }
        } else if (surfaceKind != null) {
            val surfaces = targets.filter { it.resolved.surfaceKind != null }
            val card by remember(controller) { derivedStateOf(structuralEqualityPolicy()) { controller.defaultCodeCard() } }
            val fills = surfaces.map { shownSurfaceOf(it.resolved, card)?.fill }.distinct()
            InspectorColorRow(
                label = "Fill",
                currentValue = (fills.firstOrNull() as? Fill.Solid)?.color,
                fill = fills.singleOrNull(),
                mixed = fills.size > 1,
                controller = controller,
                tagPrefix = "doc-surface-fill",
                modified = surfaces.filterNot { showsDefaultCardFill(it.resolved, card) }
                    .patched { listOf((it.resolved.surfaceKind ?: surfaceKind).payloadKey, "surface", "fill") },
                onChanged = { v, inGesture -> controller.setSurfaceFill(v, useActiveGesture = inGesture) },
                onReset = { controller.resetSurfaceValue("Reset surface fill", "fill") },
            )
            // A length like Padding below it, so a number field with a unit, not a slider (#504).
            val radiusProperty = remember(surfaceKind) {
                surfaceLengthProperty(surfaceKind, "Radius", "ciacola-doc-surface-radius", "Edit corner radius", "cornerRadius", defaultValue = 0.0) {
                    it?.cornerRadius ?: 0.0
                }
            }
            GridPropertyField(controller, radiusProperty, surfaces)
            val paddingProperty = remember(surfaceKind) {
                surfaceLengthProperty(surfaceKind, "Padding", "ciacola-doc-surface-padding", "Edit padding", "padding") {
                    surfacePaddingFieldValue(it?.padding)
                }
            }
            GridPropertyField(controller, paddingProperty, surfaces)
        }
    }
}

/**
 * A length [key] of the surface. Each kind of element stores its surface under its own payload key, so
 * each target gets a patch for its own kind. [firstKind] is the kind of the first selected element.
 */
private fun surfaceLengthProperty(
    firstKind: NodeKind,
    label: String,
    tag: String,
    undoLabel: String,
    key: String,
    defaultValue: Double? = null,
    read: (SurfaceSpec?) -> Double?,
): GridProperty {
    fun path(kind: NodeKind?) = listOf((kind ?: firstKind).payloadKey, "surface", key)
    fun patch(kind: NodeKind?, value: Double) = JsonMergePatch.nestedPatch(path(kind), JsonPrimitive(roundToLength(value.coerceAtLeast(0.0))))
    return GridProperty(
        label = label,
        tag = tag,
        undoLabel = undoLabel,
        keyPath = path(firstKind),
        keyPathFor = { t -> path(t.resolved.surfaceKind) },
        labelWidth = 72.dp,
        format = InspectorNumberFormat.Length,
        range = 0.0..1e6,
        defaultValue = defaultValue,
        defaultOn = { c, t -> codeCardDefault(t.resolved, c.defaultCodeCard(), read) },
        read = { c, t -> read(shownSurfaceOf(t.resolved, c.defaultCodeCard())) },
        write = { v -> patch(firstKind, v) },
        writeFor = { _, v, t -> patch(t.resolved.surfaceKind, v) },
        reset = { c, resetLabel, ids -> c.resetSurfaceValue(resetLabel, key, ids) },
    )
}

/** [value] rounded to the decimals [InspectorNumberFormat.Length] shows, so the field shows what is stored. */
internal fun roundToLength(value: Double): Double {
    val factor = Math.pow(10.0, InspectorNumberFormat.Length.decimals.toDouble())
    return (value * factor).roundToInt() / factor
}

/**
 * Declared specimen **Parameters**: shader uniforms and other declared parameters share one
 * flat section. Float/int parameters are number fields with their unit, like every other number
 * in the Design tab (#504); every parameter shows a modified dot (click to reset).
 *
 * With several specimens selected it edits those of the first one's kind, shows a value they do not
 * share as mixed, and says so when another kind is selected too.
 */
@Composable
internal fun DocumentSpecimenParamsSection(
    controller: DocumentElementInspectorController,
    node: NodeSpec,
    targets: List<EditTarget>,
    declaration: SpecimenDeclaration,
) {
    if (declaration.params.isEmpty()) return
    val paramsMap = node.specimen?.params.orEmpty()
    // The specimens, slide and build this editor writes to, read now: a typed edit saved after the
    // selection or the build changes still goes where it was typed.
    val target = controller.nodeEditTarget(controller.specimenPeerIds())
    val ids = target?.nodeIds.orEmpty()
    val bases = controller.activeSlide()?.let { slide -> ids.mapNotNull { DocumentThemeResolver.findNode(slide.nodes, it) } }.orEmpty()
    val beat = controller.activeBeat
    fun modifiedAt(name: String): Boolean = bases.any { base ->
        if (beat > 0) isKeyPatchedAtBeat(base, beat, listOf("specimen", "params", name)) else base.specimen?.params?.containsKey(name) == true
    }
    val (peers, others) = targets.filter { it.resolved.specimen != null }.partition { it.id in ids }
    val mixed = declaration.params.filter { spec ->
        peers.distinctBy { shownSpecimenParam(spec, it.resolved.specimen?.params?.get(spec.name)) }.size > 1
    }.mapTo(mutableSetOf()) { it.name }
    val editor = remember(controller, bases, target) {
        object : ParamRowEditor {
            override fun isModified(name: String) = modifiedAt(name)
            override fun setFloat(spec: ParamSpec.FloatParam, value: Float, inGesture: Boolean) {
                controller.setSpecimenFloatParam(spec, value, useActiveGesture = inGesture, at = target)
            }
            override fun setInt(spec: ParamSpec.IntParam, value: Int, inGesture: Boolean) {
                controller.setSpecimenIntParam(spec, value, useActiveGesture = inGesture, at = target)
            }
            override fun setBoolean(spec: ParamSpec.BooleanParam, value: Boolean) {
                controller.setSpecimenBooleanParam(spec, value)
            }
            override fun setChoice(spec: ParamSpec.ChoiceParam, value: String) {
                controller.setSpecimenChoiceParam(spec, value)
            }
            override fun setString(spec: ParamSpec.StringParam, value: String) {
                controller.setSpecimenStringParam(spec, value, at = target)
            }
            override fun reset(name: String) {
                controller.resetSpecimenParam(name)
            }
            override fun beginGesture(label: String) {
                controller.beginGesture(label)
            }
            override fun commitGesture() = controller.commitGesture()
            override fun onTextFocusChanged(focused: Boolean) {
                controller.textInputHasFocus = focused
            }
        }
    }

    InspectorSection(
        title = "Parameters",
        testTag = "ciacola-doc-specimen-params-section",
    ) {
        if (others.isNotEmpty()) {
            Text(
                "Only the specimens of the first selected kind change.",
                style = inspectorBodyStyle(),
                color = inspectorSecondaryTextColor(),
                modifier = Modifier.padding(start = InspectorRowDefaults.LabelInset, bottom = 4.dp).testTag("ciacola-specimen-first-kind-note"),
            )
        }
        ParamSpecRows(
            specs = declaration.params,
            values = paramsMap,
            editor = editor,
            tagPrefix = "specimen-param",
            resetKey = target,
            numericFields = true,
            textInputModifier = Modifier.trackAuthoringTextInputFocus(),
            mixed = mixed,
            colorRow = { spec, raw, modified ->
                InspectorColorRow(
                    label = spec.label,
                    currentValue = shownSpecimenColor(spec, raw),
                    mixed = spec.name in mixed,
                    controller = controller,
                    tagPrefix = "specimen-param-${spec.name}",
                    modified = modified,
                    allowClear = false,
                    onChanged = { v, inGesture -> if (v != null) controller.setSpecimenColorParam(spec, v, useActiveGesture = inGesture) },
                    onReset = { controller.resetSpecimenParam(spec.name) },
                )
            },
        )
    }
}

/**
 * A Design-tab number row for a section's own settings (particles, repeat, loupe): label (drag it to
 * scrub), the value in a number field, and the unit from [format], with the modified dot before the
 * label (click it to reset). A scrub is one gesture and one undo step; so is a typed entry, and a
 * held arrow or a quick run of arrow steps. Values outside [range] are flagged, not clamped into the
 * document. Like every number in the Design tab it is a field, not a slider (#504). With [mixed], the
 * selected elements differ and the field shows `Mixed` in place of [value].
 */
@Composable
internal fun DocumentNumberControl(
    label: String,
    value: Double,
    range: ClosedFloatingPointRange<Double>,
    format: InspectorNumberFormat,
    step: Double,
    tagPrefix: String,
    controller: DocumentElementInspectorController,
    onChanged: (value: Double, inGesture: Boolean) -> Unit,
    onReset: (() -> Unit)?,
    modified: Boolean = false,
    editTarget: Any? = null,
    mixed: Boolean = false,
    placeholder: String = MIXED_VALUE_PLACEHOLDER,
) {
    InspectorNumberField(
        value = value,
        mixed = mixed,
        placeholder = placeholder,
        onValueChange = onChanged,
        tag = "ciacola-$tagPrefix",
        modifier = Modifier.fillMaxWidth(),
        label = label,
        step = step,
        range = range,
        format = format,
        leading = { ModifiedDot(modified = modified, label = label, tag = "ciacola-$tagPrefix", onReset = onReset) },
        onReset = onReset,
        onBeginGesture = { controller.beginGesture("Adjust $label") },
        onCommitGesture = { controller.commitGesture() },
        onFocusChanged = { controller.textInputHasFocus = it },
        // A typed edit is saved where it was typed when the selection or the build changes (see [NodeEditTarget]).
        editTarget = editTarget,
        maxDigits = wholeDigitsFor(range),
    )
}

private const val THEME_DEFAULT_FONT = "Theme default"

/**
 * The single Padding field's value: the padding when all four sides agree, `0` when there is none, and
 * `null` (shown as Mixed) when the sides differ, instead of presenting the left side as the whole (#202).
 */
internal fun surfacePaddingFieldValue(padding: PaddingSpec?): Double? = when {
    padding == null -> 0.0
    padding.isUniform -> padding.left
    else -> null
}

/**
 * The three text alignment buttons: Jewel [org.jetbrains.jewel.ui.component.SelectableIconActionButton]s
 * in one roving focus group (#152). The group is one Tab stop; the arrows move the highlight and
 * `Space` or `Enter` picks the highlighted alignment. A click picks it too.
 */
@Composable
internal fun TextAlignButtons(
    current: TextAlignOption?,
    enabled: Boolean,
    onSelect: (TextAlignOption) -> Unit,
) {
    val options = TextAlignOption.entries
    val roving = rememberRovingFocusState()
    val ring = rememberAccessibleFocusRingColor()
    Row(
        modifier = Modifier
            .rovingFocusGroup(
                state = roving,
                count = options.size,
                name = "Text alignment",
                enabled = enabled,
                startIndex = { current?.ordinal ?: 0 },
                itemLabel = { options[it].label },
            ) { index, _ -> onSelect(options[index]) }
            .testTag("ciacola-doc-text-align"),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEachIndexed { index, option ->
            InspectorToolbarIconButton(
                key = option.icon,
                tooltip = option.label,
                tag = "ciacola-doc-text-align-${option.value}",
                enabled = enabled,
                selected = option == current,
                onClick = {
                    roving.current = index
                    onSelect(option)
                },
                modifier = Modifier.rovingFocusItem(roving, index, ring),
            )
        }
    }
}

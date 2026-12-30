@file:OptIn(ExperimentalJewelApi::class, ExperimentalFoundationApi::class)

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ColorListArg
import dev.sebastiano.ciacola.document.ColorLiterals
import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import dev.sebastiano.ciacola.document.ThemeColorTokens
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.RegisterPendingTextEdit
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.rememberRowKeys
import dev.sebastiano.ciacola.ui.rowsAfterChange
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** Edits of a colour list argument ([ColorListArg]), such as `auroraFill`'s `colors`. */
internal object ColorListEdits {
    /** The colour list arguments of [build]'s effect: name, default text, and how many entries it takes. */
    data class Spec(val name: String, val defaultText: String, val min: Int, val max: Int)

    fun specFor(build: Build): Spec? = when (DocumentTimelineAxisEdits.effectOf(build)) {
        TextGlyphPresetDeclarations.AURORA_FILL -> Spec(
            name = TextGlyphPresetDeclarations.AURORA_COLORS,
            defaultText = TextGlyphPresetDeclarations.AURORA_DEFAULT_COLORS,
            min = TextGlyphPresetDeclarations.AURORA_MIN_COLORS,
            max = TextGlyphPresetDeclarations.AURORA_MAX_COLORS,
        )
        else -> null
    }

    /** The entries [build] shows for [spec]: its own list, or the default one when it names none. */
    fun entriesOf(build: Build, spec: Spec): List<ColorListArg.Entry> {
        val raw = (BuildEffectEdits.argsOf(build)[spec.name] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return ColorListArg.parse(raw ?: spec.defaultText)
    }

    /** [build] with its list set to [entries]; the default list removes the argument. */
    fun withEntries(build: Build, spec: Spec, entries: List<ColorListArg.Entry>): Build {
        val text = ColorListArg.serialize(entries)
        val value = if (text == ColorListArg.serialize(ColorListArg.parse(spec.defaultText))) null else JsonPrimitive(text)
        return BuildEffectEdits.withArg(build, spec.name, value)
    }
}

/**
 * `Colors` section of the Animate inspector for an effect with a colour list (`auroraFill`): one
 * row per colour, each a theme colour picked from a list or a custom hex colour, with a swatch.
 * Colours can be added up to the effect's maximum, removed down to its minimum, and reordered.
 */
@Composable
internal fun BuildColorListInspectorSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
) {
    // The Animate inspector keeps this section when the selection moves to a build of the same kind.
    key(controller.editedTimings.of(ref)) { ColorListSection(controller, ref) }
}

@Composable
private fun ColorListSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
) {
    // The node without its builds' delays, so a bar drag recomposes nothing here. Only a colour
    // list effect reads the document itself, for its swatches.
    val node = rememberInspectedNode(controller, ref.slideId, ref.nodeId) ?: return
    val build = node.builds.getOrNull(ref.buildIndex) ?: return
    val spec = ColorListEdits.specFor(build) ?: return
    val doc = controller.store.document
    val entries = ColorListEdits.entriesOf(build, spec)
    val enabled = !controller.store.isReadOnly && LocalInspectorEnabled.current
    val isSet = spec.name in BuildEffectEdits.argsOf(build)
    val swatchOf: (String) -> Color? = { token -> ThemeColorTokens.swatch(doc, controller.activeThemeName, ref.slideId, token) }

    fun commit(label: String, next: List<ColorListArg.Entry>) {
        controller.applyDocumentMutation(label, useActiveGesture = false) { d ->
            DocumentTimelineAxisEdits.updateBuild(d, ref.slideId, ref.nodeId, ref.buildIndex) { ColorListEdits.withEntries(it, spec, next) }
        }
    }

    val edited = controller.editedTimings.of(ref)
    fun change(index: Int, entry: ColorListArg.Entry) = controller.editBuild(edited) { now, current ->
        // A reload can move the animation, or this color in its list, while the color is typed.
        if (ColorListEdits.specFor(current) != spec) return@editBuild
        val list = ColorListEdits.entriesOf(current, spec)
        val at = rowsAfterChange(entries, list)[index] ?: return@editBuild
        controller.applyDocumentMutation("Change color ${at + 1}", useActiveGesture = false) { d ->
            DocumentTimelineAxisEdits.updateBuild(d, now.slideId, now.nodeId, now.buildIndex) {
                ColorListEdits.withEntries(it, spec, ColorListArg.replace(list, at, entry))
            }
        }
    }

    InspectorSection(title = "Colors", testTag = "ciacola-animate-section-track-colors") {
        val rowKeys = rememberRowKeys(entries)
        entries.forEachIndexed { index, entry ->
            ColorListEntryRow(
                index = index,
                count = entries.size,
                entry = entry,
                minCount = spec.min,
                enabled = enabled,
                swatchOf = swatchOf,
                onChange = { change(index, it) },
                onMove = { delta -> commit("Move color ${index + 1}", ColorListArg.move(entries, index, delta)) },
                onRemove = { commit("Remove color ${index + 1}", ColorListArg.remove(entries, index, spec.min)) },
            )
            // Only the typed text goes with its color: the buttons stay in place, so the keyboard stays on them.
            key(rowKeys[index]) {
                if (entry !is ColorListArg.Entry.Token) {
                    InspectorRow("", labelStyle = studioLabelStyle()) {
                        ColorListHexField(
                            entry = entry,
                            label = "Color ${index + 1}",
                            enabled = enabled,
                            tag = "ciacola-track-colors-$index-hex",
                            onCommit = { change(index, it) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            CompactTextButton(
                label = "Add Color",
                onClick = { commit("Add color", ColorListArg.add(entries, spec.max, ThemeColorTokens.PICKABLE)) },
                tag = "ciacola-track-colors-add",
                enabled = enabled && entries.size < spec.max,
            )
            if (isSet) {
                CompactTextButton(
                    label = "Reset",
                    onClick = {
                        controller.applyDocumentMutation("Reset colors", useActiveGesture = false) { d ->
                            DocumentTimelineAxisEdits.updateBuild(d, ref.slideId, ref.nodeId, ref.buildIndex) { BuildEffectEdits.withArg(it, spec.name, null) }
                        }
                    },
                    tag = "ciacola-track-colors-reset",
                    enabled = enabled,
                )
            }
        }
        Text(
            text = "${spec.min} or ${spec.max} colors. Theme colors follow the slide's theme; custom colors take a hex value (#RRGGBB).",
            style = studioCaptionStyle(),
            color = JewelTheme.globalColors.text.normal.copy(alpha = 0.78f),
        )
    }
}

@Composable
private fun ColorListEntryRow(
    index: Int,
    count: Int,
    entry: ColorListArg.Entry,
    minCount: Int,
    enabled: Boolean,
    swatchOf: (String) -> Color?,
    onChange: (ColorListArg.Entry) -> Unit,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
) {
    val tag = "ciacola-track-colors-$index"
    val label = "Color ${index + 1}"
    val swatch = when (entry) {
        is ColorListArg.Entry.Token -> swatchOf(entry.token)
        is ColorListArg.Entry.Custom -> entry.color
        is ColorListArg.Entry.Invalid -> null
    }
    val shownName = when (entry) {
        is ColorListArg.Entry.Token -> DeckDisplayNames.tokenDisplayName(entry.token)
        else -> "Custom"
    }
    InspectorRow(label, labelStyle = studioLabelStyle(), modifier = Modifier.testTag(tag)) {
        InspectorMenuComboBox(
            labelContent = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ColorListSwatch(swatch, "$label: ${entry.text}", "$tag-swatch")
                    Text(shownName, style = studioLabelStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
            enabled = enabled,
            modifier = Modifier.weight(1f).testTag("$tag-kind"),
            content = {
                val tokens = ThemeColorTokens.PICKABLE.let { list ->
                    val current = (entry as? ColorListArg.Entry.Token)?.token
                    if (current != null && current !in list) list + current else list
                }
                for (token in tokens) {
                    selectableItem(
                        selected = (entry as? ColorListArg.Entry.Token)?.token == token,
                        onClick = { onChange(ColorListArg.Entry.Token(token)) },
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.testTag("$tag-token-$token"),
                        ) {
                            ColorListSwatch(swatchOf(token), null, null)
                            Text(DeckDisplayNames.tokenDisplayName(token), style = studioLabelStyle())
                        }
                    }
                }
                separator()
                selectableItem(
                    selected = entry !is ColorListArg.Entry.Token,
                    onClick = {
                        // A custom colour starts from the colour the entry shows now.
                        if (entry is ColorListArg.Entry.Token) onChange(ColorListArg.Entry.Custom(swatch ?: Color.White))
                    },
                ) {
                    Text("Custom color", style = studioLabelStyle(), modifier = Modifier.testTag("$tag-custom"))
                }
            },
        )
        IconActionButton(
            key = AllIconsKeys.Actions.MoveUp,
            contentDescription = "Move $label up",
            enabled = enabled && index > 0,
            onClick = { onMove(-1) },
            modifier = Modifier.size(24.dp).testTag("$tag-up").clipDisabledFilter(),
            tooltip = { Text("Move up") },
        )
        IconActionButton(
            key = AllIconsKeys.Actions.MoveDown,
            contentDescription = "Move $label down",
            enabled = enabled && index < count - 1,
            onClick = { onMove(1) },
            modifier = Modifier.size(24.dp).testTag("$tag-down").clipDisabledFilter(),
            tooltip = { Text("Move down") },
        )
        IconActionButton(
            key = AllIconsKeys.General.Remove,
            contentDescription = "Remove $label",
            enabled = enabled && count > minCount,
            onClick = onRemove,
            modifier = Modifier.size(24.dp).testTag("$tag-remove").clipDisabledFilter(),
            tooltip = { Text(if (count > minCount) "Remove color" else "Needs at least $minCount colors") },
        )
    }
}

/** The custom colour that typed [text] names, also as a short hex, or `null` when it names none. */
private fun customColor(text: String): ColorListArg.Entry.Custom? =
    ColorListArg.parseEntry(ColorLiterals.withLongHex(text)) as? ColorListArg.Entry.Custom

/** Hex field of a custom colour: Enter or leaving the field commits; text that is not a colour shows an error. */
@Composable
private fun ColorListHexField(
    entry: ColorListArg.Entry,
    label: String,
    enabled: Boolean,
    tag: String,
    onCommit: (ColorListArg.Entry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shown = entry.text
    val edit = rememberColorFieldEdit(shown) { text ->
        val next = customColor(text)
        if (next != null && next.text != shown) onCommit(next)
        next?.text
    }
    val typed = edit.textState.text.toString()
    // A short hex already in the deck is not drawn, so it stays an error until it is typed again.
    val typedColor = if (typed == shown) entry as? ColorListArg.Entry.Custom else customColor(typed)
    // A colour typed but not yet committed (no blur) is saved when Studio leaves the deck.
    // Undo from the App Bar or a menu while typing here puts the colour back, as `⌘Z` in the field does.
    val leaving = RegisterPendingTextEdit(flush = { if (edit.isFocused) edit.save() }, revert = edit::revert)

    TextField(
        state = edit.textState,
        readOnly = leaving,
        enabled = enabled,
        outline = if (typedColor == null && typed.isNotBlank()) Outline.Error else Outline.None,
        placeholder = { Text("#RRGGBB", style = studioCaptionStyle()) },
        modifier = modifier
            .studioTextInputFocus()
            .semantics { contentDescription = "$label hex value" }
            .onFocusChanged { edit.onFocusChanged(it.isFocused) }
            // Enter commits the colour; the field owns it ahead of the stage and timeline keys.
            .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter)), onInvoke = edit::save)
            .revertsTypedColorOnEsc(edit)
            .testTag(tag),
    )
}

@Composable
private fun ColorListSwatch(color: Color?, description: String?, tag: String?) {
    Box(
        modifier = Modifier
            .size(14.dp)
            .border(1.dp, JewelTheme.globalColors.borders.normal, RoundedCornerShape(3.dp))
            .then(if (color != null) Modifier.background(color, RoundedCornerShape(3.dp)) else Modifier)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
    )
}

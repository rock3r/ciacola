@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.timeline

import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.RegisterPendingTextEdit
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.ColorLiterals
import dev.sebastiano.ciacola.document.ParamResolver
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.document.ThemeColorTokens
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke

/** Colour arguments of effects (for example `colorPulse`'s `color`), edited as hex or theme token. */
internal object DocumentTimelineTintEdits {
    private val TOKEN: Regex = Regex("^[A-Za-z][A-Za-z0-9._-]*$")

    /** The colour arguments [build]'s effect declares, in declaration order. */
    fun colorArgs(build: Build): List<ParamSpec.ColorParam> {
        val effectId = DocumentTimelineAxisEdits.effectOf(build) ?: return emptyList()
        return BuildEffectRegistry.Standard.find(effectId)
            ?.args
            ?.filterIsInstance<ParamSpec.ColorParam>()
            .orEmpty()
    }

    /** The colour that [spec] plays when it is not set, as the author would type it. */
    fun unsetColor(spec: ParamSpec.ColorParam): String = spec.themeToken ?: "#%06X".format(spec.defaultValue.toArgb() and 0xFFFFFF)

    /**
     * [text] as a colour argument (`#RRGGBB`, `#AARRGGBB` or a theme token), or `null` when it is
     * neither. A short hex becomes a long one.
     */
    fun normalize(text: String): String? {
        val trimmed = ColorLiterals.withLongHex(text).trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith('#')) return trimmed.uppercase().takeIf { ParamResolver.parseHexColorOrNull(it) != null }
        return trimmed.takeIf { TOKEN.matches(it) }
    }
}

/**
 * `Tint` section of the Animate inspector for a preset build with colour arguments: a hex or theme
 * token field with a swatch per argument. An empty field shows the color that plays.
 */
@Composable
internal fun BuildTintInspectorSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
) {
    // The Animate inspector keeps this section when the selection moves to a build of the same kind.
    key(controller.editedTimings.of(ref)) { TintSection(controller, ref) }
}

@Composable
private fun TintSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
) {
    // The node without its builds' delays, so a bar drag recomposes nothing here.
    val node = rememberInspectedNode(controller, ref.slideId, ref.nodeId) ?: return
    val build = node.builds.getOrNull(ref.buildIndex) ?: return
    val specs = DocumentTimelineTintEdits.colorArgs(build)
    if (specs.isEmpty()) return
    val args = (build as? Build.Emphasis)?.args ?: (build as? Build.Enter)?.args ?: (build as? Build.Exit)?.args
    val readOnly = controller.store.isReadOnly
    val edited = controller.editedTimings.of(ref)
    fun set(spec: ParamSpec.ColorParam, color: String?) = controller.editBuild(edited) { now, current ->
        // A reload can give the animation an effect without this color.
        if (DocumentTimelineTintEdits.colorArgs(current).any { it.name == spec.name }) {
            controller.setAxisPresetArg(now, spec.name, color?.let(::JsonPrimitive), label = spec.label)
        }
    }
    InspectorSection(title = "Tint", testTag = "ciacola-animate-section-track-tint") {
        for (spec in specs) {
            val current = (args?.get(spec.name) as? JsonPrimitive)?.takeIf { it.isString }?.content
            TintColorRow(
                label = spec.label,
                value = current,
                placeholder = DocumentTimelineTintEdits.unsetColor(spec),
                enabled = !readOnly,
                isThemeColor = { ThemeColorTokens.swatch(controller.store.document, controller.activeThemeName, ref.slideId, it) != null },
                tag = "track-tint-${spec.name}",
                onCommit = { set(spec, it) },
                onReset = { set(spec, null) },
            )
        }
        Text(
            text = "A hex color (#RRGGBB) or a theme token such as accent. An empty field plays the color it shows.",
            style = studioCaptionStyle(),
            color = JewelTheme.globalColors.text.normal.copy(alpha = 0.78f),
        )
    }
}

@Composable
private fun TintColorRow(
    label: String,
    value: String?,
    placeholder: String,
    enabled: Boolean,
    isThemeColor: (String) -> Boolean,
    tag: String,
    onCommit: (String) -> Unit,
    onReset: () -> Unit,
) {
    val shown = value ?: ""
    fun colorOf(typed: String) = DocumentTimelineTintEdits.normalize(typed)?.takeIf { it.startsWith('#') || isThemeColor(it) }
    val edit = rememberColorFieldEdit(shown) { typed ->
        val normalized = colorOf(typed)
        when {
            typed.isBlank() -> { if (value != null) onReset(); "" }
            normalized != null && normalized != value -> { onCommit(normalized); normalized }
            else -> normalized
        }
    }
    val typed = edit.textState.text.toString()
    // A colour typed but not yet committed (no blur) is saved when Studio leaves the deck.
    // While Studio is leaving the deck the field is read-only: its text was already flushed.
    // Undo from the App Bar or a menu while typing here puts the colour back, as `⌘Z` in the field does.
    val leaving = RegisterPendingTextEdit(flush = { if (edit.isFocused) edit.save() }, revert = edit::revert)

    Row(
        modifier = Modifier.fillMaxWidth().testTag("ciacola-$tag"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ModifiedLabel(label = label, modified = value != null, enabled = enabled, tag = "ciacola-$tag", onReset = onReset)
        val swatch = ParamResolver.parseHexColorOrNull(value ?: placeholder)
        Box(
            modifier = Modifier
                .size(16.dp)
                .border(1.dp, JewelTheme.globalColors.borders.normal, RoundedCornerShape(3.dp))
                .then(if (swatch != null) Modifier.background(swatch, RoundedCornerShape(3.dp)) else Modifier)
                .semantics { contentDescription = "$label: ${value ?: placeholder}" }
                .testTag("ciacola-$tag-swatch"),
        )
        TextField(
            state = edit.textState,
            readOnly = leaving,
            enabled = enabled,
            outline = if (typed.isNotBlank() && colorOf(typed) == null) Outline.Error else Outline.None,
            placeholder = { Text(placeholder, style = studioCaptionStyle()) },
            modifier = Modifier
                .weight(1f)
                .studioTextInputFocus()
                .onFocusChanged { edit.onFocusChanged(it.isFocused) }
                // Enter commits the colour; the field owns it ahead of the stage and timeline keys.
                .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter)), onInvoke = edit::save)
                .revertsTypedColorOnEsc(edit)
                .semantics { contentDescription = "$label hex" }
                .testTag("ciacola-$tag-field"),
        )
        if (value != null && enabled) {
            CompactTextButton("Reset", onReset, "ciacola-$tag-reset")
        }
    }
}

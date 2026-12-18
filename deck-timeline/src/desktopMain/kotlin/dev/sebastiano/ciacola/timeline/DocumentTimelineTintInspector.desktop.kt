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
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.ParamResolver
import dev.sebastiano.ciacola.document.ParamSpec
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke

/** Colour arguments of motion presets (for example `colorPulse`'s `color`), edited as hex or theme token. */
internal object DocumentTimelineTintEdits {
    private val TOKEN: Regex = Regex("^[A-Za-z][A-Za-z0-9._-]*$")

    /** The colour arguments [build]'s preset declares, in declaration order. */
    fun colorArgs(build: Build): List<ParamSpec.ColorParam> {
        val effectId = DocumentTimelineAxisEdits.effectOf(build) ?: return emptyList()
        return MotionPresetDeclarations.all
            .firstOrNull { it.id == effectId }
            ?.args
            ?.filterIsInstance<ParamSpec.ColorParam>()
            .orEmpty()
    }

    /** [text] as a colour argument (`#RRGGBB`, `#AARRGGBB` or a theme token), or `null` when it is neither. */
    fun normalize(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith('#')) return trimmed.uppercase().takeIf { ParamResolver.parseHexColorOrNull(it) != null }
        return trimmed.takeIf { TOKEN.matches(it) }
    }
}

/**
 * `Tint` section of the Animate inspector for a preset build with colour arguments: a hex or theme
 * token field with a swatch per argument. An unset `colorPulse` colour plays the slide's accent.
 */
@Composable
internal fun BuildTintInspectorSection(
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
    InspectorSection(title = "Tint", testTag = "ciacola-animate-section-track-tint") {
        for (spec in specs) {
            val current = (args?.get(spec.name) as? JsonPrimitive)?.takeIf { it.isString }?.content
            TintColorRow(
                label = spec.label,
                value = current,
                placeholder = "accent",
                enabled = !readOnly,
                tag = "track-tint-${spec.name}",
                onCommit = { v -> controller.setAxisPresetArg(ref, spec.name, JsonPrimitive(v), label = spec.label) },
                onReset = { controller.setAxisPresetArg(ref, spec.name, null, label = spec.label) },
            )
        }
        Text(
            text = "A hex color (#RRGGBB) or a theme token such as accent. Unset plays the slide's accent.",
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
    tag: String,
    onCommit: (String) -> Unit,
    onReset: () -> Unit,
) {
    val shown = value ?: ""
    val textState = rememberTextFieldState(initialText = shown)
    var isFocused by remember { mutableStateOf(false) }
    LaunchedEffect(shown, isFocused) {
        if (!isFocused && textState.text.toString() != shown) textState.setTextAndPlaceCursorAtEnd(shown)
    }

    fun commitText() {
        val typed = textState.text.toString()
        if (typed.isBlank()) {
            if (value != null) onReset()
            return
        }
        val normalized = DocumentTimelineTintEdits.normalize(typed)
        if (normalized != null && normalized != value) onCommit(normalized) else textState.setTextAndPlaceCursorAtEnd(shown)
    }
    // A colour typed but not yet committed (no blur) is saved when Studio leaves the deck.
    // While Studio is leaving the deck the field is read-only: its text was already flushed.
    // Undo from the App Bar or a menu while typing here puts the colour back, as `⌘Z` in the field does.
    val leaving = RegisterPendingTextEdit(
        flush = { if (isFocused && textState.text.toString() != shown) commitText() },
        revert = {
            val typed = isFocused && textState.text.toString() != shown
            if (typed) textState.setTextAndPlaceCursorAtEnd(shown)
            typed
        },
    )

    Row(
        modifier = Modifier.fillMaxWidth().testTag("ciacola-$tag"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ModifiedLabel(label = label, modified = value != null, enabled = enabled, tag = "ciacola-$tag", onReset = onReset)
        val swatch = value?.let { ParamResolver.parseHexColorOrNull(it) }
        Box(
            modifier = Modifier
                .size(16.dp)
                .border(1.dp, JewelTheme.globalColors.borders.normal, RoundedCornerShape(3.dp))
                .then(if (swatch != null) Modifier.background(swatch, RoundedCornerShape(3.dp)) else Modifier)
                .semantics { contentDescription = "$label: ${value ?: placeholder}" }
                .testTag("ciacola-$tag-swatch"),
        )
        TextField(
            state = textState,
            readOnly = leaving,
            enabled = enabled,
            placeholder = { Text(placeholder, style = studioCaptionStyle()) },
            modifier = Modifier
                .weight(1f)
                .studioTextInputFocus()
                .onFocusChanged { state ->
                    val wasFocused = isFocused
                    isFocused = state.isFocused
                    if (wasFocused && !state.isFocused) commitText()
                }
                // Enter commits the colour; the field owns it ahead of the stage and timeline keys.
                .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter)), onInvoke = ::commitText)
                .semantics { contentDescription = "$label hex" }
                .testTag("ciacola-$tag-field"),
        )
        if (value != null && enabled) {
            CompactTextButton("Reset", onReset, "ciacola-$tag-reset")
        }
    }
}

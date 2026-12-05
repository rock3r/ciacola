package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.selectAll
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField

/** The easing choices for one element; `null` follows the transition's move curve. */
internal val MagicMoveEasingOptions: List<Pair<String, Curve?>> = listOf(
    "Transition" to null,
    "Linear" to Curve.Linear,
    "Ease" to Curve.Preset("ease"),
    "Ease in" to Curve.EaseIn,
    "Ease out" to Curve.EaseOut,
    "Ease in and out" to Curve.EaseInOut,
    "Fast out, slow in" to Curve.Preset("fastOutSlowIn"),
    "Keynote Magic Move" to Curve.Preset("keynote.magicMove"),
)

/**
 * The Animate pane's section for one travelling element at a Magic Move boundary: its partner, its
 * own delay (`stagger.manual`), duration, easing and path (`transition.elements`), and a reset.
 * Every committed field is one undo step; a read-only deck shows the values without editing.
 */
@Composable
internal fun MagicMoveElementSection(controller: DocumentTimelineController, ref: DocumentTimelineTrackRef.TransitionTrackBar) {
    val doc = controller.store.document
    val theme = controller.activeThemeName
    val editable = !controller.store.isReadOnly
    val transition = MagicMoveElementEdits.effectiveTransition(doc, theme, ref.fromSlideId)
    val element = transition?.elements?.get(ref.nodeId)
    val pair = remember(doc, ref.fromSlideId, ref.toSlideId, ref.nodeId) {
        MagicMovePathPresets.pair(doc, ref.fromSlideId, ref.toSlideId, ref.nodeId)
    }
    val dx = pair?.let { it.toTransform.tx - it.fromTransform.tx } ?: 0.0
    val dy = pair?.let { it.toTransform.ty - it.fromTransform.ty } ?: 0.0
    val baseDelay = DocumentTimelineMutationSupport.transitionTrackBaseDelay(doc, theme, ref)
    // What each field edits: this boundary's destination element. A field typed for one element
    // never commits to another, even when two elements show the same value.
    val editTarget = "${ref.fromSlideId}->${ref.toSlideId}/${ref.nodeId}"

    InspectorSection(title = "Magic Move", testTag = "ciacola-animate-section-magic-move-element") {
        if (pair != null) {
            val fromName = stageNodeName(controller, ref.fromSlideId, pair.fromNodeId)
            val toName = stageNodeName(controller, ref.toSlideId, ref.nodeId)
            Text(
                text = "Travels from “$fromName” on slide ${ref.fromSceneIndex + 1} to “$toName” on slide ${ref.toSceneIndex + 1}",
                style = studioCaptionStyle(),
                color = JewelTheme.globalColors.text.info,
                modifier = Modifier.fillMaxWidth().testTag("ciacola-mm-element-partner"),
            )
        }
        CommitNumberField(
            label = "Delay",
            value = (ref.trackPlan.startMs - baseDelay).coerceAtLeast(0),
            tag = "mm-element-delay",
            target = editTarget,
            enabled = editable,
        ) { controller.setTransitionNodeManualDelay(ref.fromSlideId, ref.nodeId, it) }
        CommitNumberField(
            label = "Duration",
            value = ref.trackPlan.durationMs,
            tag = "mm-element-duration",
            target = editTarget,
            enabled = editable,
        ) { controller.resizeTrackBarDuration(ref, it, useActiveGesture = false) }
        val easingLabel = MagicMoveEasingOptions.firstOrNull { it.second == element?.curve }?.first ?: "Custom"
        InspectorRow("Easing", labelStyle = studioLabelStyle()) {
            InspectorMenuComboBox(
                labelContent = { Text(easingLabel, style = studioLabelStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.weight(1f).testTag("ciacola-mm-element-easing"),
                enabled = editable,
            ) {
                for ((label, curve) in MagicMoveEasingOptions) {
                    selectableItem(selected = label == easingLabel, onClick = { MagicMoveElementEdits.setCurve(controller, ref, curve, false) }) {
                        Text(label, style = studioLabelStyle())
                    }
                }
            }
        }
        val shape = MagicMovePathPresets.read(element?.path, dx, dy)
        val canBend = pair != null && (dx != 0.0 || dy != 0.0)
        InspectorRow("Path", labelStyle = studioLabelStyle()) {
            InspectorMenuComboBox(
                labelContent = { Text(shape.preset.label, style = studioLabelStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.weight(1f).testTag("ciacola-mm-element-path"),
                enabled = editable && canBend,
            ) {
                for (preset in MagicMovePathPreset.entries.filter { it != MagicMovePathPreset.Custom }) {
                    selectableItem(
                        selected = preset == shape.preset,
                        onClick = {
                            val path = MagicMovePathPresets.build(preset, dx, dy, shape.heightPx)
                            MagicMoveElementEdits.setPath(controller, ref, path, false)
                        },
                    ) { Text(preset.label, style = studioLabelStyle()) }
                }
            }
        }
        if (shape.preset == MagicMovePathPreset.ArcUp || shape.preset == MagicMovePathPreset.ArcDown) {
            CommitNumberField(label = "Arc height", value = shape.heightPx, tag = "mm-element-arc-height", target = editTarget, enabled = editable, suffix = "px") {
                MagicMoveElementEdits.setPath(controller, ref, MagicMovePathPresets.build(shape.preset, dx, dy, it), false)
            }
        }
        if (editable && hasOwnMoveTiming(transition, ref.nodeId)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                CompactTextButton("Reset to transition", { MagicMoveElementEdits.resetToTransition(controller, ref) }, "ciacola-mm-element-reset")
            }
        }
    }
}

/**
 * A whole-number field that commits on focus loss, `Enter` and `Tab`, and reverts on `Esc`. Each
 * commit calls [onCommit] once, so it is one undo step. An entry that is not a number in `0..20000`
 * is flagged and never written.
 *
 * [target] names what the field edits (for a Magic Move element: its boundary and destination id).
 * A new target gets a new field, and a typed but uncommitted edit goes to the target it was typed
 * for: when the selection moves on, or the field leaves the screen, the old field commits to its
 * own target before it is disposed. So an edit never lands on the next element.
 */
@Composable
internal fun CommitNumberField(
    label: String,
    value: Int,
    tag: String,
    target: Any,
    enabled: Boolean,
    suffix: String = "ms",
    onCommit: (Int) -> Unit,
) {
    key(target) { TargetedCommitNumberField(label, value, tag, enabled, suffix, onCommit) }
}

@Composable
private fun TargetedCommitNumberField(
    label: String,
    value: Int,
    tag: String,
    enabled: Boolean,
    suffix: String,
    onCommit: (Int) -> Unit,
) {
    val state: TextFieldState = rememberTextFieldState(value.toString())
    var focused by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    // The text last handed to [onCommit]: Tab commits and then blurs, which must not commit twice.
    var committedText by remember { mutableStateOf<String?>(null) }
    val latestValue by rememberUpdatedState(value)
    // Keyed by target, so this is always the commit for the target this field was created for.
    val latestCommit by rememberUpdatedState(onCommit)
    val focusManager = LocalFocusManager.current
    LaunchedEffect(value, focused) {
        committedText = null
        if (!focused && state.text.toString() != value.toString()) state.setTextAndPlaceCursorAtEnd(value.toString())
    }

    fun commit(): Boolean {
        val text = state.text.toString().trim()
        if (text == latestValue.toString() || text == committedText) {
            invalid = false
            return true
        }
        val parsed = text.toIntOrNull()?.takeIf { it in 0..20_000 }
        if (parsed == null) {
            invalid = true
            return false
        }
        invalid = false
        committedText = text
        latestCommit(parsed)
        return true
    }

    fun revert() {
        invalid = false
        state.setTextAndPlaceCursorAtEnd(latestValue.toString())
    }

    // The selection moved on, or the pane closed, while an edit was typed: keep it for this target.
    // A disposed field gets no blur, so this is the only place that edit can still be saved.
    DisposableEffect(Unit) {
        onDispose { if (focused) commit() }
    }

    InspectorRow(label, labelStyle = studioLabelStyle()) {
        TextField(
            state = state,
            enabled = enabled,
            outline = if (invalid) Outline.Error else Outline.None,
            textStyle = JewelTheme.defaultTextStyle.copy(fontFeatureSettings = "tnum", textAlign = TextAlign.End),
            trailingIcon = { Text(suffix, style = studioCaptionStyle(), color = JewelTheme.globalColors.text.info) },
            modifier = Modifier
                .weight(1f)
                .widthIn(min = 64.dp)
                .testTag("ciacola-commit-field-$tag")
                .studioTextInputFocus()
                .trackAuthoringTextInputFocus()
                .onFocusChanged { s ->
                    if (focused && !s.isFocused && !commit()) revert()
                    if (!focused && s.isFocused) state.edit { selectAll() }
                    focused = s.isFocused
                }
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (e.key) {
                        Key.Enter, Key.NumPadEnter -> {
                            if (commit()) state.edit { selectAll() }
                            true
                        }
                        // Commit before focus moves on, so the edit is never lost to the blur.
                        Key.Tab -> {
                            if (!commit()) revert()
                            false
                        }
                        Key.Escape -> {
                            revert()
                            focusManager.clearFocus()
                            true
                        }
                        else -> false
                    }
                },
        )
    }
}

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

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
        val elementName = stageNodeName(controller, ref.toSlideId, ref.nodeId)
        InspectorNumberField(
            label = "Delay",
            // The pane keeps [ref] while a drag changes only its times: read the live start.
            value = (controller.liveTransitionRef(ref).trackPlan.startMs - baseDelay).coerceAtLeast(0),
            tag = "mm-element-delay",
            editTarget = editTarget,
            enabled = editable,
            suffix = "ms",
            onValueChange = { v, g -> controller.setTransitionNodeManualDelay(ref.fromSlideId, ref.nodeId, v, useActiveGesture = g) },
            onBeginGesture = { controller.beginGesture("Adjust move delay of $elementName") },
            onCommitGesture = { controller.commitActiveGesture() },
            textInputModifier = Modifier.studioTextInputFocus().trackAuthoringTextInputFocus(),
        )
        InspectorNumberField(
            label = "Duration",
            value = ref.trackPlan.durationMs,
            tag = "mm-element-duration",
            editTarget = editTarget,
            enabled = editable,
            suffix = "ms",
            onValueChange = { v, g -> controller.resizeTrackBarDuration(ref, v, useActiveGesture = g) },
            onBeginGesture = { controller.beginGesture("Adjust move duration of $elementName") },
            onCommitGesture = { controller.commitActiveGesture() },
            textInputModifier = Modifier.studioTextInputFocus().trackAuthoringTextInputFocus(),
        )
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
            InspectorNumberField(
                label = "Arc height",
                value = shape.heightPx,
                tag = "mm-element-arc-height",
                editTarget = editTarget,
                enabled = editable,
                suffix = "px",
                onValueChange = { v, g ->
                    MagicMoveElementEdits.setPath(controller, ref, MagicMovePathPresets.build(shape.preset, dx, dy, v), g)
                },
                onBeginGesture = { controller.beginGesture("Adjust arc height of $elementName") },
                onCommitGesture = { controller.commitActiveGesture() },
                textInputModifier = Modifier.studioTextInputFocus().trackAuthoringTextInputFocus(),
            )
        }
        if (editable && hasOwnMoveTiming(transition, ref.nodeId)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                CompactTextButton("Reset to transition", { MagicMoveElementEdits.resetToTransition(controller, ref) }, "ciacola-mm-element-reset")
            }
        }
    }
}

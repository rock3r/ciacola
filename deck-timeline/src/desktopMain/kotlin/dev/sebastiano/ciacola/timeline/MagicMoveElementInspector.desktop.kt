package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.MotionPath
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
    // What the section shows, in one derived read: a drag on the element's bar moves only its start,
    // so it leaves this equal. The Delay field reads the live start by itself.
    val facts by remember(controller, ref) { derivedStateOf { magicMoveElementFacts(controller, ref) } }
    val editable = !controller.store.isReadOnly
    val dx = facts.dx
    val dy = facts.dy
    // What each field edits: this boundary's destination element. A field typed for one element
    // never commits to another, even when two elements show the same value.
    val editTarget = "${ref.fromSlideId}->${ref.toSlideId}/${ref.nodeId}"

    InspectorSection(title = "Magic Move", testTag = "ciacola-animate-section-magic-move-element") {
        val elementName = facts.elementName
        val partnerName = facts.partnerName
        if (partnerName != null) {
            Text(
                text = "Travels from “$partnerName” on slide ${ref.fromSceneIndex + 1} to “$elementName” on slide ${ref.toSceneIndex + 1}",
                style = studioCaptionStyle(),
                color = JewelTheme.globalColors.text.info,
                modifier = Modifier.fillMaxWidth().testTag("ciacola-mm-element-partner"),
            )
        }
        MagicMoveElementDelayField(controller, ref, elementName, editTarget, editable)
        InspectorNumberField(
            label = "Duration",
            value = ref.trackPlan.durationMs,
            tag = "mm-element-duration",
            editTarget = editTarget,
            enabled = editable && ref.hasEditableLength,
            suffix = "ms",
            onValueChange = { v, g -> controller.resizeTrackBarDuration(ref, v, useActiveGesture = g) },
            onBeginGesture = { controller.beginGesture("Adjust move duration of $elementName") },
            onCommitGesture = { controller.commitActiveGesture() },
            textInputModifier = Modifier.studioTextInputFocus().trackAuthoringTextInputFocus(),
        )
        val easingLabel = MagicMoveEasingOptions.firstOrNull { it.second == facts.curve }?.first ?: "Custom"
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
        val shape = magicMovePathShape(facts.path, dx, dy)
        val canBend = dx != 0.0 || dy != 0.0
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
                // An arc of 0 is a straight line, which no longer says which way it bends.
                range = 1..20_000,
                editTarget = editTarget,
                enabled = editable,
                suffix = "px",
                onValueChange = { v, g ->
                    MagicMoveElementEdits.setPath(controller, ref, magicMoveArc(facts.path, shape.preset, dx, dy, v), g)
                },
                onBeginGesture = { controller.beginGesture("Adjust arc height of $elementName") },
                onCommitGesture = { controller.commitActiveGesture() },
                textInputModifier = Modifier.studioTextInputFocus().trackAuthoringTextInputFocus(),
            )
        }
        if (editable && facts.hasOwnTiming) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                CompactTextButton("Reset to transition", { MagicMoveElementEdits.resetToTransition(controller, ref) }, "ciacola-mm-element-reset")
            }
        }
    }
}

/**
 * The element's own delay, after the transition's. A drag on the element's bar changes it, so the
 * field reads the live plan and document, and it alone recomposes.
 */
@Composable
private fun MagicMoveElementDelayField(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.TransitionTrackBar,
    elementName: String,
    editTarget: String,
    enabled: Boolean,
) {
    val delayMs by remember(controller, ref) {
        derivedStateOf {
            val baseDelay = DocumentTimelineMutationSupport.transitionTrackBaseDelay(controller.store.document, controller.activeThemeName, ref)
            (controller.liveTransitionRef(ref).trackPlan.startMs - baseDelay).coerceAtLeast(0)
        }
    }
    InspectorNumberField(
        label = "Delay",
        value = delayMs,
        tag = "mm-element-delay",
        editTarget = editTarget,
        enabled = enabled,
        suffix = "ms",
        onValueChange = { v, g -> controller.setTransitionNodeManualDelay(ref.fromSlideId, ref.nodeId, v, useActiveGesture = g) },
        onBeginGesture = { controller.beginGesture("Adjust move delay of $elementName") },
        onCommitGesture = { controller.commitActiveGesture() },
        textInputModifier = Modifier.studioTextInputFocus().trackAuthoringTextInputFocus(),
    )
}

/**
 * The preset of [path], for an element that now moves by ([dx], [dy]). An arc is read against the
 * move it was written for, which is its own end: playback keeps the bend when the element moves on
 * either slide, so it is still an arc of the same height.
 */
internal fun magicMovePathShape(path: String?, dx: Double, dy: Double): MagicMovePathShape {
    val end = path?.let(MotionPath::parse)?.end
    return MagicMovePathPresets.read(path, end?.x ?: dx, end?.y ?: dy)
}

/**
 * The arc [preset] with a new height, for the move ([dx], [dy]). An element that ends where it started
 * still follows its arc, there and back, so without a move the arc keeps the one of the saved [path].
 */
internal fun magicMoveArc(path: String?, preset: MagicMovePathPreset, dx: Double, dy: Double, heightPx: Int): String? =
    MagicMovePathPresets.build(preset, dx, dy, heightPx)
        ?: path?.let(MotionPath::parse)?.end?.let { MagicMovePathPresets.build(preset, it.x, it.y, heightPx) }

/** What the Magic Move section shows for a travelling element, apart from its delay. */
@Immutable
private data class MagicMoveElementFacts(
    val elementName: String,
    /** The element it travels from, or `null` when the two slides no longer match one. */
    val partnerName: String?,
    /** The straight move from start to end, in stage units; zero without a partner. */
    val dx: Double,
    val dy: Double,
    val curve: Curve?,
    val path: String?,
    val hasOwnTiming: Boolean,
)

private fun magicMoveElementFacts(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.TransitionTrackBar,
): MagicMoveElementFacts {
    val doc = controller.store.document
    val transition = MagicMoveElementEdits.effectiveTransition(doc, controller.activeThemeName, ref.fromSlideId)
    val element = transition?.elements?.get(ref.nodeId)
    val pair = MagicMovePathPresets.pair(doc, ref.fromSlideId, ref.toSlideId, ref.nodeId)
    return MagicMoveElementFacts(
        elementName = stageNodeName(controller, ref.toSlideId, ref.nodeId),
        partnerName = pair?.let { stageNodeName(controller, ref.fromSlideId, it.fromNodeId) },
        dx = pair?.let { it.toTransform.tx - it.fromTransform.tx } ?: 0.0,
        dy = pair?.let { it.toTransform.ty - it.fromTransform.ty } ?: 0.0,
        curve = element?.curve,
        path = element?.path,
        hasOwnTiming = hasOwnMoveTiming(transition, ref.nodeId) || hasOwnMovePhases(doc, transition, ref),
    )
}

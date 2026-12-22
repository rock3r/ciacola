package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.ModifiedDot
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

/**
 * The Animate pane's section for one unmatched element at a Magic Move boundary: an object that only
 * one slide has, so it leaves (exit bar) or arrives (enter bar) instead of travelling. It edits the
 * element's own effect, direction, delay, duration and easing (`magicMove` on its node) and its
 * offset in the transition's stagger (`stagger.manual`). Each field shows a modified dot when the
 * element overrides the transition (click it to go back to the transition's value), and the section
 * links to the transition's shared unmatched and stagger settings. Every committed field is one undo
 * step; a read-only deck shows the values without editing.
 */
@Composable
internal fun MagicMoveUnmatchedSection(controller: DocumentTimelineController, ref: DocumentTimelineTrackRef.TransitionTrackBar) {
    val doc = controller.store.document
    val theme = controller.activeThemeName
    val editable = !controller.store.isReadOnly
    val exiting = ref.isUnmatchedExit
    val transition = MagicMoveElementEdits.effectiveTransition(doc, theme, ref.fromSlideId)
    val own = MagicMoveUnmatchedEdits.motion(doc, ref)
    val phase = MagicMoveUnmatchedEdits.phase(doc, theme, ref)
    val ownBase = MagicMoveUnmatchedEdits.ownBaseDelayMs(doc, theme, ref)
    val elementName = stageNodeName(controller, ref.unmatchedSlideId, ref.nodeId)
    // What each field edits: this boundary's element on its side. A field typed for one element
    // never commits to another, even when two elements show the same value.
    val editTarget = "${ref.fromSlideId}->${ref.toSlideId}/${if (exiting) "exit" else "enter"}/${ref.nodeId}"
    val sideWord = if (exiting) "leaves" else "arrives"

    InspectorSection(title = "Unmatched element", testTag = "ciacola-animate-section-magic-move-unmatched") {
        Text(
            text = if (exiting) {
                "Leaves slide ${ref.fromSceneIndex + 1} in its Magic Move: nothing on slide ${ref.toSceneIndex + 1} matches it"
            } else {
                "Arrives on slide ${ref.toSceneIndex + 1} in its Magic Move: nothing on slide ${ref.fromSceneIndex + 1} matches it"
            },
            style = studioCaptionStyle(),
            color = JewelTheme.globalColors.text.info,
            modifier = Modifier.fillMaxWidth().testTag("ciacola-mm-unmatched-caption"),
        )
        if (transition?.fadeUnmatched == false) {
            Text(
                text = "This transition cuts unmatched objects, so this element's effect and timing apply only once they fade.",
                style = studioCaptionStyle(),
                color = JewelTheme.globalColors.text.info,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // Effect: its own, else the transition's (a named effect or the fade).
        val inheritedEffect = MagicMoveUnmatchedEdits.transitionEffect(transition, ref)
        val inheritedEffectName = inheritedEffect?.let(TimelineDisplayNames::humanizeId) ?: "Fade"
        val effectLabel = own?.effect?.let(TimelineDisplayNames::humanizeId) ?: "Transition ($inheritedEffectName)"
        InspectorRow(
            "Effect",
            labelStyle = studioLabelStyle(),
            leading = { ModifiedDot(own?.effect != null, "Effect", "ciacola-mm-unmatched-effect", onReset = resetIf(editable) { MagicMoveUnmatchedEdits.setEffect(controller, ref, null) }) },
        ) {
            InspectorMenuComboBox(
                labelContent = { Text(effectLabel, style = studioLabelStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.weight(1f).testTag("ciacola-mm-unmatched-effect"),
                enabled = editable,
            ) {
                selectableItem(selected = own?.effect == null, onClick = { MagicMoveUnmatchedEdits.setEffect(controller, ref, null) }) {
                    Text("Transition ($inheritedEffectName)", style = studioLabelStyle())
                }
                for (id in UNMATCHED_EFFECT_IDS) {
                    selectableItem(selected = own?.effect == id, onClick = { MagicMoveUnmatchedEdits.setEffect(controller, ref, id) }) {
                        Text(TimelineDisplayNames.humanizeId(id), style = studioLabelStyle())
                    }
                }
            }
        }

        // Direction: the effective effect's directions; its own, else the transition's.
        val effectiveEffect = own?.effect ?: inheritedEffect
        val directions = BuildEffectEdits.orderedDirections(effectiveEffect?.let(BuildEffectRegistry.Standard::find))
        if (directions.isNotEmpty()) {
            val inheritedDir = transition?.direction?.takeIf { it in directions }
            val inheritedDirName = inheritedDir?.let(TimelineDisplayNames::humanizeId) ?: "Effect default"
            val dirLabel = own?.direction?.let(TimelineDisplayNames::humanizeId) ?: "Transition ($inheritedDirName)"
            InspectorRow(
                "Direction",
                labelStyle = studioLabelStyle(),
                leading = { ModifiedDot(own?.direction != null, "Direction", "ciacola-mm-unmatched-direction", onReset = resetIf(editable) { MagicMoveUnmatchedEdits.setDirection(controller, ref, null) }) },
            ) {
                InspectorMenuComboBox(
                    labelContent = { Text(dirLabel, style = studioLabelStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.weight(1f).testTag("ciacola-mm-unmatched-direction"),
                    enabled = editable,
                ) {
                    selectableItem(selected = own?.direction == null, onClick = { MagicMoveUnmatchedEdits.setDirection(controller, ref, null) }) {
                        Text("Transition ($inheritedDirName)", style = studioLabelStyle())
                    }
                    for (dir in directions) {
                        selectableItem(selected = own?.direction == dir, onClick = { MagicMoveUnmatchedEdits.setDirection(controller, ref, dir) }) {
                            Text(TimelineDisplayNames.humanizeId(dir), style = studioLabelStyle())
                        }
                    }
                }
            }
        }

        // Delay after the transition's own delay, before the stagger offset: its own, else the phase's.
        InspectorNumberField(
            label = "Delay",
            value = own?.delayMs ?: phase?.timing?.delayMs ?: 0,
            tag = "mm-unmatched-delay",
            editTarget = editTarget,
            enabled = editable,
            suffix = "ms",
            leading = { ModifiedDot(own?.delayMs != null, "Delay", "ciacola-mm-unmatched-delay", onReset = resetIf(editable) { MagicMoveUnmatchedEdits.setDelay(controller, ref, null, false) }) },
            onValueChange = { v, g -> MagicMoveUnmatchedEdits.setDelay(controller, ref, v, g) },
            onBeginGesture = { controller.beginGesture("Adjust $sideWord delay of $elementName") },
            onCommitGesture = { controller.commitActiveGesture() },
            textInputModifier = Modifier.studioTextInputFocus().trackAuthoringTextInputFocus(),
        )
        val spring = (own?.curve ?: phase?.curve) is Curve.Spring
        InspectorNumberField(
            label = "Duration",
            value = ref.trackPlan.durationMs,
            tag = "mm-unmatched-duration",
            editTarget = editTarget,
            enabled = editable && !spring,
            suffix = "ms",
            leading = { ModifiedDot(own?.durationMs != null, "Duration", "ciacola-mm-unmatched-duration", onReset = resetIf(editable) { MagicMoveUnmatchedEdits.setDuration(controller, ref, null, false) }) },
            onValueChange = { v, g -> MagicMoveUnmatchedEdits.setDuration(controller, ref, v, g) },
            onBeginGesture = { controller.beginGesture("Adjust $sideWord duration of $elementName") },
            onCommitGesture = { controller.commitActiveGesture() },
            textInputModifier = Modifier.studioTextInputFocus().trackAuthoringTextInputFocus(),
        )
        val easingLabel = MagicMoveEasingOptions.firstOrNull { it.second == own?.curve }?.first ?: "Custom"
        InspectorRow(
            "Easing",
            labelStyle = studioLabelStyle(),
            leading = { ModifiedDot(own?.curve != null, "Easing", "ciacola-mm-unmatched-easing", onReset = resetIf(editable) { MagicMoveUnmatchedEdits.setCurve(controller, ref, null, false) }) },
        ) {
            InspectorMenuComboBox(
                labelContent = { Text(easingLabel, style = studioLabelStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.weight(1f).testTag("ciacola-mm-unmatched-easing"),
                enabled = editable,
            ) {
                for ((label, curve) in MagicMoveEasingOptions) {
                    selectableItem(selected = label == easingLabel, onClick = { MagicMoveUnmatchedEdits.setCurve(controller, ref, curve, false) }) {
                        Text(label, style = studioLabelStyle())
                    }
                }
            }
        }

        // Its place in the transition's stagger: the offset after its delay (`stagger.manual` when hand-set).
        val manual = transition?.stagger?.manual?.containsKey(ref.nodeId) == true
        InspectorNumberField(
            label = "Stagger",
            // The pane keeps [ref] while a drag changes only its times: read the live start.
            value = (controller.liveTransitionRef(ref).trackPlan.startMs - ownBase).coerceAtLeast(0),
            tag = "mm-unmatched-stagger",
            editTarget = editTarget,
            enabled = editable && transition?.fadeUnmatched != false,
            suffix = "ms",
            leading = { ModifiedDot(manual, "Stagger offset", "ciacola-mm-unmatched-stagger", onReset = resetIf(editable) { controller.resetTransitionNodeManualDelay(ref.fromSlideId, ref.nodeId) }) },
            onValueChange = { v, g -> controller.setTransitionNodeManualDelay(ref.fromSlideId, ref.nodeId, v, useActiveGesture = g) },
            onBeginGesture = { controller.beginGesture("Adjust stagger offset of $elementName") },
            onCommitGesture = { controller.commitActiveGesture() },
            textInputModifier = Modifier.studioTextInputFocus().trackAuthoringTextInputFocus(),
        )
        val order = unmatchedOrder(controller, ref)
        if (order != null) {
            Text(
                text = "${ordinal(order.first)} of ${order.second} unmatched objects to ${if (exiting) "leave" else "arrive"}",
                style = studioCaptionStyle(),
                color = JewelTheme.globalColors.text.info,
                modifier = Modifier.fillMaxWidth().testTag("ciacola-mm-unmatched-order"),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            CompactTextButton(
                "Transition stagger",
                { controller.selectTransitionHeader(ref.fromSlideId, ref.toSlideId) },
                "ciacola-mm-unmatched-open-transition",
                editsDeck = false,
            )
            if (editable && MagicMoveUnmatchedEdits.hasOwnMotion(doc, theme, ref)) {
                CompactTextButton("Reset to transition", { MagicMoveUnmatchedEdits.resetToTransition(controller, ref) }, "ciacola-mm-unmatched-reset")
            }
        }
    }
}

private fun resetIf(editable: Boolean, reset: () -> Unit): (() -> Unit)? = if (editable) reset else null

/** `(position, count)` of [ref] among this boundary's unmatched bars on the same side, by start time. */
private fun unmatchedOrder(controller: DocumentTimelineController, ref: DocumentTimelineTrackRef.TransitionTrackBar): Pair<Int, Int>? {
    val side = controller.snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        .filter { it.fromSlideId == ref.fromSlideId && it.toSlideId == ref.toSlideId && it.trackPlan.kind == ref.trackPlan.kind }
        .sortedWith(compareBy({ it.trackPlan.startMs }, { it.trackId }))
    val index = side.indexOfFirst { it.trackId == ref.trackId }
    return if (index < 0 || side.size < 2) null else (index + 1) to side.size
}

private fun ordinal(n: Int): String = when {
    n % 100 in 11..13 -> "${n}th"
    n % 10 == 1 -> "${n}st"
    n % 10 == 2 -> "${n}nd"
    n % 10 == 3 -> "${n}rd"
    else -> "${n}th"
}

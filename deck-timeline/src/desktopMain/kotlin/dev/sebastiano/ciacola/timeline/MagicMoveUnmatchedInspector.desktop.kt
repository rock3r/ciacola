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
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.UnmatchedMotion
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
    // What the section shows, in one derived read: a drag on the element's bar moves only its start,
    // so it leaves this equal. The Stagger field and the order caption read the live plan by themselves.
    val facts by remember(controller, ref) { derivedStateOf { magicMoveUnmatchedFacts(controller, ref) } }
    val editable = !controller.store.isReadOnly
    val exiting = ref.isUnmatchedExit
    val own = facts.own
    val elementName = facts.elementName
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
        if (!facts.fadesUnmatched) {
            Text(
                text = "This transition cuts unmatched objects, so this element's effect and timing apply only once they fade.",
                style = studioCaptionStyle(),
                color = JewelTheme.globalColors.text.info,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // Effect: its own, else the transition's (a named effect or the fade).
        val inheritedEffect = facts.transitionEffect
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
            val inheritedDir = facts.transitionDirection?.takeIf { it in directions }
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
            value = facts.delayMs,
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
        InspectorNumberField(
            label = "Duration",
            value = ref.trackPlan.durationMs,
            tag = "mm-unmatched-duration",
            editTarget = editTarget,
            enabled = editable && !facts.isSpring,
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

        MagicMoveUnmatchedStaggerField(
            controller = controller,
            ref = ref,
            elementName = elementName,
            editTarget = editTarget,
            manual = facts.hasManualOffset,
            editable = editable,
            enabled = editable && facts.fadesUnmatched,
        )
        MagicMoveUnmatchedOrder(controller, ref)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            CompactTextButton(
                "Transition stagger",
                { controller.selectTransitionHeader(ref.fromSlideId, ref.toSlideId) },
                "ciacola-mm-unmatched-open-transition",
                editsDeck = false,
            )
            if (editable && facts.hasOwnMotion) {
                CompactTextButton("Reset to transition", { MagicMoveUnmatchedEdits.resetToTransition(controller, ref) }, "ciacola-mm-unmatched-reset")
            }
        }
    }
}

/**
 * The element's place in the transition's stagger: the offset after its delay (`stagger.manual` when
 * hand-set). A drag on the element's bar changes it, so the field reads the live plan and document,
 * and it alone recomposes.
 */
@Composable
private fun MagicMoveUnmatchedStaggerField(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.TransitionTrackBar,
    elementName: String,
    editTarget: String,
    manual: Boolean,
    editable: Boolean,
    enabled: Boolean,
) {
    val offsetMs by remember(controller, ref) {
        derivedStateOf {
            val ownBase = MagicMoveUnmatchedEdits.ownBaseDelayMs(controller.store.document, controller.activeThemeName, ref)
            (controller.liveTransitionRef(ref).trackPlan.startMs - ownBase).coerceAtLeast(0)
        }
    }
    InspectorNumberField(
        label = "Stagger",
        value = offsetMs,
        tag = "mm-unmatched-stagger",
        editTarget = editTarget,
        enabled = enabled,
        suffix = "ms",
        leading = { ModifiedDot(manual, "Stagger offset", "ciacola-mm-unmatched-stagger", onReset = resetIf(editable) { controller.resetTransitionNodeManualDelay(ref.fromSlideId, ref.nodeId) }) },
        onValueChange = { v, g -> controller.setTransitionNodeManualDelay(ref.fromSlideId, ref.nodeId, v, useActiveGesture = g) },
        onBeginGesture = { controller.beginGesture("Adjust stagger offset of $elementName") },
        onCommitGesture = { controller.commitActiveGesture() },
        textInputModifier = Modifier.studioTextInputFocus().trackAuthoringTextInputFocus(),
    )
}

/** Where the element comes among the unmatched objects on its side. It recomposes only when that place changes. */
@Composable
private fun MagicMoveUnmatchedOrder(controller: DocumentTimelineController, ref: DocumentTimelineTrackRef.TransitionTrackBar) {
    val order by remember(controller, ref) { derivedStateOf { unmatchedOrder(controller, ref) } }
    val (position, count) = order ?: return
    Text(
        text = "${ordinal(position)} of $count unmatched objects to ${if (ref.isUnmatchedExit) "leave" else "arrive"}",
        style = studioCaptionStyle(),
        color = JewelTheme.globalColors.text.info,
        modifier = Modifier.fillMaxWidth().testTag("ciacola-mm-unmatched-order"),
    )
}

/** What the Unmatched element section shows, apart from its stagger offset and its order. */
@Immutable
private data class MagicMoveUnmatchedFacts(
    val elementName: String,
    /** The element's own motion on this side, or `null` when it follows the transition. */
    val own: UnmatchedMotion?,
    val fadesUnmatched: Boolean,
    val transitionEffect: String?,
    val transitionDirection: String?,
    /** The delay before the stagger offset: the element's own, else the phase's. */
    val delayMs: Int,
    val isSpring: Boolean,
    val hasManualOffset: Boolean,
    val hasOwnMotion: Boolean,
)

private fun magicMoveUnmatchedFacts(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.TransitionTrackBar,
): MagicMoveUnmatchedFacts {
    val doc = controller.store.document
    val theme = controller.activeThemeName
    val transition = MagicMoveElementEdits.effectiveTransition(doc, theme, ref.fromSlideId)
    val own = MagicMoveUnmatchedEdits.motion(doc, ref)
    val phase = MagicMoveUnmatchedEdits.phase(doc, theme, ref)
    return MagicMoveUnmatchedFacts(
        elementName = stageNodeName(controller, ref.unmatchedSlideId, ref.nodeId),
        own = own,
        fadesUnmatched = transition?.fadeUnmatched != false,
        transitionEffect = MagicMoveUnmatchedEdits.transitionEffect(transition, ref),
        transitionDirection = transition?.direction,
        delayMs = own?.delayMs ?: phase?.timing?.delayMs ?: 0,
        isSpring = (own?.curve ?: phase?.curve) is Curve.Spring,
        hasManualOffset = transition?.stagger?.manual?.containsKey(ref.nodeId) == true,
        hasOwnMotion = MagicMoveUnmatchedEdits.hasOwnMotion(doc, theme, ref),
    )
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

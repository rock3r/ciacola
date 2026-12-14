package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.ui.InspectorChoiceControl
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.InspectorRowDefaults
import dev.sebastiano.ciacola.ui.InspectorSection
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

/** How a text node morphs when its text changes: as one block, or piece by piece. */
internal enum class TextMorphByOption(val label: String, val by: MorphBy?) {
    Whole("Whole", null),
    Paragraph("Paragraph", MorphBy.Paragraph),
    Word("Word", MorphBy.Word),
    Character("Character", MorphBy.Character),
    Line("Line", MorphBy.Line),
    ;

    companion object {
        fun of(by: MorphBy?): TextMorphByOption = entries.first { it.by == by }
    }
}

/**
 * Sets how the text node [nodeId] on [slideId] morphs (`text.morph.by`), as one undo step. Whole
 * removes the morph. Another choice keeps the morph's stagger and phases and changes only its unit.
 */
internal fun DocumentTimelineController.setTextMorphBy(slideId: String, nodeId: String, option: TextMorphByOption): Boolean {
    val label = if (option.by == null) "Morph text as a whole" else "Morph text by ${option.label.lowercase()}"
    return applyDocumentMutation(label, useActiveGesture = false) { doc ->
        DocumentTimelineMutationSupport.updateNodeOnSlide(doc, slideId, nodeId) { node ->
            val text = node.text ?: return@updateNodeOnSlide node
            val nextMorph = option.by?.let { by -> (text.morph ?: TextMorphSpec()).copy(by = by) }
            if (nextMorph == text.morph) node else node.copy(text = text.copy(morph = nextMorph))
        }
    }
}

/**
 * The Animate pane's Morph section for a selected text node (#596). It shows whether or not the
 * node has an animation. It holds Morph by, and once a morph is set, the morph phases of the
 * selected text change (or of the node's first one when no text change is selected).
 */
@Composable
internal fun TextMorphInspectorSection(
    controller: DocumentTimelineController,
    slideId: String,
    nodeId: String,
    activeTrackRef: DocumentTimelineTrackRef?,
) {
    val node = DocumentTimelineMutationSupport.findNodeOnSlide(controller.store.document, slideId, nodeId) ?: return
    val text = node.text ?: return
    val current = TextMorphByOption.of(text.morph?.by)
    // Line has no button of its own: it shows only on a node that already morphs by line.
    val options = TextMorphByOption.entries.filter { it != TextMorphByOption.Line || it == current }

    InspectorSection(title = "Morph", testTag = "ciacola-animate-section-text-morph") {
        InspectorRow("Morph by", labelStyle = studioLabelStyle()) {
            InspectorChoiceControl(
                options = options,
                selected = current,
                label = { it.label },
                onSelect = { controller.setTextMorphBy(slideId, nodeId, it) },
                modifier = Modifier.weight(1f),
                controlTag = "ciacola-animate-text-morph-by",
                tag = { "ciacola-animate-text-morph-by-${it.name.lowercase()}" },
                textStyle = studioLabelStyle(),
                segmentedButtonStyle = rememberCompactSegmentedStyle(),
            )
        }
        val morphRef = textMorphTrackRef(controller, slideId, nodeId, activeTrackRef)
            ?.takeIf { controller.currentTextMorphSpec(it) != null }
        if (morphRef != null) {
            if (morphRef != activeTrackRef) {
                val beat = (node.builds.getOrNull(morphRef.buildIndex) as? Build.Change)?.beat
                if (beat != null) MorphCaption("Phases of the text change in ${TimelineDisplayNames.beatLabel(beat)}")
            }
            TextMorphPhasesEditor(controller, morphRef)
        } else if (text.morph != null) {
            MorphCaption("Phases show once a Build Step changes this text.")
        }
    }
}

@Composable
private fun MorphCaption(text: String) {
    Text(
        text = text,
        style = studioCaptionStyle(),
        color = JewelTheme.globalColors.text.info,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = InspectorRowDefaults.LabelInset)
            .testTag("ciacola-animate-text-morph-caption"),
    )
}

/** The selected text change of the node, else its first one; null when its text never changes. */
private fun textMorphTrackRef(
    controller: DocumentTimelineController,
    slideId: String,
    nodeId: String,
    activeTrackRef: DocumentTimelineTrackRef?,
): DocumentTimelineTrackRef.SlideBuildTrack? {
    (activeTrackRef as? DocumentTimelineTrackRef.SlideBuildTrack)
        ?.takeIf { it.isTextMorph && it.slideId == slideId && it.nodeId == nodeId }
        ?.let { return it }
    return controller.snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .filter { it.isTextMorph && it.slideId == slideId && it.nodeId == nodeId }
        .minByOrNull { it.buildIndex }
}

/** Exit, move and enter timing of a text morph: one bar per phase, edited in place. */
@Composable
internal fun TextMorphPhasesEditor(controller: DocumentTimelineController, trackRef: DocumentTimelineTrackRef) {
    InteractivePhaseBarsEditor(
        resolvedPhases = controller.resolvedTextMorphPhases(trackRef),
        tagPrefix = "text-morph",
        onBeginGesture = { phase -> controller.beginGesture("Adjust text morph ${phase.name.lowercase()} phase") },
        onCommitGesture = { controller.commitActiveGesture() },
        onCancelGesture = { controller.cancelActiveGesture() },
        onPhaseUpdated = { phase, delayMs, durationMs, curve, inGesture ->
            controller.updateTextMorphPhaseTiming(
                ref = trackRef,
                phase = phase,
                delayMs = delayMs,
                durationMs = durationMs,
                curve = curve,
                useActiveGesture = inGesture,
            )
        },
        selectedPhase = controller.selectedMorphPhase?.takeIf { it.first == trackRef.trackId }?.second,
        onPhaseSelected = { phase -> controller.selectedMorphPhase = trackRef.trackId to phase },
        onCurvePresetPicked = { controller.playPickedCurve(trackRef) },
    )
}

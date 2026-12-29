package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SnapshotMutationPolicy
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.MorphDigits
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.timeline.DocumentTimelineMutationSupport.pruneIfDefault
import dev.sebastiano.ciacola.ui.InspectorChoiceControl
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.InspectorRowDefaults
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.Text
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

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
 * This morph cut into pieces by [by]. The hand-set starts of the old pieces go: their addresses name
 * pieces that are gone, or by chance other ones, as the letter `a` for the word `a`. The rest stays.
 */
internal fun TextMorphSpec.withUnit(by: MorphBy): TextMorphSpec =
    if (by == this.by) this else copy(by = by, stagger = stagger?.copy(manual = emptyMap())?.pruneIfDefault())

/**
 * Sets how the text node [nodeId] on [slideId] morphs (`text.morph.by`), as one undo step. Whole
 * removes the morph. Another choice keeps the morph's stagger and phases and changes only its unit.
 * The hand-set starts of the old pieces go ([withUnit]).
 *
 * Morph by is one value for the whole node, so the node's Build Steps stop overriding it: a
 * `set.text.morph.by` patch is dropped, and a Build Step's own morph takes the new unit. Without
 * this, an older override (for example one written for a single Build Step) would keep its unit.
 * The same goes for a Magic Move whose timing for this text was edited ([withTransitionMorphUnits]).
 */
internal fun DocumentTimelineController.setTextMorphBy(slideId: String, nodeId: String, option: TextMorphByOption): Boolean {
    val label = if (option.by == null) "Morph text as a whole" else "Morph text by ${option.label.lowercase()}"
    return applyDocumentMutation(label, useActiveGesture = false) { doc ->
        val updated = DocumentTimelineMutationSupport.updateNodeOnSlide(doc, slideId, nodeId) { node ->
            val text = node.text ?: return@updateNodeOnSlide node
            val nextMorph = option.by?.let { by -> (text.morph ?: TextMorphSpec()).withUnit(by) }
            val nextBuilds = node.builds.map { build ->
                if (build !is Build.Change) return@map build
                // A Build Step's own morph always names a unit. Whole morphs by the default unit.
                val buildMorph = build.morph?.withUnit(option.by ?: TextMorphSpec().by)
                build.copy(set = withoutMorphOverride(build.set, whole = option.by == null), morph = buildMorph)
            }
            val next = node.copy(text = text.copy(morph = nextMorph), builds = nextBuilds)
            if (next == node) node else next
        }
        if (updated == doc) doc else withTransitionMorphUnits(before = doc, after = updated)
    }
}

/**
 * Sets whether the numbers in the text node [nodeId] on [slideId] roll when its text changes
 * (`text.morph.digits`), as one undo step. As with [setTextMorphBy], it is one value for the whole
 * node, so Build Steps and Magic Moves with a morph of their own take it too.
 */
internal fun DocumentTimelineController.setTextMorphDigits(slideId: String, nodeId: String, roll: Boolean): Boolean {
    val digits = MorphDigits.Odometer.takeIf { roll }
    return applyDocumentMutation(if (roll) "Roll numbers" else "Stop rolling numbers", useActiveGesture = false) { doc ->
        val updated = DocumentTimelineMutationSupport.updateNodeOnSlide(doc, slideId, nodeId) { node ->
            val text = node.text ?: return@updateNodeOnSlide node
            val nextMorph = if (roll) (text.morph ?: TextMorphSpec()).copy(digits = digits) else text.morph?.copy(digits = null)
            val nextBuilds = node.builds.map { build ->
                if (build !is Build.Change) return@map build
                build.copy(set = withoutMorphKey(build.set, "digits"), morph = build.morph?.copy(digits = digits))
            }
            val next = node.copy(text = text.copy(morph = nextMorph), builds = nextBuilds)
            if (next == node) node else next
        }
        if (updated == doc) doc else withTransitionMorphUnits(before = doc, after = updated)
    }
}

/** [set] without `text.morph.`[key]. An object that this leaves empty goes too. */
private fun withoutMorphKey(set: JsonObject, key: String): JsonObject {
    val text = set["text"] as? JsonObject ?: return set
    val morph = text["morph"] as? JsonObject ?: return set
    if (key !in morph) return set
    val nextMorph = morph - key
    val nextText = if (nextMorph.isEmpty()) text - "morph" else text + ("morph" to JsonObject(nextMorph))
    return JsonObject(if (nextText.isEmpty()) set - "text" else set + ("text" to JsonObject(nextText)))
}

/** Whether the numbers of [node] roll in the text change at [buildIndex], or in any change when it is `null`. */
private fun rollsDigits(node: NodeSpec, buildIndex: Int?): Boolean {
    val build = buildIndex?.let { node.builds.getOrNull(it) } as? Build.Change
    val morph = if (buildIndex == null || build == null) {
        node.text?.morph
    } else {
        build.morph
            ?: JsonMergePatch.resolveNodeAfterBuild(node, buildIndex).text?.morph
            ?: JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex).text?.morph
    }
    return morph?.digits == MorphDigits.Odometer
}

/**
 * [set] without the morph override that would fight the node's Morph by. For a unit, only
 * `text.morph.by` goes, and the step keeps its other morph settings. For [whole], the whole
 * `text.morph` object goes: any morph object left behind would resolve to a default Word morph and
 * bring pieces back. A `text.morph: null` override already means Whole, so [whole] keeps it.
 */
private fun withoutMorphOverride(set: JsonObject, whole: Boolean): JsonObject {
    val text = set["text"] as? JsonObject ?: return set
    val morph = text["morph"] ?: return set
    val nextText = when {
        whole && morph is JsonObject -> JsonObject(text - "morph")
        morph is JsonObject && "by" in morph -> {
            val rest = morph - "by"
            JsonObject(if (rest.isEmpty()) text - "morph" else text + ("morph" to JsonObject(rest)))
        }
        morph is JsonNull && !whole -> JsonObject(text - "morph")
        else -> return set
    }
    // An empty `set` is a valid Build Step that changes nothing, so the step stays in place.
    return if (nextText.isNotEmpty()) JsonObject(set + ("text" to nextText)) else JsonObject(set - "text")
}

/**
 * The Morph by choice that takes effect for [node]: the node's own one, unless the text change at
 * [buildIndex] morphs by another unit (a Build Step override, as the timeline plans it).
 */
internal fun effectiveTextMorphOption(node: NodeSpec, buildIndex: Int?): TextMorphByOption {
    val base = node.text?.morph?.by
    val index = buildIndex ?: return TextMorphByOption.of(base)
    val build = node.builds.getOrNull(index) as? Build.Change ?: return TextMorphByOption.of(base)
    val planned = build.morph
        ?: JsonMergePatch.resolveNodeAfterBuild(node, index).text?.morph
        ?: JsonMergePatch.resolveNodeBeforeBuild(node, index).text?.morph
        ?: TextMorphSpec()
    // Whole morphs a text change by the default unit, so that unit still reads as Whole.
    return if (planned.by == (base ?: TextMorphSpec().by)) TextMorphByOption.of(base) else TextMorphByOption.of(planned.by)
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
    // One derived read: a bar drag moves builds but changes nothing this section shows.
    val facts by remember(controller, slideId, nodeId, activeTrackRef) {
        derivedStateOf(TextMorphFactsPolicy) { textMorphFacts(controller, slideId, nodeId, activeTrackRef) }
    }
    val (current, morphRef, captionBeat, hasMorph, rollsDigits, hasDigits) = facts ?: return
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
        if (hasDigits || rollsDigits) {
            CheckboxRow(
                text = "Roll numbers like an odometer",
                checked = rollsDigits,
                onCheckedChange = { controller.setTextMorphDigits(slideId, nodeId, it) },
                enabled = LocalInspectorEnabled.current,
                textStyle = studioLabelStyle(),
                modifier = Modifier.testTag("ciacola-animate-text-morph-digits"),
            )
        }
        if (morphRef != null) {
            if (captionBeat != null) MorphCaption("Phases of the text change in ${TimelineDisplayNames.beatLabel(captionBeat)}")
            TextMorphPhasesEditor(controller, morphRef)
        } else if (hasMorph) {
            MorphCaption("Phases show once a Build Step changes this text.")
        }
    }
}

/** What the Morph section shows for a text node: its Morph by, the text change whose phases it edits, and a caption. */
private data class TextMorphFacts(
    val current: TextMorphByOption,
    val morphRef: DocumentTimelineTrackRef.SlideBuildTrack?,
    val captionBeat: Int?,
    val hasMorph: Boolean,
    val rollsDigits: Boolean,
    val hasDigits: Boolean,
)

private fun textMorphFacts(
    controller: DocumentTimelineController,
    slideId: String,
    nodeId: String,
    activeTrackRef: DocumentTimelineTrackRef?,
): TextMorphFacts? {
    val node = DocumentTimelineMutationSupport.findNodeOnSlide(controller.store.document, slideId, nodeId) ?: return null
    val text = node.text ?: return null
    val morphRef = textMorphTrackRef(controller, slideId, nodeId, activeTrackRef)
        ?.takeIf { controller.currentTextMorphSpec(it) != null }
    val captionBeat = morphRef?.takeIf { it != activeTrackRef }?.let { (node.builds.getOrNull(it.buildIndex) as? Build.Change)?.beat }
    return TextMorphFacts(
        current = effectiveTextMorphOption(node, morphRef?.buildIndex),
        morphRef = morphRef,
        captionBeat = captionBeat,
        hasMorph = text.morph != null,
        rollsDigits = rollsDigits(node, morphRef?.buildIndex),
        hasDigits = hasDigits(node),
    )
}

/** Whether [node] shows a number on any Build Step: a text can get its first number from a text change. */
private fun hasDigits(node: NodeSpec): Boolean {
    fun NodeSpec.showsDigit() = text?.value?.plainText.orEmpty().any { it in '0'..'9' }
    return node.showsDigit() || node.builds.withIndex().any { (index, build) ->
        build is Build.Change && "text" in build.set && JsonMergePatch.resolveNodeAfterBuild(node, index).showsDigit()
    }
}

/** Keeps the Morph section's facts while only the text change's times differ. */
private object TextMorphFactsPolicy : SnapshotMutationPolicy<TextMorphFacts?> {
    override fun equivalent(a: TextMorphFacts?, b: TextMorphFacts?): Boolean =
        a == b || (a != null && b != null && a.copy(morphRef = b.morphRef) == b && sameIgnoringBuildTimes(a.morphRef, b.morphRef))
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
    var first: DocumentTimelineTrackRef.SlideBuildTrack? = null
    for (ref in controller.snapshot.trackRefsByTrackId.values) {
        if (ref !is DocumentTimelineTrackRef.SlideBuildTrack || !ref.isTextMorph || ref.slideId != slideId || ref.nodeId != nodeId) continue
        if (first == null || ref.buildIndex < first.buildIndex) first = ref
    }
    return first
}

/** Exit, move and enter timing of a text morph: one bar per phase, edited in place. */
@Composable
internal fun TextMorphPhasesEditor(controller: DocumentTimelineController, trackRef: DocumentTimelineTrackRef) {
    val edited = controller.editedTimings.of(trackRef)
    InteractivePhaseBarsEditor(
        resolvedPhases = controller.resolvedTextMorphPhases(trackRef),
        tagPrefix = "text-morph",
        onBeginGesture = { phase -> controller.beginGesture("Adjust text morph ${phase.name.lowercase()} phase") },
        onCommitGesture = { controller.commitActiveGesture() },
        onCancelGesture = { controller.cancelActiveGesture() },
        onPhaseUpdated = { phase, delayMs, durationMs, curve, inGesture ->
            controller.editTiming(edited) { now ->
                controller.updateTextMorphPhaseTiming(
                    ref = now,
                    phase = phase,
                    delayMs = delayMs,
                    durationMs = durationMs,
                    curve = curve,
                    useActiveGesture = inGesture,
                )
            }
        },
        selectedPhase = controller.selectedMorphPhase?.takeIf { it.first == trackRef.trackId }?.second,
        onPhaseSelected = { phase -> controller.selectedMorphPhase = trackRef.trackId to phase },
        onCurvePresetPicked = { controller.playPickedCurve(trackRef) },
        editTarget = edited,
    )
}

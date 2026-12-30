package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.LoopConfigSpec
import dev.sebastiano.ciacola.document.LoopStartAnchor
import dev.sebastiano.ciacola.document.LoopStartSpec
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import org.jetbrains.jewel.ui.component.Text

/** `loopConfigs[loopId].start` edits: when a loop starts on its slide. */
internal object DocumentTimelineLoopStartEdits {
    /** Sets the loop's start; `null` or the original timing drops it, and a config left at defaults. */
    fun withLoopStart(doc: DeckDocument, loopId: String, start: LoopStartSpec?): DeckDocument {
        val normalized = start
            ?.let { it.copy(delayMs = it.effectiveDelayMs, beat = it.anchorBeat) }
            ?.takeUnless { it.isDefault }
        val prev = doc.loopConfigs[loopId] ?: LoopConfigSpec()
        if (prev.start == normalized) return doc
        val next = prev.copy(start = normalized)
        val updated = LinkedHashMap(doc.loopConfigs)
        if (next.isDefault) updated.remove(loopId) else updated[loopId] = next
        return doc.copy(loopConfigs = updated)
    }
}

internal fun DocumentTimelineController.setLoopStart(
    loopId: String,
    start: LoopStartSpec?,
    useActiveGesture: Boolean = false,
): Boolean = applyDocumentMutation("Set loop start", useActiveGesture) { doc ->
    DocumentTimelineLoopStartEdits.withLoopStart(doc, loopId, start)
}

internal fun loopStartAnchorLabel(anchor: LoopStartAnchor): String = when (anchor) {
    LoopStartAnchor.Slide -> "With the slide"
    LoopStartAnchor.TransitionEnd -> "After the transition"
    LoopStartAnchor.Beat -> "At a Build Step"
}

/** Start anchor, Build Step (for a Build Step anchor), and delay rows of the Loop pane. */
@Composable
internal fun LoopStartRows(controller: DocumentTimelineController, ref: DocumentTimelineTrackRef.LoopTrackBar) {
    val start = ref.start ?: LoopStartSpec()
    val enabled = LocalInspectorEnabled.current
    InspectorRow("Start", labelStyle = studioLabelStyle()) {
        InspectorMenuComboBox(
            labelContent = { Text(loopStartAnchorLabel(start.after), style = studioLabelStyle()) },
            enabled = enabled,
            modifier = Modifier.weight(1f).testTag("ciacola-loop-start-anchor-${ref.loopId}"),
            content = {
                for (anchor in LoopStartAnchor.entries) {
                    selectableItem(
                        selected = anchor == start.after,
                        onClick = {
                            val beat = if (anchor == LoopStartAnchor.Beat) start.beat ?: 0 else null
                            controller.setLoopStart(ref.loopId, start.copy(after = anchor, beat = beat))
                        },
                    ) { Text(loopStartAnchorLabel(anchor), style = studioLabelStyle()) }
                }
            },
        )
    }
    if (start.after == LoopStartAnchor.Beat) {
        // Build Steps of the slide where the loop starts (its first slide for a shared loop).
        val beatCount = controller.store.document.slides.firstOrNull { it.id == ref.slideId }?.beats?.size?.coerceAtLeast(1) ?: 1
        val beat = (start.anchorBeat ?: 0).coerceAtMost(beatCount - 1)
        InspectorRow("Build Step", labelStyle = studioLabelStyle()) {
            InspectorMenuComboBox(
                labelContent = { Text(TimelineDisplayNames.beatLabel(beat), style = studioLabelStyle()) },
                enabled = enabled,
                modifier = Modifier.weight(1f).testTag("ciacola-loop-start-beat-${ref.loopId}"),
                content = {
                    for (index in 0 until beatCount) {
                        selectableItem(
                            selected = index == beat,
                            onClick = { controller.setLoopStart(ref.loopId, start.copy(beat = index)) },
                        ) { Text(TimelineDisplayNames.beatLabel(index), style = studioLabelStyle()) }
                    }
                },
            )
        }
    }
    InspectorNumberField(
        label = "Delay",
        value = start.delayMs.toInt(),
        step = 50,
        range = 0..MAX_LOOP_START_DELAY_MS.toInt(),
        tag = "loop-start-delay",
        editTarget = ref.loopId,
        onValueChange = { v, inGesture ->
            controller.setLoopStart(ref.loopId, start.copy(delayMs = v.toLong()), useActiveGesture = inGesture)
        },
        onBeginGesture = { controller.beginGesture("Adjust loop start delay ${ref.label}") },
        onCommitGesture = { controller.commitActiveGesture() },
        suffix = "ms",
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        textInputModifier = Modifier.studioTextInputFocus(),
    )
}

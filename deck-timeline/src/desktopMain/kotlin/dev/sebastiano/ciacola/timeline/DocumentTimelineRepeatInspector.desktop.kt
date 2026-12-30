package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorRowDefaults
import dev.sebastiano.ciacola.ui.MIN_FIELD_WIDTH
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.Text

/** `repeat` and `autoReverse` edits on an emphasis build. */
internal object DocumentTimelineRepeatEdits {
    const val MAX_COUNT: Int = 99

    /** Iterations shown in the count field: a loop or a single pass reads `1`. */
    fun count(build: Build.Emphasis): Int = (build.repeat as? BuildRepeat.Count)?.times?.coerceAtLeast(1) ?: 1

    /** Sets `repeat` on the emphasis build; a single pass removes the field. */
    fun setRepeat(doc: DeckDocument, slideId: String, nodeId: String, buildIndex: Int, repeat: BuildRepeat?): DeckDocument {
        val normalized = repeat?.takeUnless { it is BuildRepeat.Count && it.times <= 1 }
        return updateEmphasis(doc, slideId, nodeId, buildIndex) { it.copy(repeat = normalized) }
    }

    fun setAutoReverse(doc: DeckDocument, slideId: String, nodeId: String, buildIndex: Int, autoReverse: Boolean): DeckDocument =
        updateEmphasis(doc, slideId, nodeId, buildIndex) { it.copy(autoReverse = autoReverse) }

    private fun updateEmphasis(
        doc: DeckDocument,
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        transform: (Build.Emphasis) -> Build.Emphasis,
    ): DeckDocument = DocumentTimelineMutationSupport.updateNodeOnSlide(doc, slideId, nodeId) { node ->
        val build = node.builds.getOrNull(buildIndex) as? Build.Emphasis ?: return@updateNodeOnSlide node
        val builds = node.builds.toMutableList()
        builds[buildIndex] = transform(build)
        node.copy(builds = builds)
    }
}

internal fun DocumentTimelineController.setBuildRepeat(
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
    repeat: BuildRepeat?,
    useActiveGesture: Boolean = false,
): Boolean = applyDocumentMutation(if (repeat == BuildRepeat.Loop) "Loop animation" else "Set animation repeat", useActiveGesture) { doc ->
    DocumentTimelineRepeatEdits.setRepeat(doc, ref.slideId, ref.nodeId, ref.buildIndex, repeat)
}

internal fun DocumentTimelineController.setBuildAutoReverse(
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
    autoReverse: Boolean,
): Boolean = applyDocumentMutation(if (autoReverse) "Auto-reverse animation" else "Stop auto-reverse", useActiveGesture = false) { doc ->
    DocumentTimelineRepeatEdits.setAutoReverse(doc, ref.slideId, ref.nodeId, ref.buildIndex, autoReverse)
}

/**
 * `Repeat` section of the Animate inspector for an emphasis build: how many times it plays, a
 * loop while its beat is held, and auto-reverse. Shows nothing for other builds.
 */
@Composable
internal fun BuildRepeatInspectorSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
) {
    // The node without its builds' delays, so a bar drag recomposes nothing here.
    val node = rememberInspectedNode(controller, ref.slideId, ref.nodeId) ?: return
    val build = node.builds.getOrNull(ref.buildIndex) as? Build.Emphasis ?: return
    val readOnly = controller.store.isReadOnly
    val loops = build.repeat == BuildRepeat.Loop
    // The document keeps no count for a loop: the last one shown here is the one that comes back after it.
    var lastCount by remember(ref.trackId) { mutableStateOf(1) }
    SideEffect { if (!loops) lastCount = DocumentTimelineRepeatEdits.count(build) }
    val edited = controller.editedTimings.of(ref)
    InspectorSection(title = "Repeat", testTag = "ciacola-animate-section-track-repeat") {
        InspectorNumberField(
            label = "Times",
            value = if (loops) lastCount else DocumentTimelineRepeatEdits.count(build),
            onValueChange = { v, g -> controller.editTiming(edited) { controller.setBuildRepeat(it, BuildRepeat.Count(v), useActiveGesture = g) } },
            tag = "track-repeat-count",
            editTarget = edited,
            step = 1,
            range = 1..DocumentTimelineRepeatEdits.MAX_COUNT,
            enabled = !readOnly && !loops,
            onBeginGesture = { controller.beginGesture("Set animation repeat") },
            onCommitGesture = { controller.commitActiveGesture() },
            // The label starts where the checkboxes below start, and the field is as wide as a short
            // count needs rather than the whole row.
            leading = null,
            modifier = Modifier.width(InspectorRowDefaults.LabelWidth + InspectorRowDefaults.Gap + MIN_FIELD_WIDTH),
            textInputModifier = Modifier.studioTextInputFocus(),
        )
        CheckboxRow(
            text = "Loop while the Build Step is held",
            checked = loops,
            onCheckedChange = { on -> controller.setBuildRepeat(ref, if (on) BuildRepeat.Loop else BuildRepeat.Count(lastCount)) },
            enabled = !readOnly,
            textStyle = studioLabelStyle(),
            modifier = Modifier.testTag("ciacola-track-repeat-loop"),
        )
        CheckboxRow(
            text = "Auto-reverse",
            checked = build.autoReverse,
            onCheckedChange = { on -> controller.setBuildAutoReverse(ref, on) },
            enabled = !readOnly,
            textStyle = studioLabelStyle(),
            modifier = Modifier.testTag("ciacola-track-repeat-auto-reverse"),
        )
        Text(
            text = if (loops) {
                "Counts as one iteration for timing and export; keeps playing while the Build Step is held live."
            } else {
                "Auto-reverse plays each iteration forward, then mirrored back."
            },
            style = studioCaptionStyle(),
            color = JewelTheme.globalColors.text.normal.copy(alpha = 0.78f),
        )
    }
}

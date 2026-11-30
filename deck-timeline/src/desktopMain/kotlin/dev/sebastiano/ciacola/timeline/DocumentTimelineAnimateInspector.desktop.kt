package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.ui.InspectorRow
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.SegmentedControl
import org.jetbrains.jewel.ui.component.SegmentedControlButtonData
import org.jetbrains.jewel.ui.component.styling.SegmentedControlButtonMetrics
import org.jetbrains.jewel.ui.component.styling.SegmentedControlButtonStyle
import org.jetbrains.jewel.ui.theme.segmentedControlButtonStyle
import org.jetbrains.jewel.ui.component.Slider
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

/** Body of the `Animate` tab: follows the timeline selection (beat, transition, track, loop). */
@Composable
internal fun DocumentTimelineRightInspector(
    controller: DocumentTimelineController,
) {
    when (val sel = controller.selection) {
        DocumentTimelineSelection.None -> {
            // A node selected on stage with no specific track: show that node's builds.
            val nodeRef = stageNodeTrackRef(controller)
            val outgoingTransition = if (nodeRef == null && controller.highlightedNodeId == null) {
                controller.snapshot.transitionHeaders.firstOrNull {
                    it.fromSceneIndex == controller.currentPresentedSceneIndex
                }
            } else {
                null
            }
            when {
                nodeRef != null -> SelectedTrackInspectorSection(controller = controller, ref = nodeRef)
                controller.highlightedNodeId != null -> {
                    Text(
                        text = "This element has no builds yet. Add a build in the timeline to animate it.",
                        style = studioLabelStyle(),
                        color = JewelTheme.globalColors.text.normal,
                        modifier = Modifier.testTag("ciacola-animate-node-no-builds"),
                    )
                    BuildClipboardRow(controller)
                }
                outgoingTransition != null -> DocumentMotionStaggerInspector(
                    controller = controller,
                    selection = DocumentTimelineSelection.TransitionHeader(
                        fromSlideId = outgoingTransition.fromSlideId,
                        toSlideId = outgoingTransition.toSlideId,
                    ),
                )
                else -> Text(
                    text = "Select an element on stage, or a build, transition or track in the timeline, to edit its motion.",
                    style = studioLabelStyle(),
                    color = JewelTheme.globalColors.text.normal,
                    modifier = Modifier.testTag("ciacola-animate-empty"),
                )
            }
        }
        is DocumentTimelineSelection.BeatHeader,
        is DocumentTimelineSelection.TransitionHeader,
        -> DocumentMotionStaggerInspector(controller = controller, selection = sel)
        is DocumentTimelineSelection.Loop -> {
            val ref = controller.snapshot.trackRefsByTrackId["doc:loop:${sel.loopId}"]
                as? DocumentTimelineTrackRef.LoopTrackBar ?: return
            LoopPeriodInspectorSection(controller = controller, ref = ref)
        }
        is DocumentTimelineSelection.Track -> {
            val ref = controller.snapshot.trackRefsByTrackId[sel.trackId] ?: return
            SelectedTrackInspectorSection(controller = controller, ref = ref)
        }
    }
}

/** First timeline track of the stage-selected (highlighted) node on the presented slide, if any. */
internal fun stageNodeTrackRef(controller: DocumentTimelineController): DocumentTimelineTrackRef? {
    val nodeId = controller.highlightedNodeId ?: return null
    val slideId = controller.currentPresentedSlideId ?: return null
    return DocumentTimelineSelectionSupport
        .trackIdsForNode(controller.snapshot, slideId, nodeId, controller.currentPresentedBeatIndex)
        .firstNotNullOfOrNull { controller.snapshot.trackRefsByTrackId[it] }
}

/** Title + caption header for the `Animate` tab, with the raw id only in the tooltip. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AnimateInspectorHeader(title: String, caption: String?, rawId: String, tag: String) {
    Tooltip(tooltip = { Text(rawId) }) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp).testTag(tag)) {
            Text(title, style = studioTitleStyle(), color = JewelTheme.globalColors.text.normal, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (caption != null) {
                Text(
                    caption,
                    style = studioCaptionStyle(),
                    color = JewelTheme.globalColors.text.normal.copy(alpha = 0.78f),
                    maxLines = 1,
                    modifier = Modifier.testTag("$tag-caption"),
                )
            }
        }
    }
}

/** Section overflow `…` menu (destructive actions live here, never next to the curve fields). */
@Composable
internal fun SectionOverflowMenu(tag: String, items: List<Triple<String, String, () -> Unit>>) {
    if (items.isEmpty()) return
    var open by remember(tag) { mutableStateOf(false) }
    Box {
        CompactTextButton("…", { open = !open }, "ciacola-animate-overflow-$tag")
        if (open) {
            PopupMenu(
                onDismissRequest = {
                    open = false
                    true
                },
                horizontalAlignment = Alignment.End,
                popupProperties = PopupProperties(focusable = true),
            ) {
                for ((label, itemTag, action) in items) {
                    selectableItem(selected = false, onClick = { open = false; action() }) {
                        Text(label, style = studioLabelStyle(), modifier = Modifier.testTag(itemTag))
                    }
                }
            }
        }
    }
}

/** Formats loop repetition count for inspector captions, sub-comp headers, and transport titles. */
/** The Loop pane caption's account of how often a loop plays, in words. */
internal fun loopRepeatCaption(iterations: Int?): String = when {
    iterations == null -> "Repeats forever"
    iterations == 1 -> "Plays once"
    else -> "Plays $iterations times"
}

/** How a loop repeats, as the Loop pane's Repeat control offers it. */
private enum class LoopRepeatMode(val label: String) { Once("Once"), Count("Count"), Forever("Forever") }

internal fun formatLoopRepeatLabel(iterations: Int?): String = when {
    iterations == null -> "∞"
    iterations == 1 -> "Once"
    else -> "${iterations}×"
}

@Composable
private fun LoopPeriodInspectorSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.LoopTrackBar,
) {
    var draggingPeriod by remember(ref.loopId) { mutableStateOf(false) }
    var draggingPause by remember(ref.loopId) { mutableStateOf(false) }
    val doc = controller.store.document
    val overridden = ref.loopId in doc.loopPeriodsMs || ref.loopId in doc.loopConfigs
    val slideList = ref.sceneIndices.sorted().joinToString(", ") { "${it + 1}" }
    val slideScopeText = if (ref.sceneIndices.size > 1) "Slides $slideList" else "Slide $slideList"
    val pauseText = if (ref.effectivePauseMs > 0L) {
        val activeMs = (ref.effectivePeriodMs - ref.effectivePauseMs).coerceAtLeast(0L)
        " · ${activeMs}ms + ${ref.effectivePauseMs}ms pause"
    } else {
        ""
    }
    val repeatText = " · ${loopRepeatCaption(ref.effectiveIterations)}"
    AnimateInspectorHeader(
        title = "Loop · ${ref.label}",
        caption = "$slideScopeText$pauseText$repeatText",
        rawId = ref.loopId,
        tag = "ciacola-animate-loop-header",
    )
    TimelineFlatSection(title = "Timing", tag = "loop-timing") {
        // One label column, so both sliders and the Repeat control start at the same x.
        InspectorRow("Period", labelStyle = studioLabelStyle()) {
            Slider(
                value = ref.effectivePeriodMs.toFloat().coerceIn(200f, 20_000f),
                valueRange = 200f..20_000f,
                onValueChange = { raw ->
                    if (!draggingPeriod) {
                        draggingPeriod = true
                        controller.beginGesture("Adjust loop period ${ref.label}")
                    }
                    val snapped = ((raw / 50f).roundToInt() * 50L).coerceAtLeast(200L)
                    controller.setLoopPeriodMs(ref.loopId, snapped, useActiveGesture = true)
                },
                onValueChangeFinished = {
                    if (draggingPeriod) {
                        draggingPeriod = false
                        controller.commitActiveGesture()
                    }
                },
                modifier = Modifier.weight(1f).testTag("ciacola-loop-period-slider-${ref.loopId}"),
            )
            ScrubbableMsField(
                label = "",
                labelWidth = 0.dp,
                value = ref.effectivePeriodMs.toInt(),
                step = 50,
                range = 200..20_000,
                tag = "loop-period",
                onValueChange = { v, inGesture -> controller.setLoopPeriodMs(ref.loopId, v.toLong(), useActiveGesture = inGesture) },
                onBeginGesture = { controller.beginGesture("Adjust loop period ${ref.label}") },
                onCommitGesture = { controller.commitActiveGesture() },
            )
        }
        val maxPauseMs = (ref.effectivePeriodMs - 50L).coerceAtLeast(0L)
        val pauseSliderMax = maxPauseMs.coerceAtLeast(50L).toFloat()
        InspectorRow("Pause", labelStyle = studioLabelStyle()) {
            Slider(
                value = ref.effectivePauseMs.toFloat().coerceIn(0f, pauseSliderMax),
                valueRange = 0f..pauseSliderMax,
                enabled = maxPauseMs > 0L,
                onValueChange = { raw ->
                    if (!draggingPause) {
                        draggingPause = true
                        controller.beginGesture("Adjust loop pause ${ref.label}")
                    }
                    val snapped = ((raw / 50f).roundToInt() * 50L).coerceIn(0L, maxPauseMs)
                    controller.setLoopPauseMs(ref.loopId, snapped, useActiveGesture = true)
                },
                onValueChangeFinished = {
                    if (draggingPause) {
                        draggingPause = false
                        controller.commitActiveGesture()
                    }
                },
                modifier = Modifier.weight(1f).testTag("ciacola-loop-pause-slider-${ref.loopId}"),
            )
            ScrubbableMsField(
                label = "",
                labelWidth = 0.dp,
                value = ref.effectivePauseMs.toInt(),
                step = 50,
                range = 0..maxPauseMs.toInt(),
                tag = "loop-pause",
                onValueChange = { v, inGesture -> controller.setLoopPauseMs(ref.loopId, v.toLong(), useActiveGesture = inGesture) },
                onBeginGesture = { controller.beginGesture("Adjust loop pause ${ref.label}") },
                onCommitGesture = { controller.commitActiveGesture() },
            )
        }
        LoopRepeatRow(controller, ref)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (controller.activeSubCompLoopId != ref.loopId) {
                CompactTextButton("Open loop timeline", { controller.enterLoopSubComp(ref.loopId) }, "ciacola-loop-open-subcomp-${ref.loopId}")
            } else {
                CompactTextButton("Back to deck", { controller.exitLoopSubComp() }, "ciacola-loop-exit-subcomp-${ref.loopId}")
            }
            if (overridden) {
                CompactTextButton(
                    "Reset defaults",
                    { controller.resetLoopConfig(ref.loopId) },
                    "ciacola-loop-period-reset-${ref.loopId}",
                )
            }
        }
    }
}

@Composable
private fun SelectedTrackInspectorSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef,
) {
    val plan = when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> ref.trackPlan
        is DocumentTimelineTrackRef.SpecimenTrackBar -> ref.trackPlan
        is DocumentTimelineTrackRef.TransitionTrackBar -> ref.trackPlan
        is DocumentTimelineTrackRef.LoopTrackBar -> null
    } ?: return
    val row = controller.snapshot.snapshot.tracks.firstOrNull { it.trackId == ref.trackId }
    val isManualNode = hasManualStaggerOverride(controller.store.document, ref)
    val nodeName = row?.label ?: TimelineDisplayNames.humanizeId(plan.nodeId)

    AnimateInspectorHeader(
        title = nodeName,
        caption = row?.blocks?.firstOrNull()?.label,
        rawId = "${ref.trackId}\nnode: ${plan.nodeId}",
        tag = "ciacola-animate-track-header",
    )

    val resetManual: () -> Unit = {
        when (ref) {
            is DocumentTimelineTrackRef.SlideBuildTrack -> controller.resetBeatNodeManualDelay(ref.slideId, ref.beatIndex, ref.nodeId)
            is DocumentTimelineTrackRef.TransitionTrackBar -> controller.resetTransitionNodeManualDelay(ref.fromSlideId, ref.nodeId)
            else -> Unit
        }
    }
    val overflow = buildList {
        if (isManualNode) add(Triple("Reset manual offset", "ciacola-track-overflow-reset", resetManual))
        add(Triple("Copy ID", "ciacola-track-overflow-copy-id") { controller.clipboardWriter(plan.nodeId) })
        if (ref is DocumentTimelineTrackRef.SlideBuildTrack && !controller.store.isReadOnly) {
            add(
                Triple("Delete build", "ciacola-doc-track-delete-build") {
                    controller.deleteBuild(ref.slideId, ref.nodeId, ref.buildIndex)
                    controller.clearSelection()
                },
            )
        }
    }

    if (ref is DocumentTimelineTrackRef.SlideBuildTrack) {
        BuildClipboardRow(controller)
    }

    TimelineFlatSection(
        title = "Timing",
        tag = "track-timing",
        trailing = { SectionOverflowMenu("track", overflow) },
    ) {
        ScrubbableMsField(
            label = "Start",
            value = plan.startMs,
            tag = "track-start",
            onValueChange = { v, g -> controller.dragTrackBarStart(ref, v, useActiveGesture = g) },
            onBeginGesture = { controller.beginGesture("Move start of $nodeName") },
            onCommitGesture = { controller.commitActiveGesture() },
        )
        ScrubbableMsField(
            label = "Duration",
            value = plan.durationMs,
            tag = "track-duration",
            onValueChange = { v, g -> controller.resizeTrackBarDuration(ref, v, useActiveGesture = g) },
            onBeginGesture = { controller.beginGesture("Resize duration of $nodeName") },
            onCommitGesture = { controller.commitActiveGesture() },
        )
        if (ref is DocumentTimelineTrackRef.TransitionTrackBar) {
            val sharedPhase = DocumentTimelineMutationSupport.phaseForTransitionKind(ref.trackPlan.kind)
            if (sharedPhase != null) {
                val sharedCount = controller.snapshot.trackRefsByTrackId.values
                    .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
                    .count { other ->
                        other.fromSlideId == ref.fromSlideId && other.toSlideId == ref.toSlideId &&
                            DocumentTimelineMutationSupport.phaseForTransitionKind(other.trackPlan.kind) == sharedPhase
                    }
                    .coerceAtLeast(1)
                Text(
                    text = "${sharedPhase.name} duration is shared by $sharedCount ${if (sharedCount == 1) "element" else "elements"}",
                    style = studioCaptionStyle(),
                    color = JewelTheme.globalColors.text.normal.copy(alpha = 0.78f),
                )
            }
        }
        if (isManualNode) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Manual start offset", style = studioLabelStyle(), color = JewelTheme.globalColors.text.normal)
                CompactTextButton("Reset", resetManual, "ciacola-track-manual-reset")
            }
        }
    }

    TimelineFlatSection(title = "Curve", tag = "track-curve") {
        DocumentTimelineCurveEditor(
            targetKey = ref.trackId,
            curve = plan.curve,
            onBeginGesture = { controller.beginGesture("Edit curve of $nodeName") },
            onCommitGesture = { controller.commitActiveGesture() },
            onCancelGesture = { controller.cancelActiveGesture() },
            onCurveChanged = { curve, inGesture -> controller.updateTrackCurve(ref, curve, useActiveGesture = inGesture) },
            clipboardWriter = controller.clipboardWriter,
        )
    }

    if (ref is DocumentTimelineTrackRef.SlideBuildTrack) {
        BuildAxesInspectorSection(controller = controller, ref = ref)
        BuildTintInspectorSection(controller = controller, ref = ref)
        BuildRepeatInspectorSection(controller = controller, ref = ref)
        BuildPathInspectorSection(controller = controller, ref = ref)
    }

    val fragmentSlots = controller.fragmentSlotsFor(ref)
    if (fragmentSlots.isNotEmpty() || controller.currentTextMorphSpec(ref) != null) {
        IntraTextFragmentStaggerEditor(controller = controller, trackRef = ref)
    }
}

/** `12 words · 45ms cascade` summary for a text track's fragments (bars live in timeline sub-rows). */
internal fun fragmentSummaryLabel(count: Int, by: MorphBy?, stagger: Stagger?): String {
    val unit = when (by) {
        MorphBy.Character -> if (count == 1) "character" else "characters"
        MorphBy.Line -> if (count == 1) "line" else "lines"
        MorphBy.Paragraph -> if (count == 1) "paragraph" else "paragraphs"
        MorphBy.Word, null -> if (count == 1) "word" else "words"
    }
    val ms = stagger?.ms ?: 0
    return if (ms > 0) "$count $unit · ${ms}ms cascade" else "$count $unit · together"
}

/**
 * Repeat: Once, Count or Forever, with the count beside them. The count field always holds its
 * place (enabled only for Count, showing the count Count would use), so choosing an option never
 * moves anything under the pointer.
 */
@Composable
private fun LoopRepeatRow(controller: DocumentTimelineController, ref: DocumentTimelineTrackRef.LoopTrackBar) {
    val iterations = ref.effectiveIterations
    val mode = when {
        iterations == null -> LoopRepeatMode.Forever
        iterations == 1 -> LoopRepeatMode.Once
        else -> LoopRepeatMode.Count
    }
    // The count Count returns to: the last one set here, else the loop's own, else 2.
    var lastCount by remember(ref.loopId) { mutableStateOf(ref.defaultIterations?.takeIf { it >= 2 } ?: 2) }
    SideEffect { if (iterations != null && iterations >= 2) lastCount = iterations }
    // Jewel's own segmented style with tighter segments, so the control fits the narrowest pane.
    val baseStyle = JewelTheme.segmentedControlButtonStyle
    val buttonStyle = remember(baseStyle) {
        val padding = baseStyle.metrics.segmentedButtonPadding
        SegmentedControlButtonStyle(
            colors = baseStyle.colors,
            metrics = SegmentedControlButtonMetrics(
                cornerSize = baseStyle.metrics.cornerSize,
                segmentedButtonPadding = PaddingValues(
                    start = 8.dp,
                    top = padding.calculateTopPadding(),
                    end = 8.dp,
                    bottom = padding.calculateBottomPadding(),
                ),
                minSize = baseStyle.metrics.minSize,
                borderWidth = baseStyle.metrics.borderWidth,
            ),
        )
    }
    InspectorRow("Repeat", labelStyle = studioLabelStyle()) {
        // The options take the room the count field leaves, so the field keeps its slot at any width.
        Box(Modifier.weight(1f)) {
            SegmentedControl(
                buttons = LoopRepeatMode.entries.map { option ->
                    SegmentedControlButtonData(
                        selected = option == mode,
                        content = { _ ->
                            Text(
                                option.label,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.testTag("ciacola-loop-repeat-${option.name.lowercase()}-${ref.loopId}"),
                            )
                        },
                        onSelect = {
                            if (option != mode) {
                                val next = when (option) {
                                    LoopRepeatMode.Once -> 1
                                    LoopRepeatMode.Count -> lastCount
                                    LoopRepeatMode.Forever -> null
                                }
                                controller.setLoopIterations(ref.loopId, next)
                            }
                        },
                    )
                },
                buttonStyle = buttonStyle,
                textStyle = studioLabelStyle(),
                modifier = Modifier.testTag("ciacola-loop-repeat-${ref.loopId}"),
            )
        }
        ScrubbableMsField(
            label = "",
            labelWidth = 0.dp,
            value = if (mode == LoopRepeatMode.Count) iterations!! else lastCount,
            step = 1,
            range = 2..99,
            suffix = "×",
            fieldWidth = 44.dp,
            tag = "loop-repeat-count",
            enabled = mode == LoopRepeatMode.Count,
            onValueChange = { v, inGesture -> controller.setLoopIterations(ref.loopId, v, useActiveGesture = inGesture) },
            onBeginGesture = { controller.beginGesture("Adjust loop repeat ${ref.label}") },
            onCommitGesture = { controller.commitActiveGesture() },
        )
    }
}

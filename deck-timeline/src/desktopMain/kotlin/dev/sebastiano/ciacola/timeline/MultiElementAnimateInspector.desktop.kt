package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.ui.rememberNumberScrubLink
import dev.sebastiano.ciacola.ui.numberScrubLabel
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import dev.sebastiano.ciacola.document.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorEmptyState
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.Text

/**
 * The Animate tab with several elements selected (#177): "N elements", the duration and curve their
 * builds on the presented step share (editable together, one undo step, `Mixed` when they differ),
 * and each element's animations, a row of which opens that element's build.
 */
@Composable
internal fun MultiElementAnimateInspector(controller: DocumentTimelineController, nodeIds: List<String>) {
    val slideId = controller.currentPresentedSlideId
    val beat = controller.currentPresentedBeatIndex
    val slide = controller.store.document.slides.firstOrNull { it.id == slideId }
    val nodes = nodeIds.associateWith { id -> slide?.let { findNodeIn(it.nodes, id) } }
    val names = nodeIds.map { id -> TimelineDisplayNames.nodeName(nodes[id], id, controller.specimens) }
    val buildTracks = controller.snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .filter { it.slideId == slideId && it.nodeId in nodeIds }
    val stepTracks = buildTracks.filter { it.beatIndex == beat }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("ciacola-animate-multi")) {
        AnimateInspectorHeader(
            title = "${nodeIds.size} elements",
            caption = names.joinToString(", "),
            tag = "ciacola-animate-multi-header",
        )
        InspectorSection(title = "On ${TimelineDisplayNames.beatLabel(beat)}", testTag = "ciacola-animate-section-multi-step") {
            if (stepTracks.isEmpty()) {
                InspectorEmptyState(
                    message = "None of these elements animates on ${TimelineDisplayNames.beatLabel(beat)}.",
                    testTag = "ciacola-animate-multi-no-step",
                )
            } else {
                SharedStepFields(controller, stepTracks)
            }
        }
        for ((index, id) in nodeIds.withIndex()) {
            val builds = nodes[id]?.builds.orEmpty()
            InspectorSection(title = names[index], testTag = "ciacola-animate-section-multi-element-$id") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).testTag("ciacola-animate-multi-element-$id"),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (builds.isEmpty()) {
                        InfoText("No animations")
                    }
                    for (buildIndex in builds.indices) {
                        val track = buildTracks.firstOrNull { it.nodeId == id && it.buildIndex == buildIndex }
                        val label = animationRowLabel(builds, buildIndex, track?.trackPlan?.durationMs)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (track != null) {
                                Link(
                                    text = label,
                                    onClick = { controller.selectTrack(track.trackId) },
                                    modifier = Modifier.weight(1f, fill = false),
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else {
                                Text(label, style = studioLabelStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            }
                            if ((builds[buildIndex] as? Build.Emphasis)?.autoReverse == true) TimelineAutoReverseIcon()
                        }
                    }
                }
            }
        }
    }
}

/**
 * The stage selection when Animate should show it as a group: more than one element, and no
 * step header, transition header or loop selected in the timeline (those keep their own panes).
 */
internal fun multiElementSelection(controller: DocumentTimelineController): List<String>? {
    val sel = controller.selection
    val headerOrLoop = sel is DocumentTimelineSelection.BeatHeader || sel is DocumentTimelineSelection.TransitionHeader ||
        sel is DocumentTimelineSelection.Loop
    return controller.stageSelectionIds.takeIf { it.size > 1 && !headerOrLoop }
}

/**
 * Duration, curve and frame rate (and with [showDelay] each build's own delay) shared by [tracks], applied to
 * all of them in one undo step.
 */
@Composable
internal fun SharedStepFields(
    controller: DocumentTimelineController,
    tracks: List<DocumentTimelineTrackRef.SlideBuildTrack>,
    showDelay: Boolean = false,
) {
    val durations = tracks.map { it.trackPlan.durationMs }.distinct()
    val curves = tracks.map { it.trackPlan.curve }.distinct()
    val label = animationsLabel(tracks.size)
    // A value typed for one group of animations never goes to the next group that is selected.
    val editTarget = tracks.map { controller.editedTimings.of(it) }

    // One transform over every track: a gesture preview restarts from the gesture's base document,
    // so editing the tracks one call at a time would keep only the last one.
    fun applyToAll(inGesture: Boolean, title: String, edit: (DeckDocument, DocumentTimelineTrackRef.SlideBuildTrack) -> DeckDocument) {
        if (controller.snapshotSync.isBehindStore()) controller.refreshSnapshot()
        controller.applyDocumentMutation(title, useActiveGesture = inGesture) { doc -> editTarget.mapNotNull { it.now }.fold(doc, edit) }
    }

    if (showDelay) {
        // The builds' own delays, in a derived state that only the Delay row reads: a drag on the
        // selected bars that changes no delay recomposes nothing here.
        val delays by remember(controller, tracks) {
            derivedStateOf {
                val document = controller.store.document
                tracks.map { t ->
                    DocumentTimelineMutationSupport.findNodeOnSlide(document, t.slideId, t.nodeId)?.builds?.getOrNull(t.buildIndex)?.delayMs ?: 0
                }.distinct()
            }
        }
        val delayScrub = rememberNumberScrubLink()
        InspectorRow("Delay", labelStyle = studioLabelStyle(), labelModifier = Modifier.numberScrubLabel(delayScrub)) {
            InspectorNumberField(
                label = "",
                accessibleName = "Delay",
                scrubLink = delayScrub,
                value = delays.first(),
                tag = "multi-delay",
                editTarget = editTarget,
                mixed = delays.size > 1,
                onValueChange = { v, g ->
                    applyToAll(g, "Set delay of $label") { doc, t ->
                        DocumentTimelineMutationSupport.updateBuildTimingDoc(doc, t.slideId, t.nodeId, t.buildIndex, v.coerceAtLeast(0), null, null)
                    }
                },
                onBeginGesture = { controller.beginGesture("Set delay of $label") },
                onCommitGesture = { controller.commitActiveGesture() },
                suffix = "ms",
                modifier = Modifier.weight(1f),
                textInputModifier = Modifier.studioTextInputFocus(),
            )
        }
    }
    val durationScrub = rememberNumberScrubLink()
    InspectorRow("Duration", labelStyle = studioLabelStyle(), labelModifier = Modifier.numberScrubLabel(durationScrub)) {
        InspectorNumberField(
            label = "",
            accessibleName = "Duration",
            scrubLink = durationScrub,
            value = durations.first(),
            tag = "multi-duration",
            editTarget = editTarget,
            mixed = durations.size > 1,
            enabled = LocalInspectorEnabled.current && tracks.any { it.hasEditableLength },
            onValueChange = { v, g ->
                applyToAll(g, "Set duration of $label") { doc, t ->
                    // A spring sets its own length, so a duration would be stored without any effect.
                    if (!t.hasEditableLength) return@applyToAll doc
                    DocumentTimelineTrackEdits.resizeBuildDoc(doc, controller.activeThemeName, controller.editBaseSnapshot, t, v.coerceAtLeast(0))
                }
            },
            onBeginGesture = { controller.beginGesture("Set duration of $label") },
            onCommitGesture = { controller.commitActiveGesture() },
            suffix = "ms",
            modifier = Modifier.weight(1f),
            textInputModifier = Modifier.studioTextInputFocus(),
        )
    }
    InspectorRow("Curve", labelStyle = studioLabelStyle()) {
        InspectorMenuComboBox(
            labelContent = { CurveComboLabel(curves.singleOrNull()?.let(::curveShortLabel) ?: "Mixed") },
            enabled = LocalInspectorEnabled.current,
            modifier = Modifier.weight(1f).testTag("ciacola-animate-multi-curve"),
            content = {
                curvePresetItems(curves.singleOrNull()) { curve ->
                    applyToAll(false, "Set curve of $label") { doc, t ->
                        DocumentTimelineMutationSupport.updateBuildTimingDoc(doc, t.slideId, t.nodeId, t.buildIndex, null, null, curve)
                    }
                }
            },
        )
    }
    BuildFrameRateRow(controller, tracks)
}

private fun findNodeIn(nodes: List<NodeSpec>, id: String): NodeSpec? {
    for (node in nodes) {
        if (node.id == id) return node
        findNodeIn(node.children, id)?.let { return it }
    }
    return null
}

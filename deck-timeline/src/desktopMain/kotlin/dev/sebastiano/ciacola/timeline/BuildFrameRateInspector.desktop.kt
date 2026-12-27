package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import org.jetbrains.jewel.ui.component.Text

/** The frame rates that the picker offers; `null` is smooth motion. */
private val FRAME_RATES: List<Int?> = listOf(null, 24, 12, 8, 6)

private fun frameRateLabel(fps: Int?): String = if (fps == null) "Smooth" else "$fps fps"

/** A change of the code itself has a schedule of its own, which does not follow steps. */
private val DocumentTimelineTrackRef.SlideBuildTrack.takesFrameRate: Boolean get() = trackPlan.warpSchedule == null

/**
 * The frame rate of [tracks]: smooth, or a number of steps per second as in stop motion. An edit
 * changes all of them in one undo step. A rate from the deck file that is not in the list is listed too.
 */
@Composable
internal fun BuildFrameRateRow(controller: DocumentTimelineController, tracks: List<DocumentTimelineTrackRef.SlideBuildTrack>) {
    val rates by remember(controller, tracks) {
        derivedStateOf {
            val document = controller.store.document
            tracks.filter { it.takesFrameRate }.map { t ->
                DocumentTimelineMutationSupport.findNodeOnSlide(document, t.slideId, t.nodeId)?.builds?.getOrNull(t.buildIndex)?.fps
            }.distinct()
        }
    }
    val editTarget = tracks.map { controller.editedTimings.of(it) }

    fun pick(fps: Int?) {
        if (controller.snapshotSync.isBehindStore()) controller.refreshSnapshot()
        controller.applyDocumentMutation("Set frame rate of ${animationsLabel(tracks.size)}", useActiveGesture = false) { doc ->
            editTarget.mapNotNull { it.now }.filter { it.takesFrameRate }.fold(doc) { acc, t -> withFrameRate(acc, t, fps) }
        }
    }

    val mixed = rates.size > 1
    val current = rates.singleOrNull()
    InspectorRow("Frame rate", labelStyle = studioLabelStyle()) {
        InspectorMenuComboBox(
            labelContent = { CurveComboLabel(if (mixed) "Mixed" else frameRateLabel(current)) },
            enabled = LocalInspectorEnabled.current && rates.isNotEmpty(),
            modifier = Modifier.weight(1f).testTag("ciacola-animate-frame-rate"),
            content = {
                val listed = if (current in FRAME_RATES) FRAME_RATES else FRAME_RATES + current
                for (fps in listed) {
                    val selected = !mixed && fps == current
                    selectableItem(selected = selected, onClick = { if (!selected) pick(fps) }) {
                        Text(frameRateLabel(fps), style = studioLabelStyle())
                    }
                }
            },
        )
    }
}

private fun withFrameRate(doc: DeckDocument, track: DocumentTimelineTrackRef.SlideBuildTrack, fps: Int?): DeckDocument =
    DocumentTimelineMutationSupport.updateNodeOnSlide(doc, track.slideId, track.nodeId) { node ->
        node.copy(builds = node.builds.mapIndexed { index, build -> if (index == track.buildIndex) build.withFps(fps) else build })
    }

private fun Build.withFps(fps: Int?): Build = when (this) {
    is Build.Enter -> copy(fps = fps)
    is Build.Exit -> copy(fps = fps)
    is Build.Emphasis -> copy(fps = fps)
    is Build.Change -> copy(fps = fps)
    is Build.Playback, is Build.Sim -> this
}

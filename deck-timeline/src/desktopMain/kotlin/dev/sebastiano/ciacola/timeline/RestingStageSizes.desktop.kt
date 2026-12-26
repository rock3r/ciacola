package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry

/**
 * The layout size (in stage units) that the stage measured for an element of the presented slide,
 * while the playhead rests on a Build Step. A step can animate the size, so between two steps the
 * last resting size stays. An element first asked for between two steps gives the size it has then,
 * until the playhead rests.
 *
 * Each size is derived state. A draw that reads it runs again when the size changes, not on every
 * frame in which the element moves.
 */
internal class RestingStageSizes(
    private val controller: DocumentTimelineController,
    private val registry: StageInspectionRegistry,
) {
    private val sizes = HashMap<Pair<String, String>, State<Size?>>()

    /** `null` when the stage has not measured [nodeId] on the presented slide. */
    fun of(nodeId: String): Size? {
        val slideId = controller.currentPresentedSlideId ?: return null
        return sizes.getOrPut(slideId to nodeId) { restingSize(slideId, nodeId) }.value
    }

    private fun restingSize(slideId: String, nodeId: String): State<Size?> {
        var kept: Size? = null
        return derivedStateOf {
            val rests = controller.playheadRestsOnStep()
            // The two slides of a Magic Move can use the same id, so the slide has to match too.
            val measured = registry.nodes[nodeId]
                ?.takeIf { controller.currentPresentedSlideId == slideId && it.sceneIndex == controller.currentPresentedSceneIndex }
                ?.stageBounds?.size
                ?.takeIf { it.width > 0f && it.height > 0f }
            if (measured != null && (rests || kept == null)) kept = measured
            kept
        }
    }
}

private fun DocumentTimelineController.playheadRestsOnStep(): Boolean {
    if (isTimelineSeekInFlight) return false
    val spans = snapshot.snapshot.stateSpans
    val span = spans.firstOrNull { it.durationMs > 0 && playheadMs < it.startMs + it.durationMs } ?: spans.lastOrNull()
    return span?.isHold ?: true
}

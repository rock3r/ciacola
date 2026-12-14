package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import dev.bnorm.storyboard.easel.LocalSceneMode
import dev.bnorm.storyboard.easel.SceneMode

enum class TrackCategory {
    SharedElement,
    MagicText,
    WarpCode,
    StaggerGroup,
    StaggerItem,
    Build,
    LineDraw,
    LoopSubComp,
}

/** A stage element registered as animated by one or more timeline tracks. */
class TimelineTargetEntry(
    val trackIds: Set<String>,
    val coordinates: LayoutCoordinates,
)

/**
 * Two-way bridge between the timeline selection and the slide stage: elements tagged with
 * [timelineTarget] register here so the stage can highlight what a selected track animates, and
 * clicking the stage can resolve the track(s) under the pointer.
 */
@Stable
class TimelineStageSelection {
    /** Exact selected track id (stagger items keep their `#itemN` suffix). */
    var selectedTrackId by mutableStateOf<String?>(null)
    var selectedLabel by mutableStateOf<String?>(null)
    var pickingEnabled by mutableStateOf(false)
    var pickingSuppressed: () -> Boolean = { false }
    var onPick: (String?) -> Unit = {}

    var storyStageMountCount by mutableIntStateOf(0)
    var overviewPreviewMountCount by mutableIntStateOf(0)
    var storyStageFillsViewport by mutableStateOf(true)

    val isStoryStageMounted: Boolean
        get() = storyStageMountCount > 0 && overviewPreviewMountCount == 0 && storyStageFillsViewport

    val targets = mutableStateMapOf<Any, TimelineTargetEntry>()

    /** Entries highlighted for [trackId]: exact matches, or every item of a selected group. */
    fun entriesFor(trackId: String): List<TimelineTargetEntry> = targets.values.filter { entry ->
        trackId in entry.trackIds
    }

    /** The most specific track id registered on [entry] (stagger item over its group). */
    fun mostSpecificTrackId(entry: TimelineTargetEntry): String =
        entry.trackIds.firstOrNull { '#' in it } ?: entry.trackIds.first()
}

val LocalTimelineStageSelection = staticCompositionLocalOf<TimelineStageSelection?> { null }

/**
 * Registers this element as animated by [trackIds] so selecting any of those tracks in the
 * timeline highlights it on the slide, and clicking it on the slide selects the track.
 */
fun Modifier.timelineTarget(vararg trackIds: String): Modifier = this then TimelineTargetElement(trackIds.toSet())

private data class TimelineTargetElement(private val trackIds: Set<String>) : ModifierNodeElement<TimelineTargetNode>() {
    override fun create() = TimelineTargetNode(trackIds)

    override fun update(node: TimelineTargetNode) {
        node.update(trackIds)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "timelineTarget"
        properties["trackIds"] = trackIds
    }
}

/**
 * Keeps one entry, keyed by the node itself, in the [LocalTimelineStageSelection] in scope while
 * the node sits on the presented stage ([SceneMode.Story]). It refreshes the entry when it is
 * positioned, and watches the scene mode, so a stage that becomes a preview drops it at once.
 */
private class TimelineTargetNode(private var trackIds: Set<String>) :
    Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    ObserverModifierNode,
    GlobalPositionAwareModifierNode {
    private var selection: TimelineStageSelection? = null
    private var isStory = false
    private var positioned: LayoutCoordinates? = null

    override fun onAttach() {
        observeMode()
    }

    override fun onObservedReadsChanged() {
        observeMode()
        sync()
    }

    private fun observeMode() {
        observeReads { isStory = currentValueOf(LocalSceneMode) == SceneMode.Story }
    }

    fun update(trackIds: Set<String>) {
        this.trackIds = trackIds
        sync()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        positioned = coordinates
        sync()
    }

    private fun sync() {
        if (!isAttached) return
        // The selection local is static: a new one replaces this node's locals and positions it again.
        val next = if (isStory) currentValueOf(LocalTimelineStageSelection) else null
        if (next !== selection) {
            selection?.targets?.remove(this)
            selection = next
        }
        val coords = positioned ?: return
        val target = next ?: return
        val existing = target.targets[this]
        if (existing == null || existing.coordinates !== coords || existing.trackIds != trackIds) {
            target.targets[this] = TimelineTargetEntry(trackIds, coords)
        }
    }

    override fun onDetach() {
        selection?.targets?.remove(this)
        selection = null
        positioned = null
    }
}

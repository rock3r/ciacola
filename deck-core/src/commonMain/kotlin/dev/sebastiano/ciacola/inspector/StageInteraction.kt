package dev.sebastiano.ciacola.inspector

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.DpOffset

/**
 * Identifier of the enclosing editable container (`DeckSurfaceCard`, `EditableBox`), enabling
 * container-first selection in the stage inspector without area heuristics.
 */
val LocalStageParentElementId = compositionLocalOf<String?> { null }

/**
 * Snapshot of a registered live interactive `@Composable` region on the slide stage.
 */
@Immutable
data class StageInteractiveEntry(
    val id: String,
    val label: String,
    val stageBounds: Rect,
    val parentElementId: String? = null,
)

/**
 * Tracks live interactive specimen bounds in stage coordinates so Studio overlays can yield pointer
 * input to interactive children while still supporting explicit container selection (`Alt+Click`).
 */
@Stable
class StageInteractiveRegistry {
    private val entryMap: SnapshotStateMap<String, StageInteractiveEntry> = mutableStateMapOf()
    private val owners: MutableMap<String, Any> = mutableMapOf()

    val entries: Map<String, Rect>
        get() = entryMap.mapValues { (_, entry) -> entry.stageBounds }

    val descriptors: Map<String, StageInteractiveEntry>
        get() = entryMap

    val labels: Map<String, String>
        get() = entryMap.mapValues { (_, entry) -> entry.label }

    fun register(
        id: String,
        label: String = id,
        stageBounds: Rect,
        parentElementId: String? = null,
        owner: Any? = null,
    ) {
        if (owner != null) {
            owners[id] = owner
        }
        val next = StageInteractiveEntry(
            id = id,
            label = label,
            stageBounds = stageBounds,
            parentElementId = parentElementId,
        )
        if (entryMap[id] != next) {
            entryMap[id] = next
        }
    }

    fun unregister(id: String) {
        owners.remove(id)
        entryMap.remove(id)
    }

    fun unregister(id: String, owner: Any) {
        if (owners[id] === owner) {
            owners.remove(id)
            entryMap.remove(id)
        }
    }

    fun entryFor(id: String): StageInteractiveEntry? = entryMap[id]

    fun labelFor(id: String): String? = entryMap[id]?.label

    fun hitTestEntry(stagePoint: Offset): StageInteractiveEntry? =
        entryMap.values
            .filter { it.stageBounds.contains(stagePoint) }
            .minByOrNull { it.stageBounds.width * it.stageBounds.height }

    fun hitTest(stagePoint: Offset): String? = hitTestEntry(stagePoint)?.id

    fun clear() {
        owners.clear()
        entryMap.clear()
    }
}

val LocalStageInteractiveRegistry = staticCompositionLocalOf<StageInteractiveRegistry?> { null }

/**
 * Marks a live interactive `@Composable` region on the slide stage so Studio overlays display
 * interactive affordances and support container selection.
 */
fun Modifier.stageInteractive(id: String, label: String = id): Modifier = this then StageInteractiveElement(id, label)

private data class StageInteractiveElement(
    private val id: String,
    private val label: String,
) : ModifierNodeElement<StageInteractiveNode>() {
    override fun create() = StageInteractiveNode(id, label)

    override fun update(node: StageInteractiveNode) {
        node.update(id, label)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "stageInteractive"
        properties["id"] = id
        properties["label"] = label
    }
}

/**
 * Registers its stage bounds with the [LocalStageInteractiveRegistry] in scope on every placement,
 * with the node itself as the owner token. A new registry takes the entry over, and a new label or
 * parent element (watched) is registered without waiting for a move.
 */
private class StageInteractiveNode(
    private var id: String,
    private var label: String,
) : Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    ObserverModifierNode,
    LayoutAwareModifierNode {
    private var registry: StageInteractiveRegistry? = null
    private var parentElementId: String? = null
    private var placed: LayoutCoordinates? = null

    override fun onAttach() {
        observeParent()
    }

    override fun onObservedReadsChanged() {
        observeParent()
        placed?.let(::register)
    }

    private fun observeParent() {
        observeReads { parentElementId = currentValueOf(LocalStageParentElementId) }
    }

    fun update(id: String, label: String) {
        if (id != this.id) {
            registry?.unregister(this.id, this)
            this.id = id
        }
        this.label = label
        placed?.let(::register)
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        placed = coordinates
        register(coordinates)
    }

    private fun register(coords: LayoutCoordinates) {
        if (!isAttached || !coords.isAttached) return
        // The registry local is static: a new one replaces this node's locals and places it again.
        val registry = currentValueOf(LocalStageInteractiveRegistry)
        if (registry !== this.registry) {
            this.registry?.unregister(id, this)
            this.registry = registry
        }
        if (registry == null) return
        val stageRootHolder = currentValueOf(LocalStageRootCoordinates)
        val root = stageRootHolder?.coordinates
        val rect = if (root != null && root.isAttached) {
            runCatching { root.localBoundingBoxOf(coords, clipBounds = false) }.getOrNull()
        } else if (stageRootHolder == null) {
            runCatching { coords.boundsInRoot() }.getOrNull()
        } else {
            null
        }
        if (rect != null && rect.width > 0f && rect.height > 0f) {
            registry.register(
                id = id,
                label = label,
                stageBounds = rect,
                parentElementId = parentElementId?.takeIf { it != id },
                owner = this,
            )
        }
    }

    override fun onDetach() {
        registry?.unregister(id, this)
        registry = null
        placed = null
    }
}

/**
 * Ephemeral placement-phase `(dx, dy)` drag deltas written during active stage drags so moving
 * an element updates placement directly without recomposing the slide on every frame.
 */
@Stable
class StageDragPreview {
    val offsets: SnapshotStateMap<String, DpOffset> = mutableStateMapOf()

    fun offsetFor(elementId: String): DpOffset = offsets[elementId] ?: DpOffset.Zero

    fun set(elementId: String, offset: DpOffset) {
        offsets[elementId] = offset
    }

    fun clear(elementId: String) {
        offsets.remove(elementId)
    }

    fun clear() {
        offsets.clear()
    }
}

val LocalStageDragPreview = staticCompositionLocalOf<StageDragPreview?> { null }

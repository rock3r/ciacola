package dev.sebastiano.ciacola.inspector

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.modifier.modifierLocalOf
import androidx.compose.ui.modifier.ModifierLocalMap
import androidx.compose.ui.modifier.ModifierLocalModifierNode
import androidx.compose.ui.modifier.modifierLocalMapOf
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.text.TextLayoutResult

/**
 * Metadata for an inspector-tunable float shader uniform exposed by a stage shader element.
 */
@Immutable
data class StageShaderUniformSpec(
    val name: String,
    val default: Float,
    val min: Float,
    val max: Float,
)

/**
 * Lightweight snapshot of a rendered stage element in 1920x1080 stage coordinates, used by the
 * Direct Element Editor and Deck Linter without coupling scenes to `:deck-inspector`.
 */
@Immutable
data class StageNodeSnapshot(
    val elementId: String,
    val kind: String,
    val label: String,
    val sceneIndex: Int,
    val beatIndex: Int,
    val stageBounds: Rect,
    val resolvedText: String = "",
    val hasVisualOverflow: Boolean = false,
    val hasEllipsis: Boolean = false,
    val effectiveForeground: Color? = null,
    val effectiveBackground: Color? = null,
    val effectiveFontSizeSp: Float? = null,
    val isEditable: Boolean = true,
    val effectiveAlpha: Float = 1f,
    val parentElementId: String? = null,
    val shaderUniforms: List<StageShaderUniformSpec> = emptyList(),
    /**
     * What the node draws, in stage coordinates: [stageBounds] after the node's own `offset`,
     * `rotation` and `scale` about its `origin` (see `NodeDrawTransform`). `null` when it draws
     * exactly at [stageBounds]. Chrome that outlines or hit-tests the node uses [drawnStageBounds];
     * layout edits keep using [stageBounds].
     */
    val drawnBounds: Rect? = null,
) {
    /** The bounds the node draws at: [drawnBounds], or [stageBounds] when it has no own transform. */
    val drawnStageBounds: Rect get() = drawnBounds ?: stageBounds
}

/**
 * ModifierLocal carrying a lazy stage visibility/spotlight alpha provider (`0f..1f`) down layout
 * subtrees without triggering per-frame recomposition.
 */
val ModifierLocalStageAlpha = modifierLocalOf<() -> Float> { { 1f } }

/**
 * Multiplies the enclosing [ModifierLocalStageAlpha] by [localAlpha] for all descendant stage
 * elements so hidden build items (`alpha == 0f`) and spotlight-dimmed items report true alpha.
 */
fun Modifier.provideStageVisibilityAlpha(localAlpha: () -> Float): Modifier =
    this then StageVisibilityAlphaElement(localAlpha)

private class StageVisibilityAlphaElement(
    private val localAlpha: () -> Float,
) : ModifierNodeElement<StageVisibilityAlphaNode>() {
    override fun create() = StageVisibilityAlphaNode(localAlpha)

    override fun update(node: StageVisibilityAlphaNode) {
        node.localAlpha = localAlpha
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "provideStageVisibilityAlpha"
    }

    override fun equals(other: Any?): Boolean =
        other is StageVisibilityAlphaElement && other.localAlpha === localAlpha

    override fun hashCode(): Int = localAlpha.hashCode()
}

/**
 * Provides one stable lambda for its whole life. The lambda reads the enclosing provider each time
 * it runs (while the node is attached), so it stays right if an ancestor provider comes or goes.
 */
private class StageVisibilityAlphaNode(var localAlpha: () -> Float) : Modifier.Node(), ModifierLocalModifierNode {
    private var parentAlpha: () -> Float = { 1f }

    private val combined: () -> Float = {
        if (isAttached) parentAlpha = ModifierLocalStageAlpha.current
        (parentAlpha() * localAlpha()).coerceIn(0f, 1f)
    }

    override val providedValues: ModifierLocalMap = modifierLocalMapOf(ModifierLocalStageAlpha to combined)

    override val shouldAutoInvalidate: Boolean get() = false
}

/**
 * Editor metadata and default styling values recorded alongside [StageNodeSnapshot] so the
 * Element Inspector can display accurate default values and capabilities.
 */
@Immutable
data class StageElementMetadata(
    val elementId: String,
    val supportsText: Boolean = false,
    val supportsBoxStyle: Boolean = false,
    val defaultText: String = "",
    val defaultTextColor: Color? = null,
    val defaultFontSizeSp: Float? = null,
    val defaultFontWeight: Int? = null,
    val defaultFillColor: Color? = null,
    val defaultBorderColor: Color? = null,
    val defaultBorderWidthDp: Float? = null,
    val defaultCornerRadiusDp: Float? = null,
    val defaultPaddingDp: Float? = null,
)

/**
 * Live registry of rendered stage element snapshots for the active composition.
 */
@Stable
class StageInspectionRegistry {
    val nodes = mutableStateMapOf<String, StageNodeSnapshot>()
    val metadata = mutableStateMapOf<String, StageElementMetadata>()

    private var plainBoundsVersion: Long = 0L

    /**
     * Monotonic snapshot-backed revision counter incremented strictly when any registered node's
     * `stageBounds` changes (or a node with bounds is removed/cleared). Read inside draw/layout
     * scopes to react immediately to live bounds changes with 0 Hz idle overhead.
     */
    var boundsVersion: Long by mutableLongStateOf(0L)
        private set

    private val recordedBounds = HashMap<String, Rect>()
    private val nodeOwners = mutableMapOf<String, Any>()
    private val metadataOwners = mutableMapOf<String, Any>()
    private val alphaProviders = mutableMapOf<String, () -> Float>()
    private val contentAlphaProviders = mutableMapOf<String, () -> Float>()
    private val onStageProviders = mutableMapOf<String, () -> Boolean>()
    private val contentOnStageProviders = mutableMapOf<String, () -> Boolean>()
    private val coordinatesProviders = mutableMapOf<String, () -> LayoutCoordinates?>()
    private val stageRootProviders = mutableMapOf<String, () -> LayoutCoordinates?>()
    private val drawnBoundsProviders = mutableMapOf<String, () -> Rect?>()
    private val contentSizeProviders = mutableMapOf<String, () -> Size?>()
    private val textLayouts = StageTextLayoutRecords()
    private val drawnLines = HashMap<String, Pair<Any, () -> StageDrawnLine?>>()

    private fun bumpBoundsVersion() {
        plainBoundsVersion += 1L
        boundsVersion = plainBoundsVersion
    }

    fun record(
        snapshot: StageNodeSnapshot,
        owner: Any? = null,
        alphaProvider: (() -> Float)? = null,
        contentAlphaProvider: (() -> Float)? = null,
        coordinatesProvider: (() -> LayoutCoordinates?)? = null,
        stageRootProvider: (() -> LayoutCoordinates?)? = null,
        drawnBoundsProvider: (() -> Rect?)? = null,
        onStageProvider: (() -> Boolean)? = null,
        contentOnStageProvider: (() -> Boolean)? = null,
        contentSizeProvider: (() -> Size?)? = null,
    ) {
        if (owner != null) {
            nodeOwners[snapshot.elementId] = owner
        }
        if (alphaProvider != null) {
            alphaProviders[snapshot.elementId] = alphaProvider
        }
        if (contentAlphaProvider != null) {
            contentAlphaProviders[snapshot.elementId] = contentAlphaProvider
        }
        if (onStageProvider != null) {
            onStageProviders[snapshot.elementId] = onStageProvider
        }
        if (contentOnStageProvider != null) {
            contentOnStageProviders[snapshot.elementId] = contentOnStageProvider
        }
        if (coordinatesProvider != null) {
            coordinatesProviders[snapshot.elementId] = coordinatesProvider
        }
        if (stageRootProvider != null) {
            stageRootProviders[snapshot.elementId] = stageRootProvider
        }
        if (drawnBoundsProvider != null) {
            drawnBoundsProviders[snapshot.elementId] = drawnBoundsProvider
        }
        if (contentSizeProvider != null) {
            contentSizeProviders[snapshot.elementId] = contentSizeProvider
        }
        Snapshot.withoutReadObservation {
            val drawnChanged = nodes[snapshot.elementId]?.drawnBounds != snapshot.drawnBounds
            if (nodes[snapshot.elementId] != snapshot) {
                nodes[snapshot.elementId] = snapshot
            }
            if (drawnChanged && recordedBounds[snapshot.elementId] == snapshot.stageBounds) bumpBoundsVersion()
            if (recordedBounds[snapshot.elementId] != snapshot.stageBounds) {
                recordedBounds[snapshot.elementId] = snapshot.stageBounds
                bumpBoundsVersion()
            }
        }
    }

    fun effectiveAlphaOf(elementId: String): Float =
        alphaProviders[elementId]?.invoke()?.coerceIn(0f, 1f) ?: nodes[elementId]?.effectiveAlpha ?: 1f

    /**
     * The alpha that [elementId] applies to its children. It is [effectiveAlphaOf] unless the node
     * registered a separate content alpha. A loupe does: its own alpha is its lens, which its build
     * drives, while its children fade only with the loupe's opacity.
     */
    fun contentAlphaOf(elementId: String): Float =
        contentAlphaProviders[elementId]?.invoke()?.coerceIn(0f, 1f) ?: effectiveAlphaOf(elementId)

    /**
     * Whether [elementId] is on stage at the playhead by the timeline: its build-in has started and
     * its build-out has not finished. Opacity plays no part. A node that registered no provider
     * counts as on stage. Ancestors are not considered here; see [offStageIds].
     */
    fun isOnStage(elementId: String): Boolean = onStageProviders[elementId]?.invoke() ?: true

    /**
     * Whether the children of [elementId] can be on stage. It is [isOnStage] unless the node
     * registered a separate provider. A loupe does: its build drives its lens, and its children
     * keep drawing before the lens enters.
     */
    fun isContentOnStage(elementId: String): Boolean =
        contentOnStageProviders[elementId]?.invoke() ?: isOnStage(elementId)

    /** Whether [elementId] registered an on-stage provider, so [isOnStage] reflects the timeline. */
    fun hasOnStageState(elementId: String): Boolean = elementId in onStageProviders

    private val offStageState = derivedStateOf { computeOffStageIds() }

    /**
     * The registered nodes that are off stage at the playhead: their own build-in has not started or
     * their build-out has finished, or a container they sit in is off stage. Studio draws no outline
     * or handles for them and stage hit testing skips them.
     *
     * The set is derived state: it is computed at most once per frame (when the playhead or the
     * registered nodes change) and shared by every reader, however many pointer events read it.
     */
    val offStageIds: Set<String> get() = offStageState.value

    private fun computeOffStageIds(): Set<String> {
        val ids = nodes.keys.toList()
        if (ids.isEmpty()) return emptySet()
        val contentOnStage = HashMap<String, Boolean>()
        fun chainContentOnStage(id: String?, depth: Int): Boolean {
            if (id == null || depth > MAX_PARENT_DEPTH) return true
            contentOnStage[id]?.let { return it }
            val result = isContentOnStage(id) && chainContentOnStage(nodes[id]?.parentElementId, depth + 1)
            contentOnStage[id] = result
            return result
        }
        val off = HashSet<String>()
        for (id in ids) {
            if (!isOnStage(id) || !chainContentOnStage(nodes[id]?.parentElementId, 0)) off += id
        }
        return off
    }

    fun liveStageBoundsOf(elementId: String): Rect? {
        @Suppress("UNUSED_VARIABLE")
        val version = boundsVersion
        val c = coordinatesProviders[elementId]?.invoke()?.takeIf { it.isAttached }
        val root = stageRootProviders[elementId]?.invoke()?.takeIf { it.isAttached }
        if (c != null && root != null) {
            runCatching { root.localBoundingBoxOf(c, clipBounds = false) }.getOrNull()?.let { return it }
        }
        return recordedBounds[elementId]
    }

    /**
     * The live bounds [elementId] draws at, after its own transform (see
     * [StageNodeSnapshot.drawnStageBounds]); falls back to the recorded snapshot.
     */
    fun liveDrawnStageBoundsOf(elementId: String): Rect? {
        @Suppress("UNUSED_VARIABLE")
        val version = boundsVersion
        drawnBoundsProviders[elementId]?.invoke()?.let { return it }
        return nodes[elementId]?.drawnStageBounds
    }

    /**
     * The size [elementId] draws in from the top-left corner of its layout box, in document units
     * before its own transform, when it draws less than the box (see `NodeContentExtent`). `null`
     * when it fills its box. A live read: chrome that calls it follows content size changes.
     */
    fun contentSizeOf(elementId: String): Size? = contentSizeProviders[elementId]?.invoke()

    /**
     * Read-only: the text layout the renderer draws for [elementId], with where it is placed, or
     * `null` when no text renderer reported one. A read subscribes to layout changes of that node.
     */
    fun textLayoutOf(elementId: String): StageTextLayout? = textLayouts.layoutOf(elementId)

    /** Called by the text renderer after it measures [elementId]: the layout it draws. */
    fun recordTextLayout(elementId: String, layout: TextLayoutResult?, owner: Any) =
        textLayouts.recordLayout(elementId, layout, owner)

    /** Called by the text renderer when its layout is placed: the origin of the reported layout. */
    fun recordTextCoordinates(elementId: String, coordinates: LayoutCoordinates, owner: Any) =
        textLayouts.recordCoordinates(elementId, coordinates, owner)

    /** Drops the text layout [owner] reported for [elementId]. */
    fun removeTextLayout(elementId: String, owner: Any) = textLayouts.remove(elementId, owner)

    /** The line that connector [elementId] draws now, or `null` when it draws none. */
    fun drawnLineOf(elementId: String): StageDrawnLine? = drawnLines[elementId]?.second?.invoke()

    /** Called by the connector renderer: [line] gives what it drew last. */
    fun recordDrawnLine(elementId: String, owner: Any, line: () -> StageDrawnLine?) {
        drawnLines[elementId] = owner to line
    }

    /** Drops the line [owner] reported for [elementId]. */
    fun removeDrawnLine(elementId: String, owner: Any) {
        if (drawnLines[elementId]?.first === owner) drawnLines.remove(elementId)
    }

    fun recordMetadata(meta: StageElementMetadata, owner: Any? = null) {
        if (owner != null) {
            metadataOwners[meta.elementId] = owner
        }
        Snapshot.withoutReadObservation {
            if (metadata[meta.elementId] != meta) {
                metadata[meta.elementId] = meta
            }
        }
    }

    fun metadataFor(elementId: String): StageElementMetadata? = metadata[elementId]

    fun remove(elementId: String) {
        nodeOwners.remove(elementId)
        metadataOwners.remove(elementId)
        alphaProviders.remove(elementId)
        contentAlphaProviders.remove(elementId)
        onStageProviders.remove(elementId)
        contentOnStageProviders.remove(elementId)
        coordinatesProviders.remove(elementId)
        stageRootProviders.remove(elementId)
        drawnBoundsProviders.remove(elementId)
        contentSizeProviders.remove(elementId)
        textLayouts.remove(elementId)
        drawnLines.remove(elementId)
        nodes.remove(elementId)
        metadata.remove(elementId)
        if (recordedBounds.remove(elementId) != null) {
            bumpBoundsVersion()
        }
    }

    fun remove(elementId: String, owner: Any) {
        if (nodeOwners[elementId] === owner) {
            nodeOwners.remove(elementId)
            alphaProviders.remove(elementId)
            contentAlphaProviders.remove(elementId)
            onStageProviders.remove(elementId)
            contentOnStageProviders.remove(elementId)
            coordinatesProviders.remove(elementId)
            stageRootProviders.remove(elementId)
            drawnBoundsProviders.remove(elementId)
            contentSizeProviders.remove(elementId)
            nodes.remove(elementId)
            if (recordedBounds.remove(elementId) != null) {
                bumpBoundsVersion()
            }
        }
        if (metadataOwners[elementId] === owner) {
            metadataOwners.remove(elementId)
            metadata.remove(elementId)
        }
    }

    fun nodesForSlide(sceneIndex: Int, beatIndex: Int): List<StageNodeSnapshot> =
        nodes.values
            .filter { it.sceneIndex == sceneIndex && it.beatIndex == beatIndex }
            .map { snap ->
                val liveAlpha = effectiveAlphaOf(snap.elementId)
                val liveBounds = liveStageBoundsOf(snap.elementId) ?: snap.stageBounds
                val liveDrawn = drawnBoundsProviders[snap.elementId]?.invoke() ?: snap.drawnBounds
                if (liveAlpha == snap.effectiveAlpha && liveBounds == snap.stageBounds && liveDrawn == snap.drawnBounds) {
                    snap
                } else {
                    snap.copy(effectiveAlpha = liveAlpha, stageBounds = liveBounds, drawnBounds = liveDrawn)
                }
            }

    fun clear() {
        nodeOwners.clear()
        metadataOwners.clear()
        alphaProviders.clear()
        contentAlphaProviders.clear()
        onStageProviders.clear()
        contentOnStageProviders.clear()
        coordinatesProviders.clear()
        stageRootProviders.clear()
        drawnBoundsProviders.clear()
        contentSizeProviders.clear()
        textLayouts.clear()
        drawnLines.clear()
        nodes.clear()
        metadata.clear()
        if (recordedBounds.isNotEmpty()) {
            recordedBounds.clear()
            bumpBoundsVersion()
        }
    }
}

/** Guards the parent walk in [StageInspectionRegistry.offStageIds] against a cycle in parent ids. */
private const val MAX_PARENT_DEPTH = 64

val LocalStageInspectionRegistry = staticCompositionLocalOf<StageInspectionRegistry?> { null }

/**
 * Effective composited background colour behind the current subtree, updated by surface
 * containers so child text nodes know their true background colour for contrast checks.
 */
val LocalEffectiveBackgroundColor = compositionLocalOf { Color.Unspecified }

/**
 * Holds the root 1920x1080 stage [LayoutCoordinates] so child elements compute stage-space
 * bounds regardless of outer window scaling or letterboxing.
 */
@Stable
class StageRootCoordinatesHolder {
    var coordinates by mutableStateOf<LayoutCoordinates?>(null)
}

val LocalStageRootCoordinates = staticCompositionLocalOf<StageRootCoordinatesHolder?> { null }

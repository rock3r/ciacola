package dev.sebastiano.ciacola.inspector

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.modifier.modifierLocalConsumer
import androidx.compose.ui.modifier.modifierLocalOf
import androidx.compose.ui.modifier.modifierLocalProvider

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
fun Modifier.provideStageVisibilityAlpha(localAlpha: () -> Float): Modifier = composed {
    var parentAlpha by remember { mutableStateOf<() -> Float>({ 1f }) }
    this
        .modifierLocalConsumer { parentAlpha = ModifierLocalStageAlpha.current }
        .modifierLocalProvider(ModifierLocalStageAlpha) {
            { (parentAlpha() * localAlpha()).coerceIn(0f, 1f) }
        }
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
    private val coordinatesProviders = mutableMapOf<String, () -> LayoutCoordinates?>()
    private val stageRootProviders = mutableMapOf<String, () -> LayoutCoordinates?>()
    private val drawnBoundsProviders = mutableMapOf<String, () -> Rect?>()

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
        if (coordinatesProvider != null) {
            coordinatesProviders[snapshot.elementId] = coordinatesProvider
        }
        if (stageRootProvider != null) {
            stageRootProviders[snapshot.elementId] = stageRootProvider
        }
        if (drawnBoundsProvider != null) {
            drawnBoundsProviders[snapshot.elementId] = drawnBoundsProvider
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
        coordinatesProviders.remove(elementId)
        stageRootProviders.remove(elementId)
        drawnBoundsProviders.remove(elementId)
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
            coordinatesProviders.remove(elementId)
            stageRootProviders.remove(elementId)
            drawnBoundsProviders.remove(elementId)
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
        coordinatesProviders.clear()
        stageRootProviders.clear()
        drawnBoundsProviders.clear()
        nodes.clear()
        metadata.clear()
        if (recordedBounds.isNotEmpty()) {
            recordedBounds.clear()
            bumpBoundsVersion()
        }
    }
}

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

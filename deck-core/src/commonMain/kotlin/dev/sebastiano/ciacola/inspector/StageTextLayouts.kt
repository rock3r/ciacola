package dev.sebastiano.ciacola.inspector

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.text.TextLayoutResult

/**
 * The text layout that the text renderer draws for one node, and where it is placed. Studio's
 * in-place text editor reads it to draw the caret, the selection and the IME underline over the
 * glyphs the slide really shows, and to map a pointer position to a text offset.
 *
 * [layout] is in the local space of [coordinates]. [coordinates] sits inside the node's own draw
 * transform (rotation, scale, offset), so [LayoutCoordinates.localPositionOf] maps through it.
 */
@Immutable
class StageTextLayout(
    val layout: TextLayoutResult,
    val coordinates: LayoutCoordinates,
) {
    /** Maps [local], in the text's own space, into the space of [target]. `null` when either is detached. */
    fun localToTarget(target: LayoutCoordinates, local: Offset): Offset? =
        if (!coordinates.isAttached || !target.isAttached) null else runCatching { target.localPositionOf(coordinates, local) }.getOrNull()

    /** Maps [point], in the space of [source], into the text's own space. `null` when either is detached. */
    fun targetToLocal(source: LayoutCoordinates, point: Offset): Offset? =
        if (!coordinates.isAttached || !source.isAttached) null else runCatching { coordinates.localPositionOf(source, point) }.getOrNull()
}

/**
 * Holds the text layouts that renderers report (see [StageInspectionRegistry.textLayoutOf]). The
 * records are plain fields. A snapshot version per node changes only when the layout object or the
 * coordinates object changes, so a text at rest writes no state and reads stay cheap.
 */
internal class StageTextLayoutRecords {
    private class Record(var owner: Any, var layout: TextLayoutResult?, var coordinates: LayoutCoordinates?)

    private val records = HashMap<String, Record>()
    private val versions = mutableStateMapOf<String, Int>()

    private fun bump(elementId: String) {
        versions[elementId] = (versions[elementId] ?: 0) + 1
    }

    fun recordLayout(elementId: String, layout: TextLayoutResult?, owner: Any) {
        val existing = records[elementId]
        if (existing != null && existing.owner === owner && existing.layout === layout) return
        if (existing == null) {
            records[elementId] = Record(owner, layout, null)
        } else {
            existing.owner = owner
            existing.layout = layout
        }
        bump(elementId)
    }

    fun recordCoordinates(elementId: String, coordinates: LayoutCoordinates, owner: Any) {
        val existing = records[elementId]
        if (existing != null && existing.owner === owner && existing.coordinates === coordinates) return
        if (existing == null) {
            records[elementId] = Record(owner, null, coordinates)
        } else {
            existing.owner = owner
            existing.coordinates = coordinates
        }
        bump(elementId)
    }

    fun remove(elementId: String, owner: Any) {
        if (records[elementId]?.owner !== owner) return
        records.remove(elementId)
        bump(elementId)
    }

    fun remove(elementId: String) {
        if (records.remove(elementId) != null) bump(elementId)
    }

    fun clear() {
        if (records.isEmpty()) return
        val ids = records.keys.toList()
        records.clear()
        ids.forEach(::bump)
    }

    fun layoutOf(elementId: String): StageTextLayout? {
        versions[elementId] // Subscribes the reader to this node's layout changes.
        val record = records[elementId] ?: return null
        val layout = record.layout ?: return null
        val coordinates = record.coordinates?.takeIf { it.isAttached } ?: return null
        return StageTextLayout(layout, coordinates)
    }
}

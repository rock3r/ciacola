package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionPathEnds
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.ui.InspectorNumberFormat
import kotlin.math.roundToLong
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The properties a Change build can move, and the pure edits behind the Animate inspector's
 * `Changes` section (#486).
 *
 * A Change build is a merge patch on its node (`set`). The inspector edits the properties that tween
 * as numbers: opacity, the frame's position and size, offset, scale and rotation. Values in the
 * inspector are display values: opacity and scale in percent, lengths in stage units, rotation in
 * degrees. Offset and scale are pairs: the document reads them only as a whole `{x, y}`, so the
 * inspector adds, edits and removes both values together.
 *
 * A frame reset (`"frame": null`) stays a reset for the fields the author does not touch. Adding X
 * to it writes `{"x": 100, "y": null, "w": null, "h": null}`, and removing X again restores the
 * reset.
 */
internal object ChangePropertyEdits {

    /**
     * One property a Change build can set. [key] is the node field the patch sets. [fields] names
     * the fields of [key] the property covers: none for a plain number, one frame field, or the two
     * fields of a pair ([isPair]).
     */
    enum class Property(
        val label: String,
        val key: String,
        val fields: List<String>,
        val format: InspectorNumberFormat,
        val range: ClosedFloatingPointRange<Double>,
        val step: Double,
    ) {
        Opacity("Opacity", "opacity", emptyList(), InspectorNumberFormat.Percent, 0.0..100.0, 5.0),
        X("X", FRAME, listOf("x"), InspectorNumberFormat.Length, -LENGTH_LIMIT..LENGTH_LIMIT, 1.0),
        Y("Y", FRAME, listOf("y"), InspectorNumberFormat.Length, -LENGTH_LIMIT..LENGTH_LIMIT, 1.0),
        Width("Width", FRAME, listOf("w"), InspectorNumberFormat.Length, 1.0..LENGTH_LIMIT, 1.0),
        Height("Height", FRAME, listOf("h"), InspectorNumberFormat.Length, 1.0..LENGTH_LIMIT, 1.0),
        Offset("Offset", "offset", listOf("x", "y"), InspectorNumberFormat.Length, -LENGTH_LIMIT..LENGTH_LIMIT, 1.0),
        Scale("Scale", "scale", listOf("x", "y"), InspectorNumberFormat.Percent, 5.0..1000.0, 5.0),
        Rotation("Rotation", "rotation", emptyList(), InspectorNumberFormat.Angle, -3600.0..3600.0, 1.0),
        ;

        val isPair: Boolean get() = fields.size == 2

        /** The name of value [index] for screen readers and undo labels: `Scale X`, `Opacity`. */
        fun valueName(index: Int): String = if (isPair) "$label ${fields[index].uppercase()}" else label

        /** A stable id for test tags: `opacity`, `offset`. */
        val id: String get() = name.lowercase()
    }

    /** The properties [build] sets that the inspector can edit, in the menu's order. */
    fun editable(build: Build.Change): List<Property> = Property.entries.filter { isSet(build.set, it) }

    /**
     * What else [build] sets, by name (`Text`, `Text style`, `Code`), for read-only rows. A frame
     * patch that only moves or resizes the element is covered by [editable] already.
     */
    fun otherNames(build: Build.Change): List<String> {
        val rest = LinkedHashMap<String, JsonElement>()
        for ((key, value) in build.set) {
            when (key) {
                in PLAIN_KEYS, in PAIR_KEYS -> Unit
                FRAME -> {
                    // Frame fields reset to `null` have no row: they stay visible as a read-only Frame row.
                    val extra = (value as? JsonObject)?.filter { (k, v) -> k !in FRAME_FIELDS || v is JsonNull }
                    // A frame that is not an object (a reset to `null`) is not a field edit either.
                    if (value !is JsonObject) rest[key] = value else if (!extra.isNullOrEmpty()) rest[key] = JsonObject(extra)
                }
                else -> rest[key] = value
            }
        }
        if (rest.isEmpty()) return emptyList()
        // Frame fields the rows cover are gone, so a leftover frame entry is something else.
        return TimelineDisplayNames.changedProperties(build.copy(set = JsonObject(rest))).map { if (it == "Position" || it == "Size") "Frame" else it }.distinct()
    }

    /**
     * The properties a menu can add to build [buildIndex] of [node]: those it does not set yet. A
     * frame field is offered only when the element has that field before the build: an element that
     * a row or column places has no frame of its own to move.
     */
    fun addable(node: NodeSpec, buildIndex: Int): List<Property> {
        val build = node.builds.getOrNull(buildIndex) as? Build.Change ?: return emptyList()
        val before = JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex)
        return Property.entries.filter { p ->
            !isSet(build.set, p) && (p.key != FRAME || frameField(before, p.fields.single()) != null)
        }
    }

    /** The display values of [property] at the end of build [buildIndex]: one value, or two for a pair. */
    fun values(node: NodeSpec, buildIndex: Int, property: Property): List<Double> =
        displayValues(JsonMergePatch.resolveNodeAfterBuild(node, buildIndex), property)

    /**
     * [node] with build [buildIndex] adding [property] at the value the element has before the
     * build, so adding a property moves nothing until the author edits it.
     */
    fun withAdded(node: NodeSpec, buildIndex: Int, property: Property): NodeSpec {
        val before = JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex)
        return updateChange(node, buildIndex) { set -> write(set, property, displayValues(before, property), before) }
    }

    /** [node] with build [buildIndex] setting value [index] of [property] to the display value [value]. */
    fun withValue(node: NodeSpec, buildIndex: Int, property: Property, index: Int, value: Double): NodeSpec {
        val current = values(node, buildIndex, property).toMutableList()
        if (index !in current.indices) return node
        current[index] = value.coerceIn(property.range)
        val before = JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex)
        return updateChange(node, buildIndex) { set -> write(set, property, current, before) }
    }

    /**
     * [node] with build [buildIndex] no longer setting [property]. An emptied frame patch goes too.
     * When the frame patch is left resetting every other field the element had before the build, it
     * goes back to one whole-frame reset, as it was before the field was added.
     */
    fun withRemoved(node: NodeSpec, buildIndex: Int, property: Property): NodeSpec {
        val before = JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex)
        return updateChange(node, buildIndex) { set ->
            val next = LinkedHashMap(set)
            if (property.key == FRAME) {
                val field = property.fields.single()
                val frame = (set[FRAME] as? JsonObject)?.let { LinkedHashMap(it) } ?: return@updateChange set
                frame.remove(field)
                val wholeReset = frame.isNotEmpty() && frame.values.all { it is JsonNull } &&
                    priorFrame(before).keys.all { it == field || it in frame }
                when {
                    frame.isEmpty() -> next.remove(FRAME)
                    wholeReset -> next[FRAME] = JsonNull
                    else -> next[FRAME] = JsonObject(frame)
                }
            } else {
                next.remove(property.key)
            }
            JsonObject(next)
        }
    }

    /** A frame field counts as set only with a value: a field reset to `null` is not a number to edit. */
    private fun isSet(set: JsonObject, property: Property): Boolean = when (property.key) {
        FRAME -> (set[FRAME] as? JsonObject)?.get(property.fields.single()).let { it != null && it !is JsonNull }
        else -> set.containsKey(property.key)
    }

    private fun displayValues(node: NodeSpec, property: Property): List<Double> = when (property) {
        Property.Opacity -> listOf(node.opacity * 100.0)
        Property.Rotation -> listOf(node.rotation)
        Property.X, Property.Y, Property.Width, Property.Height -> listOf(frameField(node, property.fields.single()) ?: 0.0)
        Property.Offset -> listOf(node.offset?.x ?: 0.0, node.offset?.y ?: 0.0)
        Property.Scale -> (node.scale ?: ScaleValue.Identity).let { listOf(it.scaleX * 100.0, it.scaleY * 100.0) }
    }

    private fun frameField(node: NodeSpec, field: String): Double? = node.frame?.let {
        when (field) {
            "x" -> it.x
            "y" -> it.y
            "w" -> it.w
            "h" -> it.h
            else -> null
        }
    }

    /** The frame fields [node] has, as JSON: the prior state a frame reset expands against. */
    private fun priorFrame(node: NodeSpec): JsonObject =
        JsonObject(FRAME_FIELDS.mapNotNull { f -> frameField(node, f)?.let { f to JsonPrimitive(it) } }.toMap())

    /**
     * [set] with [property] written from its display [values]: stored units, rounded as the field
     * shows them. [before] is the element before the build: a frame field added to a frame reset
     * keeps the other fields reset instead of bringing back their earlier values.
     */
    private fun write(set: JsonObject, property: Property, values: List<Double>, before: NodeSpec): JsonObject {
        val next = LinkedHashMap(set)
        when (property) {
            Property.Opacity -> next[property.key] = JsonPrimitive(round(values[0] / 100.0, 2))
            Property.Rotation -> next[property.key] = JsonPrimitive(round(values[0], 1))
            Property.X, Property.Y, Property.Width, Property.Height -> {
                val delta = JsonObject(mapOf(FRAME to JsonObject(mapOf(property.fields.single() to JsonPrimitive(round(values[0], 1))))))
                val prior = JsonObject(mapOf(FRAME to priorFrame(before)))
                return JsonMergePatch.composeSetPatch(set, delta, priorState = prior)
            }
            Property.Offset -> next[property.key] = pair(round(values[0], 1), round(values[1], 1))
            Property.Scale -> {
                val x = round(values[0] / 100.0, 4)
                val y = round(values[1] / 100.0, 4)
                // A uniform scale stays one number, as an author would write it.
                next[property.key] = if (x == y) JsonPrimitive(x) else pair(x, y)
            }
        }
        return JsonObject(next)
    }

    private fun pair(x: Double, y: Double) = JsonObject(linkedMapOf("x" to JsonPrimitive(x), "y" to JsonPrimitive(y)))

    private fun round(value: Double, decimals: Int): Double {
        var factor = 1.0
        repeat(decimals) { factor *= 10.0 }
        return (value * factor).roundToLong() / factor
    }

    private fun updateChange(node: NodeSpec, buildIndex: Int, transform: (JsonObject) -> JsonObject): NodeSpec {
        val build = node.builds.getOrNull(buildIndex) as? Build.Change ?: return node
        val updated = build.copy(set = transform(build.set))
        if (updated == build) return node
        // A motion path of this build, or of a later one, still ends where its move ends.
        return MotionPathEnds.follow(node, node.copy(builds = node.builds.toMutableList().also { it[buildIndex] = updated }))
    }

    private const val FRAME = "frame"
    private const val LENGTH_LIMIT = 100_000.0
    private val FRAME_FIELDS = setOf("x", "y", "w", "h")
    private val PLAIN_KEYS = setOf("opacity", "rotation")
    private val PAIR_KEYS = setOf("offset", "scale")
}

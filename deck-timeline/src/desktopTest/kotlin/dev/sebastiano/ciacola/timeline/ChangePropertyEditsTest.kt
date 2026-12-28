package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.timeline.ChangePropertyEdits.Property
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The Changes section's edits: list, edit, remove and add what a Change build moves (#486). */
class ChangePropertyEditsTest {

    private fun node(set: JsonObject, vararg earlier: Build) = NodeSpec(
        id = "card",
        frame = FrameSpec(x = 100.0, y = 50.0, w = 300.0, h = 200.0),
        opacity = 0.8,
        text = TextPayload(RichTextValue.Plain("Hello")),
        builds = earlier.toList() + Build.Change(beat = 2, set = set, durationMs = 400),
    )

    private val NodeSpec.change: Build.Change get() = builds.last() as Build.Change
    private val NodeSpec.lastIndex: Int get() = builds.lastIndex

    @Test
    fun listsTheEditablePropertiesInMenuOrderAndTheRestByName() {
        val n = node(
            buildJsonObject {
                put("scale", 1.2)
                put("opacity", 0)
                put("frame", buildJsonObject { put("x", 10); put("w", 20) })
                put("text", buildJsonObject { put("value", "Bye") })
            },
        )
        assertEquals(listOf(Property.Opacity, Property.X, Property.Width, Property.Scale), ChangePropertyEdits.editable(n.change))
        assertEquals(listOf("Text"), ChangePropertyEdits.otherNames(n.change))
    }

    @Test
    fun valuesAreTheElementsStateAtTheEndOfTheBuildInDisplayUnits() {
        val n = node(buildJsonObject { put("opacity", 0.25); put("scale", buildJsonObject { put("x", 1.5); put("y", 0.5) }) })
        assertEquals(listOf(25.0), ChangePropertyEdits.values(n, n.lastIndex, Property.Opacity))
        assertEquals(listOf(150.0, 50.0), ChangePropertyEdits.values(n, n.lastIndex, Property.Scale))
        // Not set by this build: the value it has anyway.
        assertEquals(listOf(100.0), ChangePropertyEdits.values(n, n.lastIndex, Property.X))
    }

    @Test
    fun editingOneValueOfAPairWritesTheWholePair() {
        val n = node(buildJsonObject { put("opacity", 0) })
        val added = ChangePropertyEdits.withAdded(n, n.lastIndex, Property.Offset)
        assertEquals(buildJsonObject { put("x", 0.0); put("y", 0.0) }, added.change.set["offset"])

        val edited = ChangePropertyEdits.withValue(added, added.lastIndex, Property.Offset, 1, -40.0)
        assertEquals(buildJsonObject { put("x", 0.0); put("y", -40.0) }, edited.change.set["offset"])
        assertEquals(listOf(0.0, -40.0), ChangePropertyEdits.values(edited, edited.lastIndex, Property.Offset))
    }

    @Test
    fun aValueTheAuthorDidNotTypeKeepsItsExactNumber() {
        val exact = node(buildJsonObject { }).copy(
            frame = FrameSpec(x = 100.25, y = 50.0, w = 300.0, h = 200.0),
            opacity = 0.855,
            rotation = 12.34,
            offset = Vec2(x = 1.26, y = 2.0),
        )
        fun added(property: Property) = ChangePropertyEdits.withAdded(exact, exact.lastIndex, property)
        assertEquals(JsonPrimitive(0.855), added(Property.Opacity).change.set["opacity"])
        assertEquals(JsonPrimitive(12.34), added(Property.Rotation).change.set["rotation"])
        assertEquals(buildJsonObject { put("x", 100.25) }, added(Property.X).change.set["frame"])

        val offset = added(Property.Offset)
        assertEquals(buildJsonObject { put("x", 1.26); put("y", 2.0) }, offset.change.set["offset"])
        val edited = ChangePropertyEdits.withValue(offset, offset.lastIndex, Property.Offset, 1, -40.04)
        assertEquals(buildJsonObject { put("x", 1.26); put("y", -40.0) }, edited.change.set["offset"], "only Y was typed")
    }

    @Test
    fun scaleStaysOneNumberWhileBothAxesMatch() {
        val n = node(buildJsonObject { put("scale", 2) })
        val stretched = ChangePropertyEdits.withValue(n, n.lastIndex, Property.Scale, 0, 300.0)
        assertEquals(buildJsonObject { put("x", 3.0); put("y", 2.0) }, stretched.change.set["scale"])
        val even = ChangePropertyEdits.withValue(stretched, stretched.lastIndex, Property.Scale, 1, 300.0)
        assertEquals(JsonPrimitive(3.0), even.change.set["scale"])
    }

    @Test
    fun opacityIsStoredAsAFractionAndClampedToTheFieldsRange() {
        val n = node(buildJsonObject { put("opacity", 1) })
        assertEquals(JsonPrimitive(0.35), ChangePropertyEdits.withValue(n, n.lastIndex, Property.Opacity, 0, 35.0).change.set["opacity"])
        assertEquals(JsonPrimitive(1.0), ChangePropertyEdits.withValue(n, n.lastIndex, Property.Opacity, 0, 140.0).change.set["opacity"])
    }

    @Test
    fun addingAPropertyStartsAtTheValueBeforeTheBuildSoNothingMoves() {
        // An earlier change rotates the card; a new Rotation on the later build starts from there.
        val earlier = Build.Change(beat = 1, set = buildJsonObject { put("rotation", 15) })
        val n = node(buildJsonObject { put("opacity", 0) }, earlier)
        val added = ChangePropertyEdits.withAdded(n, n.lastIndex, Property.Rotation)
        assertEquals(JsonPrimitive(15.0), added.change.set["rotation"])
        val withOpacity = node(JsonObject(emptyMap()))
        assertEquals(JsonPrimitive(0.8), ChangePropertyEdits.withAdded(withOpacity, withOpacity.lastIndex, Property.Opacity).change.set["opacity"])
        val withY = ChangePropertyEdits.withAdded(withOpacity, withOpacity.lastIndex, Property.Y)
        assertEquals(buildJsonObject { put("y", 50.0) }, withY.change.set["frame"])
    }

    @Test
    fun theAddMenuOffersOnlyWhatTheBuildDoesNotSetAndFrameFieldsTheElementHas() {
        val n = node(buildJsonObject { put("opacity", 0); put("frame", buildJsonObject { put("x", 0) }) })
        val addable = ChangePropertyEdits.addable(n, n.lastIndex)
        assertFalse(Property.Opacity in addable)
        assertFalse(Property.X in addable)
        assertTrue(Property.Y in addable && Property.Scale in addable && Property.Rotation in addable)

        // A row or column places this element: it has no frame of its own to move or resize.
        val placed = n.copy(frame = null)
        assertTrue(ChangePropertyEdits.addable(placed, placed.lastIndex).none { it.key == "frame" })
    }

    @Test
    fun removingAPropertyDropsItAndAnEmptiedFramePatch() {
        val n = node(buildJsonObject { put("opacity", 0); put("frame", buildJsonObject { put("x", 10) }) })
        val noX = ChangePropertyEdits.withRemoved(n, n.lastIndex, Property.X)
        assertEquals(buildJsonObject { put("opacity", 0) }, noX.change.set)
        val nothing = ChangePropertyEdits.withRemoved(noX, noX.lastIndex, Property.Opacity)
        assertEquals(JsonObject(emptyMap()), nothing.change.set)
        assertEquals(emptyList(), ChangePropertyEdits.editable(nothing.change))
        // Timing and the rest of the build stay.
        assertEquals(400, nothing.change.durationMs)
    }

    @Test
    fun aPairThatTheBaseNodeAlreadyHasStartsFromIt() {
        val n = node(JsonObject(emptyMap())).copy(offset = Vec2(4.0, 6.0), scale = ScaleValue.NonUniform(1.0, 2.0))
        assertEquals(buildJsonObject { put("x", 4.0); put("y", 6.0) }, ChangePropertyEdits.withAdded(n, n.lastIndex, Property.Offset).change.set["offset"])
        assertEquals(buildJsonObject { put("x", 1.0); put("y", 2.0) }, ChangePropertyEdits.withAdded(n, n.lastIndex, Property.Scale).change.set["scale"])
    }

    @Test
    fun addingAFrameFieldToAFrameResetKeepsTheOtherFieldsReset() {
        val n = node(buildJsonObject { put("frame", JsonNull) })
        assertEquals(listOf("Frame"), ChangePropertyEdits.otherNames(n.change))
        assertTrue(Property.X in ChangePropertyEdits.addable(n, n.lastIndex))

        val withX = ChangePropertyEdits.withAdded(n, n.lastIndex, Property.X)
        assertEquals(
            buildJsonObject { put("x", 100.0); put("y", JsonNull); put("w", JsonNull); put("h", JsonNull) },
            withX.change.set["frame"],
        )
        assertEquals(FrameSpec(x = 100.0), JsonMergePatch.resolveNodeAfterBuild(withX, withX.lastIndex).frame)
        // Only X has a row; the other fields stay reset and show as a read-only Frame row.
        assertEquals(listOf(Property.X), ChangePropertyEdits.editable(withX.change))
        assertEquals(listOf("Frame"), ChangePropertyEdits.otherNames(withX.change))
        assertTrue(Property.Y in ChangePropertyEdits.addable(withX, withX.lastIndex))

        val moved = ChangePropertyEdits.withValue(withX, withX.lastIndex, Property.X, 0, 240.0)
        assertEquals(FrameSpec(x = 240.0), JsonMergePatch.resolveNodeAfterBuild(moved, moved.lastIndex).frame)
    }

    @Test
    fun removingTheAddedFrameFieldRestoresTheFrameReset() {
        val n = node(buildJsonObject { put("opacity", 0); put("frame", JsonNull) })
        val withX = ChangePropertyEdits.withAdded(n, n.lastIndex, Property.X)
        val back = ChangePropertyEdits.withRemoved(withX, withX.lastIndex, Property.X)
        assertEquals(n.change.set, back.change.set)
        assertEquals(
            JsonMergePatch.resolveNodeAfterBuild(n, n.lastIndex),
            JsonMergePatch.resolveNodeAfterBuild(back, back.lastIndex),
        )

        // A frame patch that resets only some fields is not a whole reset: it stays as written.
        val partial = node(buildJsonObject { put("frame", buildJsonObject { put("x", 10); put("y", JsonNull) }) })
        val noX = ChangePropertyEdits.withRemoved(partial, partial.lastIndex, Property.X)
        assertEquals(buildJsonObject { put("y", JsonNull) }, noX.change.set["frame"])
    }

    @Test
    fun editingThePositionOfABuildWithAPathMovesTheEndOfItsPath() {
        val n = node(buildJsonObject { put("frame", buildJsonObject { put("x", 300); put("y", 50) }) }).let {
            it.copy(builds = listOf(it.change.copy(path = "M 0 0 L 200 0")))
        }
        val moved = ChangePropertyEdits.withValue(n, n.lastIndex, Property.X, 0, 400.0)
        assertEquals("M 0 0 L 300 0", moved.change.path)
        val without = ChangePropertyEdits.withRemoved(moved, moved.lastIndex, Property.X)
        assertEquals("M 0 0 L 0 0", without.change.path)
    }
}

package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals

/** `padding` in a `change` build: `horizontal` and `vertical` change the sides they stand for. */
class PaddingPatchTest {
    private fun step(beat: Int, vararg sides: Pair<String, JsonElement>) = Build.Change(
        beat = beat,
        set = buildJsonObject {
            put("stack", buildJsonObject { put("padding", buildJsonObject { sides.forEach { (key, value) -> put(key, value) } }) })
        },
    )

    private fun number(value: Double) = JsonPrimitive(value)

    private fun box(vararg builds: Build) = NodeSpec(
        id = "box",
        stack = ContainerPayload(padding = PaddingSpec(left = 10.0, top = 20.0, right = 10.0, bottom = 20.0)),
        builds = builds.toList(),
    )

    private fun NodeSpec.paddingAt(beat: Int) = JsonMergePatch.resolveNodeAtBeat(this, beat).stack?.padding

    private fun paddingAt(beat: Int, vararg builds: Build): PaddingSpec? = box(*builds).paddingAt(beat)

    private fun edit(side: String, value: Double) = JsonMergePatch.nestedPatch(listOf("stack", "padding", side), number(value))

    @Test
    fun `horizontal in a step moves the left and right sides`() {
        assertEquals(PaddingSpec(40.0, 20.0, 40.0, 20.0), paddingAt(1, step(1, "horizontal" to number(40.0))))
        assertEquals(PaddingSpec(10.0, 5.0, 10.0, 5.0), paddingAt(1, step(1, "vertical" to number(5.0))))
    }

    @Test
    fun `a side in the same step wins over the shorthand`() {
        val change = step(1, "horizontal" to number(40.0), "left" to number(8.0))
        assertEquals(PaddingSpec(8.0, 20.0, 40.0, 20.0), paddingAt(1, change))
    }

    @Test
    fun `later steps go on from the earlier ones`() {
        val first = step(1, "horizontal" to number(40.0))
        assertEquals(PaddingSpec(60.0, 20.0, 60.0, 20.0), paddingAt(2, first, step(2, "horizontal" to number(60.0))))
        assertEquals(PaddingSpec(0.0, 20.0, 0.0, 20.0), paddingAt(2, first, step(2, "horizontal" to JsonNull)))
    }

    @Test
    fun `an edit of one side on all steps wins over the shorthand of a step`() {
        val edited = JsonMergePatch.applyToAllBeats(box(step(1, "horizontal" to number(40.0))), edit("left", 8.0))
        assertEquals(PaddingSpec(8.0, 20.0, 10.0, 20.0), edited.paddingAt(0))
        assertEquals(PaddingSpec(8.0, 20.0, 40.0, 20.0), edited.paddingAt(1), "the right side of the step stays")
    }

    @Test
    fun `an edit of the shorthand on all steps wins over a side of a step`() {
        val edited = JsonMergePatch.applyToAllBeats(box(step(1, "left" to number(30.0))), edit("horizontal", 8.0))
        assertEquals(PaddingSpec(8.0, 20.0, 8.0, 20.0), edited.paddingAt(1))
    }

    @Test
    fun `an edit of the shorthand on a step wins over a side of that step`() {
        val edited = JsonMergePatch.applyEditAtBeat(box(step(1, "left" to number(30.0))), 1, edit("horizontal", 8.0))
        assertEquals(PaddingSpec(8.0, 20.0, 8.0, 20.0), edited.paddingAt(1))
    }

    @Test
    fun `a reset of one side on a step wins over its shorthand`() {
        val reset = JsonMergePatch.resetAtBeat(box(step(1, "horizontal" to number(40.0))), 1, listOf("stack", "padding", "left"))
        assertEquals(PaddingSpec(0.0, 20.0, 40.0, 20.0), reset.paddingAt(1))
    }

    @Test
    fun `an edit of another side keeps a reset of the shorthand`() {
        val node = box(step(1, "horizontal" to number(40.0)), step(2, "horizontal" to JsonNull))
        assertEquals(PaddingSpec(0.0, 20.0, 0.0, 20.0), node.paddingAt(2))
        val onStep = JsonMergePatch.applyEditAtBeat(node, 2, edit("top", 5.0))
        assertEquals(PaddingSpec(0.0, 5.0, 0.0, 20.0), onStep.paddingAt(2))
        val onAllSteps = JsonMergePatch.applyToAllBeats(node, edit("top", 5.0))
        assertEquals(PaddingSpec(0.0, 5.0, 0.0, 20.0), onAllSteps.paddingAt(2))
    }

    @Test
    fun `a reset of one side also works on a shorthand from an earlier step`() {
        val node = NodeSpec(
            id = "box",
            stack = ContainerPayload(),
            builds = listOf(step(1, "horizontal" to number(40.0), "top" to number(20.0)), step(2, "left" to JsonNull)),
        )
        assertEquals(PaddingSpec(40.0, 20.0, 40.0, 0.0), node.paddingAt(1))
        assertEquals(PaddingSpec(0.0, 20.0, 40.0, 0.0), node.paddingAt(2), "a reset side does not fall back to the shorthand")
    }
}

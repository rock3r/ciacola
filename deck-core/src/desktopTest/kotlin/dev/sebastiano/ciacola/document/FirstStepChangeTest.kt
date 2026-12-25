package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals

/** A `change` on the first step is how the element rests there, so effects on that step play on the changed element. */
class FirstStepChangeTest {

    private fun opacity(beat: Int, value: Double) = Build.Change(beat = beat, set = buildJsonObject { put("opacity", value) })

    private fun node(beat: Int) = NodeSpec(
        id = "title",
        text = TextPayload(value = RichTextValue.Plain("Title")),
        builds = listOf(Build.Enter(beat = beat, effect = "dissolve"), opacity(beat, 0.5), opacity(beat, 0.2)),
    )

    @Test
    fun `an effect on the first step plays on the changed element`() {
        assertEquals(0.2, JsonMergePatch.resolveNodeBeforeBuild(node(0), 0).opacity)
        assertEquals(0.2, JsonMergePatch.resolveNodeAfterBuild(node(0), 0).opacity)
    }

    @Test
    fun `a change on the first step still sees only the changes before it`() {
        assertEquals(1.0, JsonMergePatch.resolveNodeBeforeBuild(node(0), 1).opacity)
        assertEquals(0.5, JsonMergePatch.resolveNodeAfterBuild(node(0), 1).opacity)
        assertEquals(0.5, JsonMergePatch.resolveNodeBeforeBuild(node(0), 2).opacity)
    }

    @Test
    fun `an effect on a later step still plays before the changes after it`() {
        assertEquals(1.0, JsonMergePatch.resolveNodeAfterBuild(node(1), 0).opacity)
    }
}

package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TrackKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A Change build names what it changes, and its text matching unit is editable. */
class ChangeBuildInspectorTest {

    private fun change(set: JsonObject, morph: TextMorphSpec? = null) = Build.Change(beat = 1, set = set, morph = morph)

    @Test
    fun changeLabelsNameTheChangedProperties() {
        val text = change(buildJsonObject { put("text", buildJsonObject { put("value", "It's just alpha, right?") }) })
        assertEquals("Change · Text", TimelineDisplayNames.buildKindLabel(text, TrackKind.Enter))

        val move = change(buildJsonObject { put("frame", buildJsonObject { put("x", 10); put("w", 200) }) })
        assertEquals("Change · Position, Size", TimelineDisplayNames.changeLabel(move))

        val many = change(
            buildJsonObject {
                put("text", buildJsonObject { put("value", "a"); put("size", 40) })
                put("frame", buildJsonObject { put("y", 4) })
            },
        )
        assertEquals("Change · Text, Text style +1", TimelineDisplayNames.changeLabel(many))
        assertEquals("Change", TimelineDisplayNames.changeLabel(change(JsonObject(emptyMap()))))
    }

    @Test
    fun matchByKeepsTheInheritedMorphAndChangesOnlyTheUnit() {
        val node = NodeSpec(
            id = "t",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 100.0, h = 40.0),
            text = TextPayload(RichTextValue.Plain("one two"), morph = TextMorphSpec(pruneStopwords = false)),
        )
        val build = change(buildJsonObject { put("text", buildJsonObject { put("value", "one three") }) })
        val updated = BuildChangeEdits.withMorphBy(build, node, MorphBy.Character) as Build.Change
        assertEquals(TextMorphSpec(by = MorphBy.Character, pruneStopwords = false), updated.morph)

        val again = BuildChangeEdits.withMorphBy(updated, node, MorphBy.Line) as Build.Change
        assertEquals(TextMorphSpec(by = MorphBy.Line, pruneStopwords = false), again.morph)
        assertEquals("Letter", BuildChangeEdits.matchLabel(MorphBy.Character))
    }
}

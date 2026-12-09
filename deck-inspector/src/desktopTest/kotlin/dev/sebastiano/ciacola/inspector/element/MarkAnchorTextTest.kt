package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The Mark inspector measures a mark's range against the text shown on the active step. */
class MarkAnchorTextTest {

    private val slide = SlideSpec(
        id = "s",
        nodes = listOf(
            NodeSpec(
                id = "t",
                text = TextPayload(RichTextValue.Plain("Hi")),
                builds = listOf(Build.Change(beat = 1, set = buildJsonObject { putJsonObject("text") { put("value", "Hello world") } })),
            ),
        ),
    )

    @Test
    fun `the anchor text is the one shown on the active step`() {
        assertEquals("Hi", markAnchorTextAt(slide, "t", 0))
        assertEquals("Hello world", markAnchorTextAt(slide, "t", 1))
        assertEquals("Hello world", markAnchorTextAt(slide, "t", 2))
    }

    @Test
    fun `a missing anchor has no text`() {
        assertNull(markAnchorTextAt(slide, "missing", 1))
        assertNull(markAnchorTextAt(null, "t", 0))
    }
}

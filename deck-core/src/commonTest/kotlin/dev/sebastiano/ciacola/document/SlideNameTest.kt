package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Slide names for headers and breadcrumbs never leak code, emoji or raw ids (#174). */
class SlideNameTest {

    private fun text(id: String, value: String, style: String? = null) =
        NodeSpec(id = id, text = TextPayload(value = RichTextValue.Plain(value), style = style))
    private fun specimen(id: String, ref: String) = NodeSpec(id = id, specimen = SpecimenPayload(ref = ref))

    @Test
    fun `an authored title that reads as a name is kept`() {
        assertEquals("THANK YOU!", slideName(SlideSpec(id = "s", title = " THANK YOU! ")))
        assertEquals("…in the beginning, there was OpenGL", slideName(SlideSpec(id = "s", title = "…in the beginning, there was OpenGL")))
    }

    @Test
    fun `code as a title falls back to the slide's first heading`() {
        val slide = SlideSpec(
            id = "s44",
            title = "float d = vec3 color = vec3(step(d, 0.)); return vec4(color,...",
            nodes = listOf(text("b", "uv = fragCoord / iResolution"), text("t", "SDF union and subtraction", style = "title")),
        )
        assertEquals("SDF union and subtraction", slideName(slide))
    }

    @Test
    fun `an emoji-only title with only body text has no name, so it shows as Slide N`() {
        val slide = SlideSpec(id = "s47", title = "🥰", nodes = listOf(text("t", "Enjoy losing your sanity with shaders")))
        assertNull(slideName(slide))
    }

    @Test
    fun `a raw specimen id as a title falls back to the specimen's name`() {
        val slide = SlideSpec(id = "s125", title = "njpt.jewelMarkdownSplitDemo", nodes = listOf(specimen("sp", "njpt.jewelMarkdownSplitDemo")))
        assertEquals("Jewel Markdown Split Demo", slideName(slide))
    }

    @Test
    fun `a slide with nothing usable has no name`() {
        assertNull(slideName(SlideSpec(id = "s", title = "🧐")))
        assertNull(slideName(SlideSpec(id = "s", title = null, nodes = listOf(text("t", "😮")))))
    }
}

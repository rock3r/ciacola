package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Slide clip titles and node names are cut by the width they have, not by a character count (#515). */
class TimelineHeaderLabelsTest {

    /** Each character is 7px wide, as a rough 11sp label. */
    private val width: (String) -> Int = { it.length * 7 }

    @Test
    fun `a slide clip shows its whole label when it fits`() {
        assertEquals("3 · Ambient", slideChipLabel("3 · Ambient", sceneIndex = 2, availablePx = 200, widthOf = width))
    }

    @Test
    fun `a slide clip cuts its name by width while one letter of it still fits`() {
        // "3 · A…" is 6 characters, 42px: the label is drawn with an ellipsis.
        assertEquals("3 · Ambient", slideChipLabel("3 · Ambient", sceneIndex = 2, availablePx = 42, widthOf = width))
    }

    @Test
    fun `a narrow slide clip keeps its number instead of a dangling separator`() {
        // At the minimum window size the clip used to read "3 ·…" or nothing at all.
        assertEquals("3", slideChipLabel("3 · Ambient", sceneIndex = 2, availablePx = 41, widthOf = width))
        assertEquals("12", slideChipLabel("Slide 12", sceneIndex = 11, availablePx = 30, widthOf = width))
    }

    @Test
    fun `a clip with room for only a number still gets label bounds`() {
        val density = 2f
        // 6dp of padding on the left and 4dp kept free on the right leave 8dp for the number.
        val bounds = assertNotNull(slideLabelBoundsPx(0f, 18f * density, 0f, 0f, 800f, 0f, 4f * density, density))
        assertEquals(8 * density.toInt(), bounds.second)
    }

    @Test
    fun `a text node's name is its whole text`() {
        val node = NodeSpec(id = "s1:lead", text = TextPayload(value = RichTextValue.Plain("A scene begins with one detail that matters")))
        assertEquals("A scene begins with one detail that matters", TimelineDisplayNames.nodeName(node, "s1:lead"))
    }
}

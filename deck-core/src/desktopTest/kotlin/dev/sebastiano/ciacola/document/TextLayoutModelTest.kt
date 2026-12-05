package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Text boxes and text areas: the `layout` and `verticalAlign` keys of a text payload. */
class TextLayoutModelTest {

    private fun deckWith(text: TextPayload) = DeckDocument(
        id = "text-layout",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(NodeSpec(id = "t", frame = FrameSpec(x = 100.0, y = 100.0, w = 600.0, h = 200.0), text = text)),
            ),
        ),
    )

    @Test
    fun `a text node without layout is a text area and prints no new keys`() {
        val doc = deckWith(TextPayload(value = RichTextValue.Plain("Existing text")))
        val text = doc.slides.single().nodes.single().text!!
        assertFalse(text.isTextBox, "existing text nodes load as text areas")

        val printed = CanonicalJson.print(doc)
        assertTrue("\"layout\"" !in printed && "\"verticalAlign\"" !in printed, printed)
    }

    @Test
    fun `layout and verticalAlign survive a save and load`() {
        for (payload in listOf(
            TextPayload(value = RichTextValue.Plain("Box"), layout = TextLayouts.BOX),
            TextPayload(value = RichTextValue.Plain("Area"), layout = TextLayouts.AREA, verticalAlign = TextVerticalAligns.BOTTOM),
            TextPayload(value = RichTextValue.Plain("Middle"), verticalAlign = TextVerticalAligns.MIDDLE),
        )) {
            val doc = deckWith(payload)
            val printed = CanonicalJson.print(doc)
            val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed), printed)
            assertEquals(doc, decoded.document)
            assertEquals(printed, CanonicalJson.print(decoded.document))
        }
        assertTrue(TextPayload(value = RichTextValue.Plain("Box"), layout = TextLayouts.BOX).isTextBox)
    }

    @Test
    fun `unknown layout and verticalAlign values are lint errors`() {
        val bad = deckWith(TextPayload(value = RichTextValue.Plain("x"), layout = "frame", verticalAlign = "center"))
        val codes = DeckDocumentCodec.validate(bad).map { it.code }
        assertTrue("INVALID_TEXT_LAYOUT" in codes, "$codes")
        assertTrue("INVALID_TEXT_VERTICAL_ALIGN" in codes, "$codes")

        val good = deckWith(TextPayload(value = RichTextValue.Plain("x"), layout = TextLayouts.BOX, verticalAlign = TextVerticalAligns.TOP))
        val goodCodes = DeckDocumentCodec.validate(good).map { it.code }
        assertTrue(goodCodes.none { it.startsWith("INVALID_TEXT_") }, "$goodCodes")
    }

    @Test
    fun `a text box has no layout height and a widthless box never wraps at its parent`() {
        fun slideWith(text: TextPayload, frame: FrameSpec) =
            SlideSpec(id = "s", nodes = listOf(NodeSpec(id = "t", frame = frame, text = text)))
        val box = TextPayload(value = RichTextValue.Plain("Box"), layout = TextLayouts.BOX)
        val area = TextPayload(value = RichTextValue.Plain("Area"))

        val widthlessBox = assertIs<DocumentTransformResult.Determined>(
            CrossSlideGeometry.computeDocumentTransform(slideWith(box, FrameSpec(x = 10.0, y = 0.0, h = 200.0)), "t"),
        )
        assertEquals(Double.POSITIVE_INFINITY, widthlessBox.availableWidth)
        assertEquals(null, widthlessBox.height, "a box ignores a stored height")

        val widthlessArea = assertIs<DocumentTransformResult.Determined>(
            CrossSlideGeometry.computeDocumentTransform(slideWith(area, FrameSpec(x = 10.0, y = 0.0, h = 200.0)), "t"),
        )
        assertEquals(StageSize().width - 10.0, widthlessArea.availableWidth, "an area still wraps at the parent width")
        assertEquals(200.0, widthlessArea.height)

        val nodeBox = NodeSpec(id = "b", frame = FrameSpec(x = 0.0, y = 0.0, h = 200.0), text = box)
        assertTrue(nodeBox.isWidthlessTextBox)
        assertEquals(null, nodeBox.layoutFrameHeight)
        assertFalse(nodeBox.copy(frame = FrameSpec(w = 100.0)).isWidthlessTextBox)
        assertFalse(nodeBox.copy(text = area).isWidthlessTextBox)
    }
}

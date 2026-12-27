package dev.sebastiano.ciacola.document

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The `mark` node: JSON, lint, geometry, the pen, the marker band and range remapping. */
class MarkNodeTest {

    private fun deck(mark: MarkPayload, text: String = "Draw attention here", markParent: String? = null): DeckDocument {
        val textNode = NodeSpec(id = "t", frame = FrameSpec(100.0, 100.0, 1200.0, 200.0), text = TextPayload(RichTextValue.Plain(text)))
        val markNode = NodeSpec(id = "m", mark = mark, builds = listOf(Build.Enter(beat = 1, effect = "draw"), Build.Exit(beat = 2, effect = "erase")))
        val nodes = when (markParent) {
            "row" -> listOf(textNode, NodeSpec(id = "r", frame = FrameSpec(0.0, 0.0, 100.0, 100.0), row = ContainerPayload(children = listOf(markNode))))
            else -> listOf(markNode, textNode)
        }
        return DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "marks",
            slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()), nodes = nodes)),
        )
    }

    private fun codes(d: DeckDocument) = DeckDocumentCodec.validate(d).map { it.code }

    @Test
    fun `marks round-trip canonically and a well-formed mark lints clean`() {
        val d = deck(MarkPayload(anchor = "t", start = 5, end = 14, style = "underline", color = "#FF0000", thickness = 0.1, seed = 3))
        val printed = CanonicalJson.print(d)
        assertTrue("\"mark\": {" in printed && "\"anchor\": \"t\"" in printed, printed)
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed)).document
        assertEquals(printed, CanonicalJson.print(decoded))
        assertEquals(d.slides.single().nodes.first().mark, decoded.slides.single().nodes.first().mark)
        assertEquals(NodeKind.Mark, d.slides.single().nodes.first().kind)
        val c = codes(d)
        assertTrue(c.none { it.startsWith("MARK_") || it.contains("UNKNOWN") || it.startsWith("EFFECT_") }, "$c")
    }

    @Test
    fun `a mark with only an anchor reads its defaults`() {
        val text = """
            { "format": $CURRENT_DECK_FORMAT_VERSION, "id": "d", "slides": [ { "id": "s", "nodes": [
              { "id": "m", "mark": { "anchor": "t" } },
              { "id": "t", "frame": { "x": 0, "y": 0, "w": 400, "h": 100 }, "text": { "value": "Hello" } }
            ] } ] }
        """.trimIndent()
        val mark = assertNotNull(assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(text)).document.slides.single().nodes.first().mark)
        assertEquals(MarkStyles.HIGHLIGHTER, MarkStyles.styleOf(mark))
        assertEquals(MarkStyles.SHAPE_MARKER, MarkStyles.shapeOf(mark))
        assertEquals(0.4, MarkStyles.opacityOf(mark, MarkStyles.HIGHLIGHTER))
        assertEquals(0 until 5, mark.clampedRange(5))
    }

    @Test
    fun `lint warns about bad anchors, ranges, styles and placement without failing to load`() {
        assertTrue("MARK_UNKNOWN_ANCHOR" in codes(deck(MarkPayload(anchor = "nope"))))
        val notText = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "d",
            slides = listOf(
                SlideSpec(
                    id = "s",
                    nodes = listOf(
                        NodeSpec(id = "m", mark = MarkPayload(anchor = "box")),
                        NodeSpec(id = "box", frame = FrameSpec(0.0, 0.0, 10.0, 10.0), shape = ShapePayload(geometry = ShapeGeometry.Rect)),
                    ),
                ),
            ),
        )
        assertTrue("MARK_ANCHOR_NOT_TEXT" in codes(notText))
        assertTrue("MARK_RANGE_INVALID" in codes(deck(MarkPayload(anchor = "t", start = 6, end = 3))))
        assertTrue("MARK_RANGE_INVALID" in codes(deck(MarkPayload(anchor = "t", start = 50))))
        assertTrue("MARK_RANGE_INVALID" in codes(deck(MarkPayload(anchor = "t", start = 0, end = 99))))
        assertTrue("MARK_UNKNOWN_STYLE" in codes(deck(MarkPayload(anchor = "t", style = "squiggle"))))
        assertTrue("MARK_UNKNOWN_SHAPE" in codes(deck(MarkPayload(anchor = "t", shape = "blob"))))
        assertTrue("MARK_IN_FLOW_CONTAINER" in codes(deck(MarkPayload(anchor = "t"), markParent = "row")))
        // All of them are lint warnings: the deck still loads.
        val issues = DeckDocumentCodec.validate(deck(MarkPayload(anchor = "nope", style = "squiggle")))
        assertTrue(issues.filter { it.code.startsWith("MARK_") }.all { it.severity == IssueSeverity.LintWarning })
    }

    @Test
    fun `draw and erase are mark-only effects`() {
        val shape = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "d",
            slides = listOf(
                SlideSpec(
                    id = "s",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(NodeSpec(id = "x", frame = FrameSpec(0.0, 0.0, 10.0, 10.0), shape = ShapePayload(geometry = ShapeGeometry.Rect), builds = listOf(Build.Enter(beat = 1, effect = "draw")))),
                ),
            ),
        )
        assertTrue("EFFECT_UNSUPPORTED_NODE_KIND" in codes(shape), "${codes(shape)}")
    }

    /** A monospaced fake: each character is 10 wide, lines are 20 tall with a baseline at 16. */
    private class FakeMetrics(private val text: String, private val lineStarts: List<Int>) : MarkTextMetrics {
        override val textLength: Int get() = text.length
        override val lineCount: Int get() = lineStarts.size
        override fun lineStart(line: Int) = lineStarts[line]
        override fun lineEnd(line: Int) = if (line + 1 < lineStarts.size) lineStarts[line + 1] else text.length
        override fun lineTop(line: Int) = line * 20f
        override fun lineBottom(line: Int) = line * 20f + 20f
        override fun lineBaseline(line: Int) = line * 20f + 16f
        private fun lineOf(offset: Int) = lineStarts.indexOfLast { it <= offset }
        override fun charLeft(offset: Int) = (offset - lineStarts[lineOf(offset)]) * 10f
        override fun charRight(offset: Int) = charLeft(offset) + 10f
        override fun charAt(offset: Int) = text[offset]
    }

    @Test
    fun `geometry gives one piece per wrapped line and leaves out spaces at the wrap`() {
        // "alpha beta " | "gamma delta"
        val metrics = FakeMetrics("alpha beta gamma delta", listOf(0, 11))
        val lines = MarkGeometry.lines(metrics, 6 until 16) // "beta gamma"
        assertEquals(2, lines.size)
        assertEquals(MarkLine(60f, 100f, 0f, 20f, 16f), lines[0]) // "beta", without the space after it
        assertEquals(MarkLine(0f, 50f, 20f, 40f, 36f), lines[1]) // "gamma"
        // A range of only spaces covers nothing; a range past the end is clamped.
        assertTrue(MarkGeometry.lines(metrics, 10 until 11).isEmpty())
        assertEquals(1, MarkGeometry.lines(metrics, 17 until 99).size)
        assertTrue(MarkGeometry.lines(metrics, 50 until 60).isEmpty())
    }

    /** "abc אבג" on one line of a left-to-right paragraph: the last three letters read from the right, at 70 to 40. */
    private class MixedMetrics : MarkTextMetrics by FakeMetrics("abc \u05D0\u05D1\u05D2", listOf(0)) {
        override fun charLeft(offset: Int) = (if (offset < 4) offset else 10 - offset) * 10f
        override fun charRight(offset: Int) = charLeft(offset) + 10f
        override fun isRightToLeft(offset: Int) = offset >= 4
    }

    @Test
    fun `a mark on a line with two directions leaves out the letters between its ends`() {
        val pieces = MarkGeometry.lines(MixedMetrics(), 0 until 6)
        assertEquals(listOf(0f to 40f, 50f to 70f), pieces.map { it.left to it.right }, "the last letter is at 40 to 50")
        assertEquals(listOf(false, true), pieces.map { it.isRightToLeft })
        val whole = MarkGeometry.lines(MixedMetrics(), 0 until 7).single()
        assertEquals(0f to 70f, whole.left to whole.right, "the whole line is one piece")
    }

    @Test
    fun `the pen starts at the right end of a right-to-left line`() {
        val lines = listOf(MarkLine(0f, 100f, 0f, 20f, 16f, isRightToLeft = true))
        assertEquals(listOf(MarkSpan(0, 75f, 100f)), MarkGeometry.penSpans(lines, 0f, 0.25f), "drawing in")
        assertEquals(listOf(MarkSpan(0, 0f, 75f)), MarkGeometry.penSpans(lines, 0.25f, 1f), "erasing")
    }

    @Test
    fun `the pen moves at one speed across lines`() {
        val lines = listOf(MarkLine(0f, 300f, 0f, 20f, 16f), MarkLine(0f, 100f, 20f, 40f, 36f))
        // 400 in all: the first line takes the first 3/4 of the time.
        assertEquals(listOf(MarkSpan(0, 0f, 150f)), MarkGeometry.penSpans(lines, 0f, 0.375f))
        assertEquals(listOf(MarkSpan(0, 0f, 300f)), MarkGeometry.penSpans(lines, 0f, 0.75f))
        assertEquals(listOf(MarkSpan(0, 0f, 300f), MarkSpan(1, 0f, 50f)), MarkGeometry.penSpans(lines, 0f, 0.875f))
        // Erasing forward clears the start first.
        assertEquals(listOf(MarkSpan(0, 200f, 300f), MarkSpan(1, 0f, 100f)), MarkGeometry.penSpans(lines, 0.5f, 1f))
        assertTrue(MarkGeometry.penSpans(lines, 0.5f, 0.5f).isEmpty())
        // Equal steps of time ink equal lengths, wherever the pen is.
        for (step in 0 until 10) {
            val inked = MarkGeometry.penSpans(lines, step / 10f, (step + 1) / 10f).sumOf { (it.right - it.left).toDouble() }
            assertTrue(abs(inked - 40.0) < 0.01, "step $step inked $inked")
        }
    }

    @Test
    fun `the marker band is the same for the same seed and grows without moving`() {
        val line = MarkLine(0f, 400f, 0f, 60f, 48f)
        val a = MarkerBand.outline(line, 0f, 400f, 0.78f, seed = 7, lineIndex = 0)
        val b = MarkerBand.outline(line, 0f, 400f, 0.78f, seed = 7, lineIndex = 0)
        assertContentEquals(a, b)
        val other = MarkerBand.outline(line, 0f, 400f, 0.78f, seed = 8, lineIndex = 0)
        assertTrue(!a.contentEquals(other), "a different seed draws a different band")
        // The edge at a given x does not depend on how much of the band is drawn.
        val y1 = MarkerBand.edgeY(line, 120f, 0f, 0.78f, 7, 0)
        val y2 = MarkerBand.edgeY(line, 120f, 0f, 0.78f, 7, 0)
        assertEquals(y1, y2)
        // The band stays within the line, roughly centred.
        for (i in 1 until a.size step 2) assertTrue(a[i] in -6f..66f, "y ${a[i]}")
        assertTrue(MarkerBand.outline(line, 10f, 10.2f, 0.78f, 7, 0).isEmpty())
    }

    @Test
    fun `editing the text keeps marks on the same characters`() {
        val mark = MarkPayload(anchor = "t", start = 5, end = 14)
        // Insert before the range: it shifts.
        assertEquals(mark.copy(start = 8, end = 17), MarkEdits.remap(mark, TextRangeEdit(0, 0, "abc")))
        // Insert right at either end: it stays outside the range.
        assertEquals(mark.copy(start = 7, end = 16), MarkEdits.remap(mark, TextRangeEdit(5, 0, "xy")))
        assertEquals(mark, MarkEdits.remap(mark, TextRangeEdit(14, 0, "xy")))
        // Insert inside: the range grows.
        assertEquals(mark.copy(end = 16), MarkEdits.remap(mark, TextRangeEdit(8, 0, "xy")))
        // Delete across the start: the range starts where the deleted text was.
        assertEquals(mark.copy(start = 3, end = 9), MarkEdits.remap(mark, TextRangeEdit(3, 5, "")))
        // An open end stays open.
        assertEquals(MarkPayload(anchor = "t", start = 2), MarkEdits.remap(MarkPayload(anchor = "t", start = 0), TextRangeEdit(0, 0, "ab")))
        assertEquals(TextRangeEdit(5, 0, "big "), MarkEdits.diff("Draw attention", "Draw big attention"))
    }

    @Test
    fun `a mark whose text was deleted never takes in new text`() {
        val gone = MarkEdits.remap(MarkPayload(anchor = "t", start = 5, end = 14), TextRangeEdit(5, 9, ""))
        assertEquals(5 to 5, gone.start to gone.end)
        // Typing over text around the place, or right at it.
        for (edit in listOf(TextRangeEdit(0, 10, "New words"), TextRangeEdit(3, 4, "New"), TextRangeEdit(5, 0, "New"))) {
            val after = MarkEdits.remap(gone, edit)
            assertEquals(after.start, after.end, "$edit")
        }
        assertEquals(gone.copy(start = 8, end = 8), MarkEdits.remap(gone, TextRangeEdit(0, 0, "New")), "it still moves with the text")
    }

    @Test
    fun `text edits through the structure edits remap the marks anchored to that text`() {
        val d = deck(MarkPayload(anchor = "t", start = 5, end = 14)) // "attention"
        val (edited, _) = DeckStructureEdits.applyTextRangeEdit(d, "s", "t", beat = 0, edit = TextRangeEdit(0, 0, "Now "))
        val mark = edited.slides.single().nodes.first { it.id == "m" }.mark!!
        val text = edited.slides.single().nodes.first { it.id == "t" }.text!!.value.plainText
        assertEquals("attention", text.substring(mark.start, mark.end!!))
        val (replaced, _) = DeckStructureEdits.applyWholeTextReplacement(d, "s", "t", beat = 0, newText = "Draw more attention here")
        val m2 = replaced.slides.single().nodes.first { it.id == "m" }.mark!!
        assertEquals("attention", "Draw more attention here".substring(m2.start, m2.end!!))
    }

    /** [d] with its text node's text changed to [text] on [beat]. */
    private fun withTextOnBeat(d: DeckDocument, beat: Int, text: String): DeckDocument = d.copy(
        slides = d.slides.map { slide ->
            slide.copy(
                nodes = slide.nodes.map { n ->
                    if (n.id != "t") n else n.copy(builds = n.builds + Build.Change(beat = beat, set = buildJsonObject { putJsonObject("text") { put("value", text) } }))
                },
            )
        },
    )

    private fun node(d: DeckDocument, id: String, beat: Int) = JsonMergePatch.resolveNodeAtBeat(d.slides.single().nodes.first { it.id == id }, beat)

    private fun markedAt(d: DeckDocument, beat: Int): String {
        val text = node(d, "t", beat).text!!.value.plainText
        val mark = node(d, "m", beat).mark!!
        return text.substring(mark.start, mark.end ?: text.length)
    }

    @Test
    fun `an edit on a later step remaps the mark on that step and keeps it on earlier steps`() {
        val d = withTextOnBeat(deck(MarkPayload(anchor = "t", start = 6, end = 11), text = "Hello there"), beat = 1, text = "Hello world")
        val (edited, _) = DeckStructureEdits.applyTextRangeEdit(d, "s", "t", beat = 1, edit = TextRangeEdit(6, 0, "big "))
        assertEquals("Hello big world", node(edited, "t", 1).text!!.value.plainText)
        assertEquals("world", markedAt(edited, 1))
        assertEquals("there", markedAt(edited, 0))
    }

    @Test
    fun `a base edit keeps the mark range on a later step that replaces the text`() {
        val d = withTextOnBeat(deck(MarkPayload(anchor = "t", start = 5, end = 14)), beat = 2, text = "Something else entirely")
        val before = markedAt(d, 2)
        val (edited, _) = DeckStructureEdits.applyTextRangeEdit(d, "s", "t", beat = 0, edit = TextRangeEdit(0, 0, "Now "))
        assertEquals("attention", markedAt(edited, 0))
        assertEquals("attention", markedAt(edited, 1))
        assertEquals(before, markedAt(edited, 2))
    }

    @Test
    fun `adding a mark measures the selection against the text shown on that step`() {
        val d = withTextOnBeat(deck(MarkPayload(anchor = "t"), text = "Hi"), beat = 1, text = "Hello world")
        val (added, id) = assertNotNull(MarkEdits.addMark(d, "s", "t", MarkStyles.HIGHLIGHTER, start = 6, end = 11, beat = 1))
        val mark = added.slides.single().nodes.first { it.id == id }.mark!!
        assertEquals(6, mark.start)
        assertEquals("world", "Hello world".substring(mark.start, mark.end ?: 11))
    }

    @Test
    fun `a range edit in repeated text remaps marks by the real edit, not an inferred one`() {
        // The mark is on the second "go". Deleting the first "go " must move it to [0, 2).
        // A diff of "go go" and "go" alone would place the deletion at [2, 5) and collapse the mark.
        val d = deck(MarkPayload(anchor = "t", start = 3, end = 5), text = "go go")
        val (edited, _) = DeckStructureEdits.applyTextRangeEdit(d, "s", "t", beat = 0, edit = TextRangeEdit(0, 3, ""))
        val mark = edited.slides.single().nodes.first { it.id == "m" }.mark!!
        assertEquals(0, mark.start)
        assertEquals(2, mark.end)
    }

    /** [deck] plus a second text `u`, with the mark moved to `u` on step 1 and its range kept. */
    private fun deckWithAnchorChange(): DeckDocument {
        val d = deck(MarkPayload(anchor = "t", start = 5, end = 14)) // "attention"
        val other = NodeSpec(id = "u", frame = FrameSpec(100.0, 400.0, 1200.0, 200.0), text = TextPayload(RichTextValue.Plain("Some other words")))
        val moveToU = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("mark") { put("anchor", "u") } })
        return d.copy(
            slides = d.slides.map { slide ->
                slide.copy(nodes = slide.nodes.map { n -> if (n.id == "m") n.copy(builds = n.builds + moveToU) else n } + other)
            },
        )
    }

    private fun markedOnAnchorAt(d: DeckDocument, beat: Int): String {
        val mark = node(d, "m", beat).mark!!
        val text = node(d, mark.anchor, beat).text!!.value.plainText
        return text.substring(mark.start, mark.end ?: text.length)
    }

    @Test
    fun `a text edit remaps the mark only on the steps where it is anchored to that text`() {
        val d = deckWithAnchorChange()
        assertEquals("other wor", markedOnAnchorAt(d, 1))

        val (editedT, _) = DeckStructureEdits.applyTextRangeEdit(d, "s", "t", beat = 0, edit = TextRangeEdit(0, 0, "Now "))
        assertEquals("attention", markedOnAnchorAt(editedT, 0))
        assertEquals("other wor", markedOnAnchorAt(editedT, 1))

        val (editedU, _) = DeckStructureEdits.applyTextRangeEdit(d, "s", "u", beat = 0, edit = TextRangeEdit(0, 0, "X "))
        assertEquals("attention", markedOnAnchorAt(editedU, 0))
        assertEquals("other wor", markedOnAnchorAt(editedU, 1))
    }

    @Test
    fun `renaming, copying or duplicating follows a mark anchor set by a change build`() {
        val d = deckWithAnchorChange()
        val renamed = NodeKeyEdits.renameNode(d, "s", "u", "other")
        assertEquals("other", node(renamed, "m", 1).mark!!.anchor)
        assertEquals("t", node(renamed, "m", 0).mark!!.anchor)

        val (copied, copyId) = DeckSlideEdits.duplicateSlide(d, "s")
        val copy = copied.slides.first { it.id == copyId }
        val copyMark = copy.nodes.first { it.mark != null }
        val copyU = copy.nodes.first { it.text?.value?.plainText == "Some other words" }
        assertEquals(copyU.id, JsonMergePatch.resolveNodeAtBeat(copyMark, 1).mark!!.anchor)

        val (cloned, cloneIds) = DeckStructureAuthoringEdits.duplicateNodes(d, "s", listOf("m", "t", "u"), 20.0, 20.0)
        val nodes = cloned.slides.single().nodes
        val cloneMark = nodes.first { it.id in cloneIds && it.mark != null }
        val cloneU = nodes.first { it.id in cloneIds && it.text?.value?.plainText == "Some other words" }
        assertEquals(cloneU.id, JsonMergePatch.resolveNodeAtBeat(cloneMark, 1).mark!!.anchor)
        assertEquals("u", node(cloned, "m", 1).mark!!.anchor)
    }

    @Test
    fun `adding a mark puts a highlighter under its text and an underline over it`() {
        val base = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "d",
            slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(NodeSpec(id = "t", text = TextPayload(RichTextValue.Plain("Hello world")))))),
        )
        val (withHighlight, hId) = assertNotNull(MarkEdits.addMark(base, "s", "t", MarkStyles.HIGHLIGHTER, start = 6, beat = 1))
        assertEquals(listOf(hId, "t"), withHighlight.slides.single().nodes.map { it.id })
        val (withBoth, uId) = assertNotNull(MarkEdits.addMark(withHighlight, "s", "t", MarkStyles.UNDERLINE, 0, 5, beat = 1))
        assertEquals(listOf(hId, "t", uId), withBoth.slides.single().nodes.map { it.id })
        val highlight = withBoth.slides.single().nodes.first().mark!!
        assertEquals(6, highlight.start)
        assertEquals(null, highlight.end)
        assertEquals("draw", (withBoth.slides.single().nodes.first().builds.single() as Build.Enter).effect)
        assertTrue(codes(withBoth).none { it.startsWith("MARK_") }, "${codes(withBoth)}")
        assertEquals(null, MarkEdits.addMark(base, "s", "missing", MarkStyles.HIGHLIGHTER))
    }

    @Test
    fun `a mark over words that a later step adds has a valid range`() {
        fun textChange(words: String) = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("text") { put("value", words) } })
        fun base(first: String, second: String) = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "d",
            slides = listOf(
                SlideSpec(
                    id = "s",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(NodeSpec(id = "t", text = TextPayload(RichTextValue.Plain(first)), builds = listOf(textChange(second)))),
                ),
            ),
        )
        fun ranges(d: DeckDocument) = DeckDocumentCodec.validate(d).filter { it.code == "MARK_RANGE_INVALID" }.map { it.address.substringAfterLast("/mark") }

        val (marked, _) = assertNotNull(MarkEdits.addMark(base("Hi", "Hi there"), "s", "t", MarkStyles.UNDERLINE, start = 3, end = 7, beat = 1))
        assertEquals(emptyList(), ranges(marked))

        // The mark comes with a text too short for it, so it draws nothing on any step.
        val mark = NodeSpec(id = "m", mark = MarkPayload(anchor = "t", start = 3, end = 7), builds = listOf(Build.Enter(beat = 1, effect = "draw")))
        val short = base("Hi there", "Hi")
        val gone = short.copy(slides = short.slides.map { it.copy(nodes = it.nodes + mark) })
        assertEquals(listOf(""), ranges(gone))
    }

    @Test
    fun `a mark that a step moves to another text is checked over that text`() {
        fun markChange(beat: Int, vararg values: Pair<String, Any>) = Build.Change(
            beat = beat,
            set = buildJsonObject {
                putJsonObject("mark") { values.forEach { (key, value) -> if (value is Int) put(key, value) else put(key, value as String) } }
            },
        )
        fun ranges(longText: String, vararg changesOfLong: Build): List<String> {
            val mark = NodeSpec(
                id = "m",
                mark = MarkPayload(anchor = "short", start = 0, end = 4),
                builds = listOf(
                    Build.Enter(beat = 1, effect = "draw"),
                    markChange(1, "start" to 20, "end" to 24),
                    markChange(2, "anchor" to "long"),
                ),
            )
            val nodes = listOf(
                NodeSpec(id = "short", text = TextPayload(RichTextValue.Plain("Ten chars."))),
                NodeSpec(id = "long", text = TextPayload(RichTextValue.Plain(longText)), builds = changesOfLong.toList()),
                mark,
            )
            val slides = listOf(SlideSpec(id = "s", beats = List(4) { BeatSpec() }, nodes = nodes))
            return DeckDocumentCodec.validate(DeckDocument(format = CURRENT_DECK_FORMAT_VERSION, id = "d", slides = slides))
                .filter { it.code == "MARK_RANGE_INVALID" }.map { it.address.substringAfterLast("/mark") }
        }
        val longer = "A text of thirty characters..."
        assertEquals(emptyList(), ranges(longer))
        val grows = Build.Change(beat = 3, set = buildJsonObject { putJsonObject("text") { put("value", longer) } })
        assertEquals(emptyList(), ranges("Short too", grows), "the other text gets longer after the move")
        assertEquals(listOf(""), ranges("Short too"), "no text is long enough")
    }

    @Test
    fun `duplicating, renaming and copying a slide keep each mark on its own text`() {
        val d = deck(MarkPayload(anchor = "t", start = 5, end = 14))
        fun SlideSpec.anchorOf(id: String) = nodes.first { it.id == id }.mark!!.anchor

        // The text and its mark duplicated together: the copy marks the copied text.
        val (both, bothIds) = DeckStructureAuthoringEdits.duplicateNodes(d, "s", listOf("m", "t"), 20.0, 20.0)
        val copiedText = bothIds.first { both.slides.single().nodes.first { n -> n.id == it }.text != null }
        val copiedMark = bothIds.first { both.slides.single().nodes.first { n -> n.id == it }.mark != null }
        assertEquals(copiedText, both.slides.single().anchorOf(copiedMark))
        assertEquals("t", both.slides.single().anchorOf("m"))

        // The mark duplicated on its own marks the same text again.
        val (alone, aloneIds) = DeckStructureAuthoringEdits.duplicateNodes(d, "s", listOf("m"), 0.0, 0.0)
        assertEquals("t", alone.slides.single().anchorOf(aloneIds.single()))

        val renamed = NodeKeyEdits.renameNode(d, "s", "t", "body")
        assertEquals("body", renamed.slides.single().anchorOf("m"))

        val (copied, copyId) = DeckSlideEdits.duplicateSlide(d, "s")
        val copy = copied.slides.first { it.id == copyId }
        val copyMark = copy.nodes.first { it.mark != null }
        val copyText = copy.nodes.first { it.text != null }
        assertEquals(copyText.id, copyMark.mark!!.anchor)
        assertTrue(codes(copied).none { it.startsWith("MARK_") }, "${codes(copied)}")
    }
}
